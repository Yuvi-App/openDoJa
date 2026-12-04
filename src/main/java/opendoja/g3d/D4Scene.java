package opendoja.g3d;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** M3G-style D4 scene state. */
public final class D4Scene {
    private final Map<Integer, Node> nodes = new LinkedHashMap<>();
    private final Map<Integer, float[]> pose = new HashMap<>();
    private final List<Mesh> meshes = new ArrayList<>();
    private int poseTime = Integer.MIN_VALUE;

    private D4Scene() { }

    public static D4Scene load(byte[] data) throws IOException {
        if (data.length < 10 || data[0] != 'D' || data[1] != '4') return null;
        var objects = D4ObjectLoader.parseObjects(data);
        if (objects.values().stream().noneMatch(o -> o.type() == 22)) return null;
        D4Scene scene = new D4Scene();
        Map<Integer, D4ObjectLoader.D4TextureData> textures = new LinkedHashMap<>();
        boolean graphRequired = false;
        for (var o : objects.values()) {
            if (o.type() == 10) {
                textures.put(o.id(), D4ObjectLoader.decodeTexture(o));
                Cursor c = new Cursor(o.payload(), D4ObjectLoader.decodeObjectData(o).payloadOffset());
                c.skip(10);
                graphRequired |= c.i() == 0;
            }
            if (o.type() != 9 && o.type() != 14 && o.type() != 16 && o.type() != 22) continue;
            Node node = scene.readNode(o, objects);
            scene.nodes.put(o.id(), node);
            graphRequired |= o.type() == 16 || !node.tracks.isEmpty();
        }
        for (Node node : scene.nodes.values()) {
            for (int child : node.children) {
                Node n = scene.nodes.get(child);
                if (n != null) n.parent = node.id;
            }
        }
        List<Node> meshNodes = new ArrayList<>();
        for (Node n : scene.nodes.values()) if (n.type == 14 || n.type == 16) meshNodes.add(n);
        graphRequired |= meshNodes.size() > 1 || textures.isEmpty();
        if (!graphRequired) return null;
        meshNodes.clear();
        Set<Integer> visited = new HashSet<>();
        for (Node node : scene.nodes.values()) if (node.type == 22) scene.collectMeshes(node, meshNodes, visited);
        for (Node node : meshNodes) {
            var object = objects.get(node.id);
            Cursor c = new Cursor(object.payload(), node.end);
            int buffer = c.ref(), submeshes = c.count(8);
            var arrays = D4ObjectLoader.decodeMeshArrays(required(objects, buffer, 21), objects);
            if (arrays.positions() == null) throw new IOException("D4 mesh has no positions");
            List<Part> parts = new ArrayList<>();
            Map<Integer, Integer> textureSlots = new LinkedHashMap<>();
            for (int i = 0; i < submeshes; i++) {
                var indices = D4ObjectLoader.decodeIndexSet(required(objects, c.ref(), 11));
                var descriptor = D4ObjectLoader.decodeMeshDescriptor(objects.get(c.ref()), objects);
                int textureId = descriptor.textureBinding() == null ? -1 : descriptor.textureBinding().textureId();
                int slot = textureId < 0 ? -1 : textureSlots.computeIfAbsent(textureId, k -> textureSlots.size());
                parts.add(new Part(arrays, indices, descriptor, textures.get(textureId), slot));
            }
            List<Influence> skin = new ArrayList<>();
            if (node.type == 16) {
                Node skeleton = scene.nodes.get(c.ref());
                if (skeleton == null) throw new IOException("Missing D4 skeleton");
                skeleton.parent = node.id;
                int count = c.count(16);
                for (int i = 0; i < count; i++) {
                    int bone = c.ref(), first = c.i(), length = c.i(), weight = c.i();
                    if (!scene.nodes.containsKey(bone) || first < 0 || length < 0
                            || (long) first + length > arrays.positions().values().length / 3 || weight <= 0)
                        throw new IOException("Invalid D4 bone range");
                    skin.add(new Influence(bone, first, length, weight, null));
                }
            }
            scene.meshes.add(scene.new Mesh(node, arrays, List.copyOf(parts), skin));
        }
        for (Mesh mesh : scene.meshes) {
            for (int i = 0; i < mesh.skin.size(); i++) {
                Influence b = mesh.skin.get(i);
                float[] bind = scene.relative(b.bone, mesh.node.id, false, new HashSet<>());
                mesh.skin.set(i, new Influence(b.bone, b.first, b.length, b.weight, inverse(bind)));
            }
        }
        for (Node node : scene.nodes.values()) scene.world(node.id, false, new HashSet<>());
        return scene;
    }

