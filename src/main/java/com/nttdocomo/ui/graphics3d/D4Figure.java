package com.nttdocomo.ui.graphics3d;

import com.nttdocomo.ui.util3d.Transform;
import opendoja.g3d.D4Scene;
import java.util.List;

/** Figure backed by a D4 mesh rather than an MBAC model. */
final class D4Figure extends Figure {
    private final D4Scene.Mesh mesh;
    private final Group geometry = new Group();
    private final List<D4Scene.Part> parts;
    private Texture[] textures;
    private int currentTime;

    D4Figure(D4Scene.Mesh mesh) {
        super(null);
        this.mesh = mesh;
        this.parts = mesh.parts();
        for (D4Scene.Part part : parts) {
            int param = Primitive.COLOR_PER_VERTEX_INTERNAL;
            if (part.textureSlot() >= 0 && part.normalizedUvs() != null) param |= Primitive.TEXTURE_COORD_PER_VERTEX;
            if (part.colorKey()) param |= Primitive.TEXTURE_COLORKEY;
            Primitive primitive = new Primitive(Primitive.PRIMITIVE_TRIANGLES, param, part.indices().length / 3);
            System.arraycopy(part.colors(), 0, primitive.getColorArray(), 0, part.colors().length);
            primitive.setBlendMode(part.blendMode());
            primitive.setDepthTestEnabled(part.depthTest());
            primitive.setDepthWriteEnabled(part.depthWrite());
            primitive.setDoubleSided(part.doubleSided());
            primitive.setTextureWrapEnabled(part.wrap());
            primitive.setTextureCoordinateTransform(part.textureTransform());
            geometry.addElement(primitive);
        }
        bindTextures();
        setTime(0);
    }

    @Override Group meshGeometry() { return geometry; }

    @Override public void setTexture(Texture texture) {
        textures = texture == null ? new Texture[0] : new Texture[]{texture};
        bindTextures();
    }

    @Override public void setTextures(Texture[] textures) {
        if (textures == null) throw new NullPointerException("textures");
        for (Texture texture : textures) if (texture == null) throw new NullPointerException("texture");
        this.textures = textures.clone();
        bindTextures();
    }

    private void bindTextures() {
        for (int i = 0; i < parts.size(); i++) {
            D4Scene.Part part = parts.get(i);
            Primitive primitive = (Primitive) geometry.getElement(i);
            Texture texture = part.texture() == null ? null : new Texture(part.texture());
            if (textures != null && part.textureSlot() >= 0) texture = textures.length == 0 ? null
                    : textures[part.textureSlot() >= textures.length ? 0 : part.textureSlot()];
            primitive.setTexture(texture);
            if (primitive.getTextureCoordArray() != null && texture != null) {
                int[] uv = primitive.getTextureCoordArray();
                for (int j = 0; j < uv.length; j += 2) {
                    uv[j] = Math.round(part.normalizedUvs()[j] * texture.handle().width());
                    uv[j + 1] = Math.round(part.normalizedUvs()[j + 1] * texture.handle().height());
                }
            }
        }
    }

    @Override public void setTime(int time) {
        // Do not call Figure.setTime: its handle is specifically an MBAC backend.
        int[] source = mesh.vertices(time);
        for (int i = 0; i < parts.size(); i++) {
            Primitive p = (Primitive) geometry.getElement(i);
            int[] indices = parts.get(i).indices(), vertices = p.getVertexArray();
            for (int j = 0; j < indices.length; j++) System.arraycopy(source, indices[j] * 3, vertices, j * 3, 3);
            p.setTime(time);
        }
        Transform transform = new Transform(); transform.set(mesh.transform(time)); geometry.setTransform(transform);
        currentTime = time;
        geometry.setTransparency(mesh.alpha() * transparencyValue());
    }
    @Override public int getTime() { return currentTime; }
    @Override public int getNumPatterns() { return 0; }
    @Override public void setPattern(int pattern) {
        if (pattern != 0) throw new IllegalArgumentException("D4 mesh has no appearance patterns");
    }
    @Override public void setAction(ActionTable action, int index) {
        throw new IllegalArgumentException("D4 meshes use embedded animation tracks");
    }
    @Override public ActionTable getActionTable() { return null; }
    @Override public void setBlendMode(int mode) { super.setBlendMode(mode); geometry.setBlendMode(mode); }
    @Override public void setTransparency(float transparency) {
        super.setTransparency(transparency); geometry.setTransparency(mesh.alpha() * transparencyValue());
    }
    @Override public void setPerspectiveCorrectionEnabled(boolean enabled) {
        super.setPerspectiveCorrectionEnabled(enabled); geometry.setPerspectiveCorrectionEnabled(enabled);
    }
    @Override public void dispose() { geometry.dispose(); textures = null; super.dispose(); }
}