    public List<Mesh> meshes() { return List.copyOf(meshes); }

    private void collectMeshes(Node node, List<Node> meshes, Set<Integer> visited) throws IOException {
        if (!visited.add(node.id)) throw new IOException("Invalid D4 scene graph");
        if (node.type == 14 || node.type == 16) meshes.add(node);
        for (int child : node.children) {
            Node childNode = nodes.get(child);
            if (childNode != null) collectMeshes(childNode, meshes, visited);
        }
    }

    private Node readNode(D4ObjectLoader.D4Object o, Map<Integer, D4ObjectLoader.D4Object> objects) throws IOException {
        var common = D4ObjectLoader.decodeObjectData(o);
        Cursor c = new Cursor(o.payload(), common.payloadOffset());
        float[] translation = {0, 0, 0}, scale = {1, 1, 1}, rotation = {0, 0, 0, 1};
        if (c.u() != 0) {
            translation = c.floats(3); scale = c.floats(3);
            float angle = c.f(); float[] axis = c.floats(3);
            rotation = axisAngle(angle, axis);
        }
        float[] generic = identity();
        if (c.u() != 0) {
            float[] serialized = c.floats(16);
            for (int r = 0; r < 4; r++) for (int col = 0; col < 4; col++) generic[r * 4 + col] = serialized[col * 4 + r];
        }
        boolean visible = c.u() != 0;
        c.u(); int alpha = c.u(); c.i();
        if (c.u() != 0) c.skip(10);
        List<Integer> children = new ArrayList<>();
        if (o.type() == 9 || o.type() == 22) {
            int count = c.count(4);
            for (int i = 0; i < count; i++) children.add(c.ref());
        }
        List<Track> tracks = new ArrayList<>();
        for (int id : common.animationTrackIds()) {
            var track = required(objects, id, 2);
            Cursor t = new Cursor(track.payload(), D4ObjectLoader.decodeObjectData(track).payloadOffset());
            int sequence = t.ref(), controller = t.ref(), property = t.i();
            if (property != 268 && property != 270 && property != 275) continue;
            Sequence keys = readSequence(required(objects, sequence, 19));
            if (keys.values[0].length != (property == 268 ? 4 : 3)) throw new IOException("Invalid D4 track components");
            tracks.add(new Track(property, keys, readController(objects.get(controller))));
        }
        return new Node(o.id(), o.type(), translation, scale, rotation, generic, visible, alpha / 255f,
                List.copyOf(children), List.copyOf(tracks), c.p);
    }

    private static Controller readController(D4ObjectLoader.D4Object o) throws IOException {
        if (o == null) return new Controller(1, 1, 0, 0);
        Cursor c = new Cursor(o.payload(), D4ObjectLoader.decodeObjectData(o).payloadOffset());
        float speed = c.f(), weight = c.f(); c.i(); c.i();
        return new Controller(speed, weight, c.f(), c.i());
    }

    private static Sequence readSequence(D4ObjectLoader.D4Object o) throws IOException {
        Cursor c = new Cursor(o.payload(), D4ObjectLoader.decodeObjectData(o).payloadOffset());
        int interpolation = c.u(), repeat = c.u(), encoding = c.u(), duration = c.i();
        int first = c.i(), last = c.i(), components = c.i(), count = c.i();
        if (components < 1 || components > 4 || count <= 0 || count > o.payload().length / 4
                || first < 0 || last < first || last >= count || encoding > 2
                || (interpolation == 0xb1 && components != 4)
                || (interpolation != 0xb0 && interpolation != 0xb1 && interpolation != 0xb4))
            throw new IOException("Unsupported D4 keyframe sequence");
        float[] bias = new float[components], scale = new float[components];
        if (encoding != 0) { bias = c.floats(components); scale = c.floats(components); }
        int[] times = new int[count]; float[][] values = new float[count][components];
        for (int k = 0; k < count; k++) {
            times[k] = c.i();
            if (k > 0 && times[k] < times[k - 1]) throw new IOException("Unsorted D4 keyframes");
            for (int j = 0; j < components; j++) {
                values[k][j] = encoding == 0 ? c.f()
                        : bias[j] + scale[j] * (encoding == 1 ? c.u() / 255f : c.us() / 65535f);
            }
        }
        return new Sequence(interpolation, repeat == 0xc1, duration, first, last, times, values);
    }

    private void pose(int time) {
        if (time == poseTime) return;
        poseTime = time; pose.clear();
    }

    private float[] world(int id, boolean animated, Set<Integer> visiting) throws IOException {
        if (animated && pose.containsKey(id)) return pose.get(id);
        Node node = nodes.get(id);
        if (node == null || visiting.size() > 256 || !visiting.add(id)) throw new IOException("Invalid D4 node hierarchy");
        float[] local = node.matrix(animated ? poseTime : null);
        float[] result = node.parent < 0 ? local : multiply(world(node.parent, animated, visiting), local);
        visiting.remove(id);
        if (animated) pose.put(id, result);
        return result;
    }

    private float[] relative(int id, int ancestor, boolean animated, Set<Integer> visiting) throws IOException {
        if (id == ancestor) return identity();
        Node node = nodes.get(id);
        if (node == null || visiting.size() > 256 || !visiting.add(id) || node.parent < 0) throw new IOException("Invalid D4 skeleton hierarchy");
        float[] result = multiply(relative(node.parent, ancestor, animated, visiting), node.matrix(animated ? poseTime : null));
        visiting.remove(id);
        return result;
    }

    public final class Mesh {
        private final Node node;
        private final D4ObjectLoader.D4MeshArrays arrays;
        private final List<Part> parts;
        private final List<Influence> skin;
        private Mesh(Node node, D4ObjectLoader.D4MeshArrays arrays, List<Part> parts, List<Influence> skin) {
            this.node = node; this.arrays = arrays; this.parts = parts; this.skin = skin;
        }
        public List<Part> parts() { return parts; }
        public float alpha() {
            float alpha = 1f;
            for (Node n = node; n != null; n = nodes.get(n.parent)) {
                if (!n.visible) return 0f;
                alpha *= n.alpha;
            }
            return alpha;
        }
        public float[] transform(int time) {
            pose(time);
            try {
                float[] decode = identity();
                decode[0] = decode[5] = decode[10] = arrays.vertexScale();
                decode[3] = arrays.originX(); decode[7] = arrays.originY(); decode[11] = arrays.originZ();
                return multiply(world(node.id, true, new HashSet<>()), decode);
            } catch (IOException e) { throw new IllegalStateException(e); }
        }
        public int[] vertices(int time) {
            int[] source = arrays.positions().values();
            if (skin.isEmpty()) return source;
            pose(time);
            int count = source.length / 3;
            float[] sums = new float[source.length], weights = new float[count];
            try {
                for (Influence b : skin) {
                    float[] matrix = multiply(relative(b.bone, node.id, true, new HashSet<>()), b.inverseBind);
                    for (int i = b.first; i < b.first + b.length; i++) {
                        float x = source[i * 3] * arrays.vertexScale() + arrays.originX();
                        float y = source[i * 3 + 1] * arrays.vertexScale() + arrays.originY();
                        float z = source[i * 3 + 2] * arrays.vertexScale() + arrays.originZ();
                        for (int r = 0; r < 3; r++) sums[i * 3 + r] += b.weight
                                * (matrix[r * 4] * x + matrix[r * 4 + 1] * y + matrix[r * 4 + 2] * z + matrix[r * 4 + 3]);
                        weights[i] += b.weight;
                    }
                }
            } catch (IOException e) { throw new IllegalStateException(e); }
            int[] output = source.clone(); float[] bias = {arrays.originX(), arrays.originY(), arrays.originZ()};
            for (int i = 0; i < count; i++) if (weights[i] > 0) for (int r = 0; r < 3; r++)
                output[i * 3 + r] = Math.round((sums[i * 3 + r] / weights[i] - bias[r]) / arrays.vertexScale());
            return output;
        }
    }

    public static final class Part {
        private final int[] indices;
        private final float[] normalizedUvs;
        private final int[] colors;
        private final D4ObjectLoader.D4MeshDescriptor descriptor;
        private final SoftwareTexture texture;
        private final int textureSlot;
        private final boolean colorKey;
        Part(D4ObjectLoader.D4MeshArrays arrays, D4ObjectLoader.D4IndexSet indexSet,
             D4ObjectLoader.D4MeshDescriptor descriptor, D4ObjectLoader.D4TextureData texture, int textureSlot) throws IOException {
            this.descriptor = descriptor; this.texture = texture == null ? null : texture.texture(); this.textureSlot = textureSlot;
            colorKey = texture != null && (texture.transparentPaletteZero()
                    || (descriptor.blendMode() != 0 && (this.texture.sampleColor(0, 0) >>> 24) == 0));
            List<Integer> triangles = new ArrayList<>(); int cursor = 0;
            for (int length : indexSet.lengths()) {
                if (length < 3 || cursor + (long) length > indexSet.indices().length) throw new IOException("Invalid D4 strip");
                for (int i = 0; i < length - 2; i++) {
                    int a = indexSet.indices()[cursor + i], b = indexSet.indices()[cursor + i + 1], c = indexSet.indices()[cursor + i + 2];
                    if (a == b || b == c || a == c) continue;
                    if ((i & 1) != 0) { int swap = a; a = b; b = swap; }
                    triangles.add(a); triangles.add(b); triangles.add(c);
                }
                cursor += length;
            }
            indices = triangles.stream().mapToInt(Integer::intValue).toArray();
            colors = new int[indices.length];
            normalizedUvs = arrays.uvs() == null ? null : new float[indices.length * 2];
            for (int i = 0; i < indices.length; i++) {
                int index = indices[i];
                if (index < 0 || index >= arrays.positions().values().length / 3) throw new IOException("D4 vertex index out of bounds");
                int[] rgba = arrays.colors() == null ? null : arrays.colors().values();
                int ci = index * 4;
                if (rgba != null && ci + 3 >= rgba.length) throw new IOException("Truncated D4 vertex colors");
                colors[i] = rgba == null ? 0xffffffff : (rgba[ci + 3] & 255) << 24 | (rgba[ci] & 255) << 16
                        | (rgba[ci + 1] & 255) << 8 | rgba[ci + 2] & 255;
                if (normalizedUvs != null) {
                    int ui = index * arrays.uvs().components();
                    if (ui + 1 >= arrays.uvs().values().length) throw new IOException("Truncated D4 texture coordinates");
                    normalizedUvs[i * 2] = arrays.texCoordBiasU() + arrays.uvs().values()[ui] * arrays.texCoordScale();
                    normalizedUvs[i * 2 + 1] = arrays.texCoordBiasV() + arrays.uvs().values()[ui + 1] * arrays.texCoordScale();
                }
            }
        }
        public int[] indices() { return indices; }
        public int[] colors() { return colors; }
        public float[] normalizedUvs() { return normalizedUvs; }
        public int textureSlot() { return textureSlot; }
        public boolean colorKey() { return colorKey; }
        public SoftwareTexture texture() { return texture; }
        public int blendMode() { return descriptor.blendMode(); }
        public boolean depthTest() { return descriptor.depthTestEnabled(); }
        public boolean depthWrite() { return descriptor.depthWriteEnabled(); }
        public boolean doubleSided() { return descriptor.doubleSided(); }
        public boolean wrap() { return descriptor.textureWrapEnabled(); }
        public TextureCoordinateTransform textureTransform() { return descriptor.textureBinding() == null
                ? TextureCoordinateTransform.IDENTITY : descriptor.textureBinding().textureCoordinateTransform(); }
    }

    private static final class Node {
        final int id, type, end;
        final float[] translation, scale, rotation, generic;
        final boolean visible;
        final float alpha;
        final List<Integer> children;
        final List<Track> tracks;
        int parent = -1;
        Node(int id, int type, float[] translation, float[] scale, float[] rotation, float[] generic,
             boolean visible, float alpha, List<Integer> children, List<Track> tracks, int end) {
            this.id = id; this.type = type; this.translation = translation; this.scale = scale;
            this.rotation = rotation; this.generic = generic; this.visible = visible; this.alpha = alpha;
            this.children = children; this.tracks = tracks; this.end = end;
        }
        float[] matrix(Integer time) {
            float[] t = translation, s = scale, q = rotation;
            if (time != null) for (Track track : tracks) {
                if (track.controller.weight <= 0) continue;
                float[] value = track.sequence.sample(track.controller.position + (time - track.controller.worldTime) * track.controller.speed);
                switch (track.property) { case 268 -> q = value; case 270 -> s = value; case 275 -> t = value; }
            }
            return multiply(compose(t, s, q), generic);
        }
    }

    private record Influence(int bone, int first, int length, int weight, float[] inverseBind) { }
    private record Controller(float speed, float weight, float position, int worldTime) { }
    private record Track(int property, Sequence sequence, Controller controller) { }
    private record Sequence(int interpolation, boolean loop, int duration, int first, int last, int[] times, float[][] values) {
        float[] sample(float time) {
            if (loop && duration > 0) time = ((time % duration) + duration) % duration;
            if (time <= times[first]) return values[first];
            for (int i = first; i < last; i++) if (time <= times[i + 1]) {
                if (interpolation == 0xb4) return values[i];
                float ratio = times[i + 1] == times[i] ? 0 : (time - times[i]) / (times[i + 1] - times[i]);
                float[] a = values[i], b = values[i + 1], result = new float[a.length];
                if (interpolation == 0xb1) {
                    float dot = 0; for (int j = 0; j < 4; j++) dot += a[j] * b[j];
                    float sign = dot < 0 ? -1 : 1; dot = Math.min(1, Math.abs(dot));
                    double angle = Math.acos(dot), sin = Math.sin(angle);
                    float left = 1 - ratio, right = ratio;
                    if (sin > 0.0001) { left = (float) (Math.sin((1-ratio)*angle)/sin); right = (float) (Math.sin(ratio*angle)/sin); }
                    for (int j = 0; j < 4; j++) result[j] = left * a[j] + right * b[j] * sign;
                } else for (int j = 0; j < a.length; j++) result[j] = a[j] + (b[j] - a[j]) * ratio;
                return result;
            }
            return values[last];
        }
    }

    private static D4ObjectLoader.D4Object required(Map<Integer, D4ObjectLoader.D4Object> objects, int id, int type) throws IOException {
        var object = objects.get(id);
        if (object == null || object.type() != type) throw new IOException("Invalid D4 reference to type " + type);
        return object;
    }
    private static final class Cursor {
        final byte[] b; int p;
        Cursor(byte[] b, int p) { this.b = b; this.p = p; }
        void skip(int n) throws IOException { if (n < 0 || (long) p + n > b.length) throw new IOException("Truncated D4 scene"); p += n; }
        int u() throws IOException { skip(1); return b[p-1] & 255; }
        int us() throws IOException { int a = u(); return a | u() << 8; }
        int i() throws IOException { return us() | us() << 16; }
        int ref() throws IOException { return i() - 1; }
        int count(int size) throws IOException { int n = i(); if (n < 0 || (long) n * size > b.length - p) throw new IOException("Invalid D4 count"); return n; }
        float f() throws IOException { float f = Float.intBitsToFloat(i()); if (!Float.isFinite(f)) throw new IOException("Invalid D4 float"); return f; }
        float[] floats(int n) throws IOException { float[] f = new float[n]; for (int i=0;i<n;i++) f[i]=f(); return f; }
    }
    private static float[] identity() { return Software3DContext.identity(); }
    private static float[] multiply(float[] a, float[] b) { return Software3DContext.multiply(a, b); }
    private static float[] inverse(float[] matrix) throws IOException {
        var transform = new com.nttdocomo.ui.util3d.Transform(); transform.set(matrix);
        try { transform.invert(); } catch (RuntimeException e) { throw new IOException("Singular D4 transform", e); }
        float[] result = new float[16]; transform.get(result); return result;
    }
    private static float[] axisAngle(float angle, float[] axis) {
        double length = Math.sqrt(axis[0]*axis[0] + axis[1]*axis[1] + axis[2]*axis[2]);
        if (length == 0) return new float[]{0,0,0,1};
        double half = Math.toRadians(angle) / 2, factor = Math.sin(half)/length;
        return new float[]{(float)(axis[0]*factor),(float)(axis[1]*factor),(float)(axis[2]*factor),(float)Math.cos(half)};
    }
    private static float[] compose(float[] t, float[] s, float[] q) {
        float length = (float)Math.sqrt(q[0]*q[0]+q[1]*q[1]+q[2]*q[2]+q[3]*q[3]);
        float x=length==0?0:q[0]/length, y=length==0?0:q[1]/length, z=length==0?0:q[2]/length, w=length==0?1:q[3]/length;
        return new float[]{(1-2*y*y-2*z*z)*s[0],(2*x*y-2*z*w)*s[1],(2*x*z+2*y*w)*s[2],t[0],
                (2*x*y+2*z*w)*s[0],(1-2*x*x-2*z*z)*s[1],(2*y*z-2*x*w)*s[2],t[1],
                (2*x*z-2*y*w)*s[0],(2*y*z+2*x*w)*s[1],(1-2*x*x-2*y*y)*s[2],t[2],0,0,0,1};
    }
}
