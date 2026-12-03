package opendoja.host.ogl;

import com.nttdocomo.ui.ogl.*;
import opendoja.host.DesktopSurface;
import opendoja.host.OpenDoJaLaunchArgs;
import opendoja.host.OpenGlesRendererMode;

import java.awt.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Host-owned OpenGL ES 1.1 state and renderer boundary.
 */
public class OglRenderer {
    private static final int OGL_TEXTURE_UNIT_COUNT = 2;
    private static final int OGL_MAX_TEXTURE_SIZE = 2048;
    private static final int OGL_DEPTH_BITS = 24;
    private static final int OGL_MAX_VERTEX_UNITS = 8;
    private static final int OGL_MAX_PALETTE_MATRICES = 32;
    private static final SharedGlObjectStore SHARED_GL_OBJECT_STORE = new SharedGlObjectStore();

    public interface Host {
        DesktopSurface surface();

        Graphics2D delegate();

        void markOpenGlesActivity();

        void flushSurfacePresentation();

        void onSoftwareSurfaceMutation();
    }

    private final Host host;
    private int oglClearColor = 0x00000000;
    private final OglState ogl = new OglState(this);
    private final ClipVector clipVectorTemp = new ClipVector();
    private final ClipVector eyeVectorTemp = new ClipVector();
    private final ClipVector normalVectorTemp = new ClipVector();
    private final OglSoftwareRenderer software = new OglSoftwareRenderer(this);
    private final OglHardwareBackend hardware = new OglHardwareBackend(this);
    private OglTexture softwareTexture0;
    private OglTexture softwareTexture1;
    private boolean softwareSample0;
    private boolean softwareSample1;
    private final boolean[] softwareAlphaPass = new boolean[256];
    private int softwareAlphaFunction = -1;
    private int softwareAlphaReference;
    private boolean softwareAlphaEnabled;

    public OglRenderer(Host host) {
        this.host = Objects.requireNonNull(host, "host");
        ogl.viewportX = 0;
        ogl.viewportY = 0;
        ogl.viewportWidth = host.surface().width();
        ogl.viewportHeight = host.surface().height();
        ogl.scissorWidth = host.surface().width();
        ogl.scissorHeight = host.surface().height();
    }

    Host host() {
        return host;
    }

    OglState oglState() {
        return ogl;
    }

    /** Host integration: STAR carries fragment settings between canvas and image views. */
    public record FragmentState(boolean blendEnabled, int blendSrc, int blendDst,
                                boolean alphaTestEnabled, int alphaFunc, float alphaRef) { }

    public final FragmentState captureFragmentState() {
        return new FragmentState(ogl.blendCapEnabled, ogl.blendSrcFactor, ogl.blendDstFactor,
                ogl.alphaTestEnabled, ogl.alphaFunc, ogl.alphaRef);
    }

    public final void applyFragmentState(FragmentState state) {
        ogl.blendCapEnabled = state.blendEnabled();
        ogl.blendSrcFactor = state.blendSrc();
        ogl.blendDstFactor = state.blendDst();
        ogl.alphaTestEnabled = state.alphaTestEnabled();
        ogl.alphaFunc = state.alphaFunc();
        ogl.alphaRef = state.alphaRef();
    }

    int oglClearColor() {
        return oglClearColor;
    }

    ClipVector eyeVectorTemp() {
        return eyeVectorTemp;
    }

    ClipVector normalVectorTemp() {
        return normalVectorTemp;
    }

    public void close() {
        hardware.close();
    }

    public void onHostDelegateRecreated() {
        hardware.onHostDelegateRecreated();
    }

    public void onSoftwareSurfaceMutation() {
        hardware.onSoftwareSurfaceMutation();
    }

    public void onPresentedSoftwareOverlay() {
        hardware.onPresentedSoftwareOverlay(null);
    }

    public void onPresentedSoftwareOverlay(Rectangle bounds) {
        hardware.onPresentedSoftwareOverlay(bounds);
    }

    public void prepareForSoftwareMutation() {
        hardware.prepareForSoftwareMutation();
    }

    public void flushHardwarePresentation() {
        hardware.flush();
    }

    public boolean hasBufferedHardwarePresentation() {
        return hardware.hasBufferedHardwarePresentation();
    }

    public boolean acceptsExtensionMatrixMode(int mode) {
        return false;
    }

    public void onBeginDrawing() {
    }

    public boolean usesExtensionMatrices(boolean standardModelViewConfigured, boolean standardProjectionConfigured) {
        return false;
    }

    public float[] extensionWorldMatrix() {
        return null;
    }

    public float[] extensionCameraMatrix() {
        return null;
    }

    public void loadExtensionMatrix(int mode, float[] matrix) {
        throw new IllegalArgumentException("Unsupported extension matrix mode: " + mode);
    }

    public void multiplyExtensionMatrix(int mode, float[] matrix) {
        throw new IllegalArgumentException("Unsupported extension matrix mode: " + mode);
    }

    public void pushExtensionMatrix(int mode) {
        throw new IllegalArgumentException("Unsupported extension matrix mode: " + mode);
    }

    public boolean popExtensionMatrix(int mode) {
        throw new IllegalArgumentException("Unsupported extension matrix mode: " + mode);
    }

    private boolean usesHardwareRenderer() {
        // Offscreen Image surfaces do not have repaint hooks, but they still need to use the
        // same GL path as the canvas so renderImage()/syncOffscreenSurfaceForReadback() can
        // read back the finished frame before a later drawImage() composite.
        return OpenDoJaLaunchArgs.openGlesRendererMode() == OpenGlesRendererMode.HARDWARE;
    }

public final void glClearColor(float red, float green, float blue, float alpha) {
    oglClearColor = ((clampOglChannel(alpha) & 0xFF) << 24)
            | ((clampOglChannel(red) & 0xFF) << 16)
            | ((clampOglChannel(green) & 0xFF) << 8)
            | (clampOglChannel(blue) & 0xFF);
}

public final void glClear(int mask) {
    host.markOpenGlesActivity();
    Rectangle clip = drawingClip();
    if ((mask & GraphicsOGL.GL_DEPTH_BUFFER_BIT) != 0 && ogl.depthMask) {
        host.surface().clearDepthBuffer(clip, 1f - ogl.clearDepth);
    }
    if (usesHardwareRenderer() && hardware.clear(mask)) {
        return;
    }
    if ((mask & GraphicsOGL.GL_COLOR_BUFFER_BIT) == 0) {
        return;
    }
    int x = clip == null ? 0 : clip.x;
    int y = clip == null ? 0 : clip.y;
    int width = clip == null ? host.surface().width() : clip.width;
    int height = clip == null ? host.surface().height() : clip.height;
    Color old = host.delegate().getColor();
    Composite oldComposite = host.delegate().getComposite();
    host.delegate().setComposite(AlphaComposite.Src);
    host.delegate().setColor(new Color(oglClearColor, true));
    host.delegate().fillRect(x, y, width, height);
    host.delegate().setColor(old);
    host.delegate().setComposite(oldComposite);
    host.flushSurfacePresentation();
}

public final void glClearDepthf(float depth) {
    ogl.clearDepth = Math.max(0f, Math.min(1f, depth));
}

public final void glScissor(int x, int y, int width, int height) {
    if (width < 0 || height < 0) { ogl.lastError = GraphicsOGL.GL_INVALID_VALUE; return; }
    ogl.scissorX = x; ogl.scissorY = y; ogl.scissorWidth = width; ogl.scissorHeight = height;
}

Rectangle drawingClip() {
    Rectangle clip = host.delegate().getClipBounds();
    if (ogl.scissorEnabled) {
        Rectangle scissor = new Rectangle(ogl.scissorX,
                host.surface().height() - ogl.scissorY - ogl.scissorHeight, ogl.scissorWidth, ogl.scissorHeight);
        clip = clip == null ? scissor : clip.intersection(scissor);
    }
    return clip;
}

public final void beginDrawing() {
    host.markOpenGlesActivity();
    ogl.beginDrawing();
}

public final void endDrawing() {
    host.markOpenGlesActivity();
    ogl.endDrawing();
    hardware.endDrawing();
}

public final void glEnable(int cap) {
    ogl.enableCap(cap);
    if (cap == GraphicsOGL.GL_COLOR_MATERIAL) {
        syncColorMaterial(unpackColor(ogl.color));
    }
}

public final void glDisable(int cap) {
    ogl.disableCap(cap);
}

public final void glEnableClientState(int array) {
    ogl.enableClientState(array);
}

public final void glDisableClientState(int array) {
    ogl.disableClientState(array);
}

public final void glMatrixMode(int mode) {
    switch (mode) {
        case GraphicsOGL.GL_MODELVIEW,
                GraphicsOGL.GL_PROJECTION,
                GraphicsOGL.GL_TEXTURE,
                GraphicsOGL.GL_MATRIX_PALETTE_OES -> ogl.matrixMode = mode;
        default -> {
            if (ogl.renderer.acceptsExtensionMatrixMode(mode)) {
                ogl.matrixMode = mode;
            } else {
                ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
            }
        }
    }
}

public final void glLoadIdentity() {
    loadMatrix(ogl.matrixMode, OglState.identityMatrix());
}

public final void glLoadMatrixf(float[] m) {
    if (m == null || m.length < 16) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
        return;
    }
    loadMatrix(ogl.matrixMode, m.clone());
}

public final void glMultMatrixf(float[] m) {
    if (m == null || m.length < 16) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
        return;
    }
    multiplyCurrentMatrix(m.clone());
}

public final void glPushMatrix() {
    pushCurrentMatrix(ogl.matrixMode);
}

public final void glPopMatrix() {
    popCurrentMatrix(ogl.matrixMode);
}

public final void glOrthof(float left, float right, float bottom, float top, float zNear, float zFar) {
    if (left == right || bottom == top || zNear == zFar) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
        return;
    }
    float width = right - left;
    float height = top - bottom;
    float depth = zFar - zNear;
    float[] matrix = OglState.identityMatrix();
    matrix[0] = 2f / width;
    matrix[5] = 2f / height;
    matrix[10] = -2f / depth;
    matrix[12] = -((right + left) / width);
    matrix[13] = -((top + bottom) / height);
    matrix[14] = -((zFar + zNear) / depth);
    multiplyCurrentMatrix(matrix);
}

public final void glFrustumf(float left, float right, float bottom, float top, float zNear, float zFar) {
    if (left == right || bottom == top || zNear == zFar || zNear <= 0f || zFar <= 0f) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
        return;
    }
    float near = zNear;
    float far = zFar;
    float width = right - left;
    float height = top - bottom;
    float depth = far - near;
    float[] matrix = new float[16];
    matrix[0] = (2f * near) / width;
    matrix[5] = (2f * near) / height;
    matrix[8] = (right + left) / width;
    matrix[9] = (top + bottom) / height;
    matrix[10] = -((far + near) / depth);
    matrix[11] = -1f;
    matrix[14] = -((2f * far * near) / depth);
    multiplyCurrentMatrix(matrix);
}

public final void glDepthRangef(float zNear, float zFar) {
    ogl.depthRangeNear = Math.max(0f, Math.min(1f, zNear));
    ogl.depthRangeFar = Math.max(0f, Math.min(1f, zFar));
}

public final void glRotatef(float angle, float x, float y, float z) {
    float magnitude = (float) Math.sqrt((x * x) + (y * y) + (z * z));
    if (magnitude <= 0.000001f) {
        return;
    }
    float nx = x / magnitude;
    float ny = y / magnitude;
    float nz = z / magnitude;
    float radians = (float) Math.toRadians(angle);
    float cos = (float) Math.cos(radians);
    float sin = (float) Math.sin(radians);
    float inverseCos = 1f - cos;
    float[] matrix = OglState.identityMatrix();
    matrix[0] = cos + (nx * nx * inverseCos);
    matrix[1] = (ny * nx * inverseCos) + (nz * sin);
    matrix[2] = (nz * nx * inverseCos) - (ny * sin);
    matrix[4] = (nx * ny * inverseCos) - (nz * sin);
    matrix[5] = cos + (ny * ny * inverseCos);
    matrix[6] = (nz * ny * inverseCos) + (nx * sin);
    matrix[8] = (nx * nz * inverseCos) + (ny * sin);
    matrix[9] = (ny * nz * inverseCos) - (nx * sin);
    matrix[10] = cos + (nz * nz * inverseCos);
    multiplyCurrentMatrix(matrix);
}

public final void glScalef(float x, float y, float z) {
    float[] matrix = OglState.identityMatrix();
    matrix[0] = x;
    matrix[5] = y;
    matrix[10] = z;
    multiplyCurrentMatrix(matrix);
}

public final void glTranslatef(float x, float y, float z) {
    float[] matrix = OglState.identityMatrix();
    matrix[12] = x;
    matrix[13] = y;
    matrix[14] = z;
    multiplyCurrentMatrix(matrix);
}

public final void glAlphaFunc(int func, float ref) {
    ogl.alphaFunc = func;
    ogl.alphaRef = Math.max(0f, Math.min(1f, ref));
}

public final void glDepthMask(boolean flag) {
    ogl.depthMask = flag;
}

public final void glDepthFunc(int func) {
    ogl.depthFunc = func;
}

public final void glBlendFunc(int sfactor, int dfactor) {
    if (!isValidBlendSrcFactor(sfactor) || !isValidBlendDstFactor(dfactor)) {
        ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
        return;
    }
    ogl.blendSrcFactor = sfactor;
    ogl.blendDstFactor = dfactor;
}

public final void glColor4f(float red, float green, float blue, float alpha) {
    ogl.color = ((clampOglChannel(alpha) & 0xFF) << 24)
            | ((clampOglChannel(red) & 0xFF) << 16)
            | ((clampOglChannel(green) & 0xFF) << 8)
            | (clampOglChannel(blue) & 0xFF);
    syncColorMaterial(unpackColor(ogl.color));
}

public final void glColor4ub(short red, short green, short blue, short alpha) {
    ogl.color = ((alpha & 0xFF) << 24)
            | ((red & 0xFF) << 16)
            | ((green & 0xFF) << 8)
            | (blue & 0xFF);
    syncColorMaterial(unpackColor(ogl.color));
}

public final void glLightModelf(int pname, float param) {
    glLightModelfv(pname, new float[]{param});
}

public final void glLightModelfv(int pname, float[] params) {
    if (params == null) {
        throw new NullPointerException("params");
    }
    switch (pname) {
        case GraphicsOGL.GL_LIGHT_MODEL_AMBIENT -> {
            if (params.length < 4) {
                throw new IllegalArgumentException("params");
            }
            copyColor(params, ogl.lightModelAmbient);
        }
        case GraphicsOGL.GL_LIGHT_MODEL_TWO_SIDE -> {
            if (params.length < 1) {
                throw new IllegalArgumentException("params");
            }
            ogl.lightModelTwoSide = params[0] != 0f;
        }
        default -> ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
    }
}

public final void glLightf(int light, int pname, float param) {
    glLightfv(light, pname, new float[]{param});
}

public final void glLightfv(int light, int pname, float[] params) {
    if (params == null) {
        throw new NullPointerException("params");
    }
    OglLight oglLight = ogl.light(light);
    if (oglLight == null) {
        ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
        return;
    }
    switch (pname) {
        case GraphicsOGL.GL_AMBIENT -> {
            requireLength(params, 4);
            copyColor(params, oglLight.ambient);
        }
        case GraphicsOGL.GL_DIFFUSE -> {
            requireLength(params, 4);
            copyColor(params, oglLight.diffuse);
        }
        case GraphicsOGL.GL_SPECULAR -> {
            requireLength(params, 4);
            copyColor(params, oglLight.specular);
        }
        case GraphicsOGL.GL_POSITION -> {
            requireLength(params, 4);
            multiply(eyeVectorTemp, ogl.modelViewMatrix, params[0], params[1], params[2], params[3]);
            oglLight.position[0] = eyeVectorTemp.x;
            oglLight.position[1] = eyeVectorTemp.y;
            oglLight.position[2] = eyeVectorTemp.z;
            oglLight.position[3] = eyeVectorTemp.w;
        }
        case GraphicsOGL.GL_SPOT_DIRECTION -> {
            requireLength(params, 3);
            transformLightDirection(ogl.modelViewMatrix, params[0], params[1], params[2], oglLight.spotDirection);
        }
        case GraphicsOGL.GL_SPOT_EXPONENT -> {
            requireLength(params, 1);
            if (params[0] < 0f || params[0] > 128f) {
                ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
                return;
            }
            oglLight.spotExponent = params[0];
        }
        case GraphicsOGL.GL_SPOT_CUTOFF -> {
            requireLength(params, 1);
            if ((params[0] < 0f || params[0] > 90f) && params[0] != 180f) {
                ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
                return;
            }
            oglLight.spotCutoff = params[0];
        }
        case GraphicsOGL.GL_CONSTANT_ATTENUATION -> {
            requireLength(params, 1);
            if (params[0] < 0f) {
                ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
                return;
            }
            oglLight.constantAttenuation = params[0];
        }
        case GraphicsOGL.GL_LINEAR_ATTENUATION -> {
            requireLength(params, 1);
            if (params[0] < 0f) {
                ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
                return;
            }
            oglLight.linearAttenuation = params[0];
        }
        case GraphicsOGL.GL_QUADRATIC_ATTENUATION -> {
            requireLength(params, 1);
            if (params[0] < 0f) {
                ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
                return;
            }
            oglLight.quadraticAttenuation = params[0];
        }
        default -> ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
    }
}

public final void glMaterialf(int face, int pname, float param) {
    glMaterialfv(face, pname, new float[]{param});
}

public final void glMaterialfv(int face, int pname, float[] params) {
    if (params == null) {
        throw new NullPointerException("params");
    }
    if (face != GraphicsOGL.GL_FRONT_AND_BACK) {
        ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
        return;
    }
    switch (pname) {
        case GraphicsOGL.GL_AMBIENT -> {
            requireLength(params, 4);
            if (!ogl.colorMaterialTracksAmbientAndDiffuse()) {
                copyColor(params, ogl.materialAmbient);
            }
        }
        case GraphicsOGL.GL_DIFFUSE -> {
            requireLength(params, 4);
            if (!ogl.colorMaterialTracksAmbientAndDiffuse()) {
                copyColor(params, ogl.materialDiffuse);
            }
        }
        case GraphicsOGL.GL_AMBIENT_AND_DIFFUSE -> {
            requireLength(params, 4);
            if (!ogl.colorMaterialTracksAmbientAndDiffuse()) {
                copyColor(params, ogl.materialAmbient);
                copyColor(params, ogl.materialDiffuse);
            }
        }
        case GraphicsOGL.GL_SPECULAR -> {
            requireLength(params, 4);
            copyColor(params, ogl.materialSpecular);
        }
        case GraphicsOGL.GL_EMISSION -> {
            requireLength(params, 4);
            copyColor(params, ogl.materialEmission);
        }
        case GraphicsOGL.GL_SHININESS -> {
            requireLength(params, 1);
            if (params[0] < 0f || params[0] > 128f) {
                ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
                return;
            }
            ogl.materialShininess = params[0];
        }
        default -> ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
    }
}

public final void glNormal3f(float nx, float ny, float nz) {
    ogl.currentNormal[0] = nx;
    ogl.currentNormal[1] = ny;
    ogl.currentNormal[2] = nz;
}

public final void glTexEnvi(int target, int pname, int param) {
    if (target != GraphicsOGL.GL_TEXTURE_ENV) {
        ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
        return;
    }
    switch (pname) {
        case GraphicsOGL.GL_TEXTURE_ENV_MODE -> ogl.activeTextureUnit().textureEnvMode = param;
        case GraphicsOGL.GL_COMBINE_RGB -> ogl.activeTextureUnit().combineRgb = param;
        case GraphicsOGL.GL_COMBINE_ALPHA -> ogl.activeTextureUnit().combineAlpha = param;
        case GraphicsOGL.GL_SRC0_RGB -> ogl.activeTextureUnit().srcRgb[0] = param;
        case GraphicsOGL.GL_SRC1_RGB -> ogl.activeTextureUnit().srcRgb[1] = param;
        case GraphicsOGL.GL_SRC2_RGB -> ogl.activeTextureUnit().srcRgb[2] = param;
        case GraphicsOGL.GL_SRC0_ALPHA -> ogl.activeTextureUnit().srcAlpha[0] = param;
        case GraphicsOGL.GL_SRC1_ALPHA -> ogl.activeTextureUnit().srcAlpha[1] = param;
        case GraphicsOGL.GL_SRC2_ALPHA -> ogl.activeTextureUnit().srcAlpha[2] = param;
        case GraphicsOGL.GL_OPERAND0_RGB -> ogl.activeTextureUnit().operandRgb[0] = param;
        case GraphicsOGL.GL_OPERAND1_RGB -> ogl.activeTextureUnit().operandRgb[1] = param;
        case GraphicsOGL.GL_OPERAND2_RGB -> ogl.activeTextureUnit().operandRgb[2] = param;
        case GraphicsOGL.GL_OPERAND0_ALPHA -> ogl.activeTextureUnit().operandAlpha[0] = param;
        case GraphicsOGL.GL_OPERAND1_ALPHA -> ogl.activeTextureUnit().operandAlpha[1] = param;
        case GraphicsOGL.GL_OPERAND2_ALPHA -> ogl.activeTextureUnit().operandAlpha[2] = param;
        case GraphicsOGL.GL_RGB_SCALE -> ogl.activeTextureUnit().rgbScale = sanitizeTextureScale(param);
        case GraphicsOGL.GL_ALPHA_SCALE -> ogl.activeTextureUnit().alphaScale = sanitizeTextureScale(param);
        default -> ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
    }
}

public final void glTexEnvf(int target, int pname, float param) {
    glTexEnvi(target, pname, Math.round(param));
}

public final void glTexEnvfv(int target, int pname, float[] params) {
    if (target != GraphicsOGL.GL_TEXTURE_ENV) {
        ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
        return;
    }
    if (params == null) {
        throw new NullPointerException("params");
    }
    if (pname == GraphicsOGL.GL_TEXTURE_ENV_COLOR) {
        if (params.length < 4) {
            throw new IllegalArgumentException("params");
        }
        ogl.activeTextureUnit().textureEnvColor = packColor(params[0], params[1], params[2], params[3]);
        return;
    }
    if (params.length < 1) {
        throw new IllegalArgumentException("params");
    }
    if (pname == GraphicsOGL.GL_RGB_SCALE) {
        ogl.activeTextureUnit().rgbScale = sanitizeTextureScale(Math.round(params[0]));
        return;
    }
    if (pname == GraphicsOGL.GL_ALPHA_SCALE) {
        ogl.activeTextureUnit().alphaScale = sanitizeTextureScale(Math.round(params[0]));
        return;
    }
    glTexEnvi(target, pname, Math.round(params[0]));
}

public final void glShadeModel(int mode) {
    ogl.shadeModel = mode;
}

public final void glClientActiveTexture(int texture) {
    if (texture < GraphicsOGL.GL_TEXTURE0 || texture >= GraphicsOGL.GL_TEXTURE0 + OGL_TEXTURE_UNIT_COUNT) {
        ogl.lastError = GraphicsOGL.GL_INVALID_ENUM; return;
    }
    ogl.clientActiveTexture = texture;
}

public final void glActiveTexture(int texture) {
    if (texture < GraphicsOGL.GL_TEXTURE0 || texture >= GraphicsOGL.GL_TEXTURE0 + OGL_TEXTURE_UNIT_COUNT) {
        ogl.lastError = GraphicsOGL.GL_INVALID_ENUM; return;
    }
    ogl.activeTextureIndex = texture - GraphicsOGL.GL_TEXTURE0;
}

public final void glMultiTexCoord4f(int target, float s, float t, float r, float q) {
    int unit = target - GraphicsOGL.GL_TEXTURE0;
    if (unit < 0 || unit >= OGL_TEXTURE_UNIT_COUNT) { ogl.lastError = GraphicsOGL.GL_INVALID_ENUM; return; }
    ogl.textureUnits[unit].currentU = s;
    ogl.textureUnits[unit].currentV = t;
    ogl.textureUnits[unit].currentR = r;
    ogl.textureUnits[unit].currentQ = q;
}

public final void glPixelStorei(int pname, int param) {
    if (pname == GraphicsOGL.GL_UNPACK_ALIGNMENT) {
        ogl.unpackAlignment = Math.max(1, param);
    }
}

public final void glHint(int target, int mode) {
}

public final void glFrontFace(int mode) {
    ogl.frontFace = mode;
}

public final void glCullFace(int mode) {
    ogl.cullFace = mode;
}

public final void glViewport(int x, int y, int width, int height) {
    if (width < 0 || height < 0) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
        return;
    }
    ogl.viewportX = x;
    ogl.viewportY = y;
    ogl.viewportWidth = width;
    ogl.viewportHeight = height;
}

public final void glTexParameterf(int target, int pname, float param) {
    OglTexture texture = ogl.boundTexture();
    if (texture == null || target != GraphicsOGL.GL_TEXTURE_2D) {
        return;
    }
    texture.setParameter(pname, Math.round(param));
}

public final void glTexParameteri(int target, int pname, int param) {
    glTexParameterf(target, pname, param);
}

public final void glBindTexture(int target, int texture) {
    if (target != GraphicsOGL.GL_TEXTURE_2D) {
        ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
        return;
    }
    if (texture != 0) {
        ogl.textures.computeIfAbsent(texture, ignored -> new OglTexture());
    }
    ogl.activeTextureUnit().boundTextureId = texture;
}

public final void glGenTextures(int n, int[] textures) {
    if (textures == null) {
        throw new NullPointerException("textures");
    }
    int count = Math.min(n, textures.length);
    for (int i = 0; i < count; i++) {
        textures[i] = SHARED_GL_OBJECT_STORE.createTextureId();
    }
}

public final void glGenTextures(int[] textures) {
    glGenTextures(textures == null ? 0 : textures.length, textures);
}

public final void glDeleteTextures(int n, int[] textures) {
    if (textures == null) {
        throw new NullPointerException("textures");
    }
    int count = Math.min(n, textures.length);
    for (int i = 0; i < count; i++) {
        int textureId = textures[i];
        if (textureId == 0) continue;
        ogl.textures.remove(textureId);
        hardware.onTextureDeleted(textureId);
        for (OglTextureUnit unit : ogl.textureUnits) {
            if (unit.boundTextureId == textureId) unit.boundTextureId = 0;
        }
    }
}

public final void glDeleteTextures(int[] textures) {
    glDeleteTextures(textures == null ? 0 : textures.length, textures);
}

public final void glCompressedTexImage2D(int target, int level, int internalformat, int width, int height, int border, int imageSize, DirectBuffer pixels) {
    if (target != GraphicsOGL.GL_TEXTURE_2D || level != 0 || border != 0) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
        return;
    }
    OglTexture texture = ogl.boundTexture();
    if (texture == null) {
        ogl.lastError = GraphicsOGL.GL_INVALID_OPERATION;
        return;
    }
    if (!(pixels instanceof com.nttdocomo.ui.ogl.ByteBuffer byteBuffer)) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
        return;
    }
    if (imageSize < 0 || imageSize > DirectBufferFactory.getSegmentLength(byteBuffer)) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
        return;
    }
    byte[] raw = new byte[imageSize];
    int offset = DirectBufferFactory.getSegmentOffset(byteBuffer);
    byteBuffer.get(offset, raw, 0, raw.length);
    if (!OglTexture.supportsCompressedInternalFormat(internalformat)) {
        ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
        return;
    }
    if (!texture.loadCompressed(internalformat, width, height, raw)) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
    }
}

public final void glCompressedTexImage2D(int target, int level, int internalformat, int width, int height, int border,
                                   com.nttdocomo.ui.ogl.ByteBuffer pixels) {
    if (pixels == null) {
        throw new NullPointerException("pixels");
    }
    glCompressedTexImage2D(target, level, internalformat, width, height, border,
            DirectBufferFactory.getSegmentLength(pixels), pixels);
}

public final void glTexImage2D(int target, int level, int internalformat, int width, int height, int border,
                         int format, int type, DirectBuffer pixels) {
    if (target != GraphicsOGL.GL_TEXTURE_2D || level != 0 || border != 0 || width <= 0 || height <= 0) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
        return;
    }
    OglTexture texture = ogl.boundTexture();
    if (texture == null) {
        ogl.lastError = GraphicsOGL.GL_INVALID_OPERATION;
        return;
    }
    if (!texture.loadUncompressed(width, height, format, type, pixels)) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
    }
}

public final void glCopyTexImage2D(int target, int level, int internalformat, int x, int y, int width, int height, int border) {
    if (target != GraphicsOGL.GL_TEXTURE_2D) { ogl.lastError = GraphicsOGL.GL_INVALID_ENUM; return; }
    if (level != 0 || border != 0 || width <= 0 || height <= 0 || width > OGL_MAX_TEXTURE_SIZE || height > OGL_MAX_TEXTURE_SIZE) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE; return;
    }
    if (!isTextureBaseFormat(internalformat)) { ogl.lastError = GraphicsOGL.GL_INVALID_ENUM; return; }
    OglTexture texture = ogl.boundTexture();
    if (texture == null) { ogl.lastError = GraphicsOGL.GL_INVALID_OPERATION; return; }
    hardware.flush();
    int[] copied = new int[width * height];
    for (int row = 0; row < height; row++) {
        int sourceY = host.surface().height() - 1 - (y + row);
        for (int column = 0; column < width; column++) {
            int sourceX = x + column;
            if (sourceX >= 0 && sourceX < host.surface().width() && sourceY >= 0 && sourceY < host.surface().height()) {
                copied[row * width + column] = texturePixel(host.surface().image().getRGB(sourceX, sourceY), internalformat);
            }
        }
    }
    texture.width = width; texture.height = height; texture.baseFormat = internalformat;
    texture.pixels = copied; texture.compressedInternalFormat = 0; texture.uploadRevision++;
}

public final void glCompressedTexSubImage2D(int target, int level, int xoffset, int yoffset, int width, int height,
                                           int format, int imageSize, DirectBuffer data) {
    if (target != GraphicsOGL.GL_TEXTURE_2D || !OglTexture.supportsCompressedInternalFormat(format)) {
        ogl.lastError = GraphicsOGL.GL_INVALID_ENUM; return;
    }
    OglTexture destination = ogl.boundTexture();
    if (destination == null || destination.pixels.length == 0 || destination.compressedInternalFormat != format) {
        ogl.lastError = GraphicsOGL.GL_INVALID_OPERATION; return;
    }
    if (level != 0 || !validTextureRegion(destination, xoffset, yoffset, width, height) || imageSize < 0
            || !(data instanceof com.nttdocomo.ui.ogl.ByteBuffer bytes) || imageSize > DirectBufferFactory.getSegmentLength(data)) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE; return;
    }
    if (width == 0 || height == 0) return;
    byte[] raw = new byte[imageSize];
    bytes.get(DirectBufferFactory.getSegmentOffset(data), raw, 0, imageSize);
    OglTexture decoded = new OglTexture();
    if (!decoded.loadCompressed(format, width, height, raw)) { ogl.lastError = GraphicsOGL.GL_INVALID_VALUE; return; }
    // Paletted STAR subimages are decoded using the same palette loader as complete uploads.
    for (int row = 0; row < height; row++) {
        System.arraycopy(decoded.pixels, row * width, destination.pixels, (yoffset + row) * destination.width + xoffset, width);
    }
    destination.uploadRevision++;
}

public final void glCompressedTexSubImage2D(int target, int level, int xoffset, int yoffset, int width, int height,
                                           int format, com.nttdocomo.ui.ogl.ByteBuffer data) {
    Objects.requireNonNull(data, "data");
    glCompressedTexSubImage2D(target, level, xoffset, yoffset, width, height, format, DirectBufferFactory.getSegmentLength(data), data);
}

private static boolean validTextureRegion(OglTexture texture, int x, int y, int width, int height) {
    return x >= 0 && y >= 0 && width >= 0 && height >= 0
            && (long) x + width <= texture.width && (long) y + height <= texture.height;
}

private static boolean isTextureBaseFormat(int format) {
    return format == GraphicsOGL.GL_RGB || format == GraphicsOGL.GL_RGBA || format == GraphicsOGL.GL_ALPHA
            || format == GraphicsOGL.GL_LUMINANCE || format == GraphicsOGL.GL_LUMINANCE_ALPHA;
}

private static int texturePixel(int pixel, int format) {
    int red = (pixel >>> 16) & 255;
    return switch (format) {
        case GraphicsOGL.GL_RGB -> pixel | 0xff000000;
        case GraphicsOGL.GL_ALPHA -> (pixel & 0xff000000) | 0x00ffffff;
        case GraphicsOGL.GL_LUMINANCE -> 0xff000000 | red * 0x010101;
        case GraphicsOGL.GL_LUMINANCE_ALPHA -> (pixel & 0xff000000) | red * 0x010101;
        default -> pixel;
    };
}

public final void glGenBuffers(int[] buffers) {
    if (buffers == null) {
        throw new NullPointerException("buffers");
    }
    for (int i = 0; i < buffers.length; i++) {
        buffers[i] = SHARED_GL_OBJECT_STORE.createBufferId();
    }
}

public final void glDeleteBuffers(int[] buffers) {
    if (buffers == null) {
        throw new NullPointerException("buffers");
    }
    for (int bufferId : buffers) {
        ogl.buffers.remove(bufferId);
        if (ogl.boundArrayBufferId == bufferId) {
            ogl.boundArrayBufferId = 0;
        }
        if (ogl.boundElementArrayBufferId == bufferId) {
            ogl.boundElementArrayBufferId = 0;
        }
    }
}

public final void glBindBuffer(int target, int buffer) {
    switch (target) {
        case GraphicsOGL.GL_ARRAY_BUFFER -> {
            if (buffer != 0) {
                ogl.buffers.computeIfAbsent(buffer, ignored -> new OglBufferObject());
            }
            ogl.boundArrayBufferId = buffer;
        }
        case GraphicsOGL.GL_ELEMENT_ARRAY_BUFFER -> {
            if (buffer != 0) {
                ogl.buffers.computeIfAbsent(buffer, ignored -> new OglBufferObject());
            }
            ogl.boundElementArrayBufferId = buffer;
        }
        default -> ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
    }
}

public final void glBufferData(int target, DirectBuffer data, int usage) {
    OglBufferObject buffer = ogl.boundBuffer(target);
    if (buffer == null) {
        ogl.lastError = GraphicsOGL.GL_INVALID_OPERATION;
        return;
    }
    if (data == null) {
        throw new NullPointerException("data");
    }
    byte[] bytes = copyBufferBytes(data);
    buffer.replace(bytes, usage);
}

public final void glBufferSubData(int target, int offset, DirectBuffer data) {
    OglBufferObject buffer = ogl.boundBuffer(target);
    if (buffer == null) {
        ogl.lastError = GraphicsOGL.GL_INVALID_OPERATION;
        return;
    }
    if (offset < 0) {
        throw new ArrayIndexOutOfBoundsException("offset");
    }
    if (data == null) {
        throw new NullPointerException("data");
    }
    byte[] bytes = copyBufferBytes(data);
    if (!buffer.update(offset, bytes)) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
    }
}

public final void glVertexPointer(int size, int type, int stride, DirectBuffer pointer) {
    ogl.vertexPointer = OglPointer.direct(size, type, stride, pointer);
}

public final void glVertexPointer(int size, int type, int stride, int pointer) {
    ogl.vertexPointer = OglPointer.bufferObject(size, type, stride, requireArrayBuffer(), pointer);
}

public final void glTexCoordPointer(int size, int type, int stride, DirectBuffer pointer) {
    ogl.clientTextureUnit().texCoordPointer = OglPointer.direct(size, type, stride, pointer);
}

public final void glTexCoordPointer(int size, int type, int stride, int pointer) {
    ogl.clientTextureUnit().texCoordPointer = OglPointer.bufferObject(size, type, stride, requireArrayBuffer(), pointer);
}

public final void glNormalPointer(int type, int stride, DirectBuffer pointer) {
    ogl.normalPointer = OglPointer.direct(3, type, stride, pointer);
}

public final void glNormalPointer(int type, int stride, int pointer) {
    ogl.normalPointer = OglPointer.bufferObject(3, type, stride, requireArrayBuffer(), pointer);
}

public final void glColorPointer(int size, int type, int stride, DirectBuffer pointer) {
    ogl.colorPointer = OglPointer.direct(size, type, stride, pointer);
}

public final void glColorPointer(int size, int type, int stride, int pointer) {
    ogl.colorPointer = OglPointer.bufferObject(size, type, stride, requireArrayBuffer(), pointer);
}

public final void glCurrentPaletteMatrixOES(int matrixpaletteindex) {
    if (matrixpaletteindex < 0 || matrixpaletteindex >= OGL_MAX_PALETTE_MATRICES) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
        return;
    }
    ogl.currentPaletteMatrix = matrixpaletteindex;
}

public final void glLoadPaletteFromModelViewMatrixOES() {
    ogl.paletteMatrices[ogl.currentPaletteMatrix] = ogl.modelViewMatrix.clone();
    ogl.markPaletteMatrixChanged(ogl.currentPaletteMatrix);
}

public final void glMatrixIndexPointerOES(int size, int type, int stride, DirectBuffer pointer) {
    ogl.matrixIndexPointer = OglPointer.direct(size, type, stride, pointer);
}

public final void glMatrixIndexPointerOES(int size, int type, int stride, int pointer) {
    ogl.matrixIndexPointer = OglPointer.bufferObject(size, type, stride, requireArrayBuffer(), pointer);
}

public final void glWeightPointerOES(int size, int type, int stride, DirectBuffer pointer) {
    ogl.weightPointer = OglPointer.direct(size, type, stride, pointer);
}

public final void glWeightPointerOES(int size, int type, int stride, int pointer) {
    ogl.weightPointer = OglPointer.bufferObject(size, type, stride, requireArrayBuffer(), pointer);
}

public final void glDrawArrays(int mode, int first, int count) {
    host.markOpenGlesActivity();
    drawOgl(mode, first, count, null);
}

public final void glDrawElements(int mode, int count, int type, DirectBuffer indices) {
    host.markOpenGlesActivity();
    if (type != GraphicsOGL.GL_UNSIGNED_SHORT) {
        ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
        return;
    }
    if (!(indices instanceof ShortBuffer)) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
        return;
    }
    drawOgl(mode, 0, count, OglIndexSource.direct((ShortBuffer) indices));
}

public final void glDrawElements(int mode, int count, int type, int indices) {
    host.markOpenGlesActivity();
    if (type != GraphicsOGL.GL_UNSIGNED_SHORT) {
        ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
        return;
    }
    if (indices < 0) {
        throw new ArrayIndexOutOfBoundsException("indices");
    }
    OglBufferObject buffer = ogl.boundElementArrayBuffer();
    if (buffer == null) {
        ogl.lastError = GraphicsOGL.GL_INVALID_OPERATION;
        return;
    }
    drawOgl(mode, 0, count, OglIndexSource.bufferObject(buffer, indices));
}

public final void glDrawElements(int mode, int count, DirectBuffer indices) {
    glDrawElements(mode, count, GraphicsOGL.GL_UNSIGNED_SHORT, indices);
}

public final void glFlush() {
    hardware.flush();
}

public final int glGetError() {
    int error = ogl.lastError;
    ogl.lastError = GraphicsOGL.GL_NO_ERROR;
    return error;
}

public final void glGetIntegerv(int pname, int[] params) {
    if (params == null) {
        throw new NullPointerException("params");
    }
    if (params.length < 1) {
        throw new IllegalArgumentException("params");
    }
    switch (pname) {
        case GraphicsOGL.GL_MAX_TEXTURE_SIZE -> params[0] = OGL_MAX_TEXTURE_SIZE;
        case GraphicsOGL.GL_MAX_VIEWPORT_DIMS -> {
            if (params.length < 2) throw new IllegalArgumentException("params");
            params[0] = OGL_MAX_TEXTURE_SIZE;
            params[1] = OGL_MAX_TEXTURE_SIZE;
        }
        case GraphicsOGL.GL_ACTIVE_TEXTURE -> params[0] = GraphicsOGL.GL_TEXTURE0 + ogl.activeTextureIndex;
        case GraphicsOGL.GL_CLIENT_ACTIVE_TEXTURE -> params[0] = ogl.clientActiveTexture;
        case GraphicsOGL.GL_TEXTURE_BINDING_2D -> params[0] = ogl.activeTextureUnit().boundTextureId;
        case GraphicsOGL.GL_VIEWPORT -> {
            if (params.length < 4) throw new IllegalArgumentException("params");
            params[0] = ogl.viewportX; params[1] = ogl.viewportY;
            params[2] = ogl.viewportWidth; params[3] = ogl.viewportHeight;
        }
        case GraphicsOGL.GL_SCISSOR_BOX -> {
            if (params.length < 4) throw new IllegalArgumentException("params");
            params[0] = ogl.scissorX; params[1] = ogl.scissorY;
            params[2] = ogl.scissorWidth; params[3] = ogl.scissorHeight;
        }
        case GraphicsOGL.GL_MAX_LIGHTS -> params[0] = 8;
        case GraphicsOGL.GL_MAX_TEXTURE_UNITS -> params[0] = OGL_TEXTURE_UNIT_COUNT;
        case GraphicsOGL.GL_DEPTH_BITS -> params[0] = OGL_DEPTH_BITS;
        case GraphicsOGL.GL_MAX_PALETTE_MATRICES_OES -> params[0] = OGL_MAX_PALETTE_MATRICES;
        case GraphicsOGL.GL_MAX_VERTEX_UNITS_OES -> params[0] = OGL_MAX_VERTEX_UNITS;
        default -> ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
    }
}

public final void glGetFloatv(int pname, float[] params) {
    if (params == null) {
        throw new NullPointerException("params");
    }
    switch (pname) {
        case GraphicsOGL.GL_MODELVIEW_MATRIX -> copyFloatState(ogl.modelViewMatrix, params, 16);
        case GraphicsOGL.GL_PROJECTION_MATRIX -> copyFloatState(ogl.projectionMatrix, params, 16);
        case GraphicsOGL.GL_TEXTURE_MATRIX -> copyFloatState(ogl.activeTextureUnit().textureMatrix, params, 16);
        case GraphicsOGL.GL_DEPTH_CLEAR_VALUE -> { requireLength(params, 1); params[0] = ogl.clearDepth; }
        case GraphicsOGL.GL_VIEWPORT -> {
            requireLength(params, 4);
            params[0] = ogl.viewportX;
            params[1] = ogl.viewportY;
            params[2] = ogl.viewportWidth;
            params[3] = ogl.viewportHeight;
        }
        case GraphicsOGL.GL_DEPTH_RANGE -> {
            requireLength(params, 2);
            params[0] = ogl.depthRangeNear;
            params[1] = ogl.depthRangeFar;
        }
        default -> ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
    }
}
private static int clampOglChannel(float value) {
    if (Float.isNaN(value)) {
        return 0;
    }
    float clamped = Math.max(0.0f, Math.min(1.0f, value));
    return Math.round(clamped * 255.0f);
}

private static int packColor(float red, float green, float blue, float alpha) {
    return ((clampOglChannel(alpha) & 0xFF) << 24)
            | ((clampOglChannel(red) & 0xFF) << 16)
            | ((clampOglChannel(green) & 0xFF) << 8)
            | (clampOglChannel(blue) & 0xFF);
}

private static void requireLength(float[] params, int minimumLength) {
    if (params.length < minimumLength) {
        throw new IllegalArgumentException("params");
    }
}

private static void copyColor(float[] source, float[] destination) {
    destination[0] = source[0];
    destination[1] = source[1];
    destination[2] = source[2];
    destination[3] = source[3];
}

private static void copyFloatState(float[] source, float[] destination, int requiredLength) {
    requireLength(destination, requiredLength);
    System.arraycopy(source, 0, destination, 0, requiredLength);
}

private void syncColorMaterial(float[] color) {
    if (!ogl.colorMaterialTracksAmbientAndDiffuse()) {
        return;
    }
    copyColor(color, ogl.materialAmbient);
    copyColor(color, ogl.materialDiffuse);
}

private void transformLightDirection(float[] matrix, float x, float y, float z, float[] destination) {
    if (matrix == null) {
        destination[0] = x;
        destination[1] = y;
        destination[2] = z;
        return;
    }
    destination[0] = (matrix[0] * x) + (matrix[4] * y) + (matrix[8] * z);
    destination[1] = (matrix[1] * x) + (matrix[5] * y) + (matrix[9] * z);
    destination[2] = (matrix[2] * x) + (matrix[6] * y) + (matrix[10] * z);
}

private int sanitizeTextureScale(int scale) {
    if (scale == 1 || scale == 2 || scale == 4) {
        return scale;
    }
    ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
    return 1;
}
private void loadMatrix(int mode, float[] matrix) {
    switch (mode) {
        case GraphicsOGL.GL_MODELVIEW -> {
            ogl.modelViewMatrix = matrix;
            ogl.standardModelViewConfigured = true;
            ogl.markModelViewMatrixChanged();
        }
        case GraphicsOGL.GL_PROJECTION -> {
            ogl.projectionMatrix = matrix;
            ogl.standardProjectionConfigured = true;
        }
        case GraphicsOGL.GL_TEXTURE -> ogl.activeTextureUnit().textureMatrix = matrix;
        case GraphicsOGL.GL_MATRIX_PALETTE_OES -> {
                ogl.paletteMatrices[ogl.currentPaletteMatrix] = matrix;
                ogl.markPaletteMatrixChanged(ogl.currentPaletteMatrix);
        }
        default -> {
            if (ogl.renderer.acceptsExtensionMatrixMode(mode)) {
                ogl.renderer.loadExtensionMatrix(mode, matrix);
            } else {
                ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
            }
        }
    }
}

private void multiplyCurrentMatrix(float[] matrix) {
    switch (ogl.matrixMode) {
        case GraphicsOGL.GL_MODELVIEW -> {
            ogl.modelViewMatrix = multiplyMatrices(ogl.modelViewMatrix, matrix);
            ogl.standardModelViewConfigured = true;
            ogl.markModelViewMatrixChanged();
        }
        case GraphicsOGL.GL_PROJECTION -> {
            ogl.projectionMatrix = multiplyMatrices(ogl.projectionMatrix, matrix);
            ogl.standardProjectionConfigured = true;
        }
        case GraphicsOGL.GL_TEXTURE ->
                ogl.activeTextureUnit().textureMatrix = multiplyMatrices(ogl.activeTextureUnit().textureMatrix, matrix);
        case GraphicsOGL.GL_MATRIX_PALETTE_OES -> {
                ogl.paletteMatrices[ogl.currentPaletteMatrix] = multiplyMatrices(
                        ogl.paletteMatrices[ogl.currentPaletteMatrix],
                        matrix);
                ogl.markPaletteMatrixChanged(ogl.currentPaletteMatrix);
        }
        default -> {
            if (ogl.renderer.acceptsExtensionMatrixMode(ogl.matrixMode)) {
                ogl.renderer.multiplyExtensionMatrix(ogl.matrixMode, matrix);
            } else {
                ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
            }
        }
    }
}

private static float[] multiplyMatrices(float[] left, float[] right) {
    float[] product = new float[16];
    for (int column = 0; column < 4; column++) {
        int columnOffset = column * 4;
        for (int row = 0; row < 4; row++) {
            product[columnOffset + row] =
                    left[row] * right[columnOffset]
                            + left[row + 4] * right[columnOffset + 1]
                            + left[row + 8] * right[columnOffset + 2]
                            + left[row + 12] * right[columnOffset + 3];
        }
    }
    return product;
}

private void pushCurrentMatrix(int mode) {
    switch (mode) {
        case GraphicsOGL.GL_MODELVIEW -> ogl.modelViewStack.push(ogl.modelViewMatrix.clone());
        case GraphicsOGL.GL_PROJECTION -> ogl.projectionStack.push(ogl.projectionMatrix.clone());
        case GraphicsOGL.GL_TEXTURE -> ogl.activeTextureUnit().textureStack.push(ogl.activeTextureUnit().textureMatrix.clone());
        case GraphicsOGL.GL_MATRIX_PALETTE_OES ->
                ogl.paletteMatrixStacks[ogl.currentPaletteMatrix].push(ogl.paletteMatrices[ogl.currentPaletteMatrix].clone());
        default -> {
            if (ogl.renderer.acceptsExtensionMatrixMode(mode)) {
                ogl.renderer.pushExtensionMatrix(mode);
            } else {
                ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
            }
        }
    }
}

private void popCurrentMatrix(int mode) {
    switch (mode) {
        case GraphicsOGL.GL_MODELVIEW -> {
            if (ogl.modelViewStack.isEmpty()) {
                ogl.lastError = GraphicsOGL.GL_STACK_UNDERFLOW;
                return;
            }
            ogl.modelViewMatrix = ogl.modelViewStack.pop();
            ogl.standardModelViewConfigured = true;
            ogl.markModelViewMatrixChanged();
        }
        case GraphicsOGL.GL_PROJECTION -> {
            if (ogl.projectionStack.isEmpty()) {
                ogl.lastError = GraphicsOGL.GL_STACK_UNDERFLOW;
                return;
            }
            ogl.projectionMatrix = ogl.projectionStack.pop();
            ogl.standardProjectionConfigured = true;
        }
        case GraphicsOGL.GL_TEXTURE -> {
            if (ogl.activeTextureUnit().textureStack.isEmpty()) {
                ogl.lastError = GraphicsOGL.GL_STACK_UNDERFLOW;
                return;
            }
            ogl.activeTextureUnit().textureMatrix = ogl.activeTextureUnit().textureStack.pop();
        }
        case GraphicsOGL.GL_MATRIX_PALETTE_OES -> {
            if (ogl.paletteMatrixStacks[ogl.currentPaletteMatrix].isEmpty()) {
                ogl.lastError = GraphicsOGL.GL_STACK_UNDERFLOW;
                return;
            }
            ogl.paletteMatrices[ogl.currentPaletteMatrix] = ogl.paletteMatrixStacks[ogl.currentPaletteMatrix].pop();
            ogl.markPaletteMatrixChanged(ogl.currentPaletteMatrix);
        }
        default -> {
            if (ogl.renderer.acceptsExtensionMatrixMode(mode)) {
                if (!ogl.renderer.popExtensionMatrix(mode)) {
                    ogl.lastError = GraphicsOGL.GL_STACK_UNDERFLOW;
                }
            } else {
                ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
            }
        }
    }
}

private OglBufferObject requireArrayBuffer() {
    OglBufferObject buffer = ogl.boundArrayBuffer();
    if (buffer == null) {
        ogl.lastError = GraphicsOGL.GL_INVALID_OPERATION;
    }
    return buffer;
}

private static byte[] copyBufferBytes(DirectBuffer data) {
    if (data instanceof ByteBuffer byteBuffer) {
        int offset = DirectBufferFactory.getSegmentOffset(byteBuffer);
        int length = DirectBufferFactory.getSegmentLength(byteBuffer);
        byte[] raw = new byte[length];
        byteBuffer.get(offset, raw, 0, raw.length);
        return raw;
    }
    if (data instanceof ShortBuffer shortBuffer) {
        int offset = DirectBufferFactory.getSegmentOffset(shortBuffer);
        int length = DirectBufferFactory.getSegmentLength(shortBuffer);
        short[] raw = new short[length];
        shortBuffer.get(offset, raw, 0, raw.length);
        byte[] bytes = new byte[raw.length * 2];
        for (int i = 0; i < raw.length; i++) {
            int value = raw[i] & 0xFFFF;
            int byteOffset = i * 2;
            bytes[byteOffset] = (byte) value;
            bytes[byteOffset + 1] = (byte) (value >>> 8);
        }
        return bytes;
    }
    if (data instanceof FloatBuffer floatBuffer) {
        int offset = DirectBufferFactory.getSegmentOffset(floatBuffer);
        int length = DirectBufferFactory.getSegmentLength(floatBuffer);
        float[] raw = new float[length];
        floatBuffer.get(offset, raw, 0, raw.length);
        byte[] bytes = new byte[raw.length * 4];
        for (int i = 0; i < raw.length; i++) {
            int value = Float.floatToIntBits(raw[i]);
            int byteOffset = i * 4;
            bytes[byteOffset] = (byte) value;
            bytes[byteOffset + 1] = (byte) (value >>> 8);
            bytes[byteOffset + 2] = (byte) (value >>> 16);
            bytes[byteOffset + 3] = (byte) (value >>> 24);
        }
        return bytes;
    }
    if (data instanceof IntBuffer intBuffer) {
        int offset = DirectBufferFactory.getSegmentOffset(intBuffer);
        int length = DirectBufferFactory.getSegmentLength(intBuffer);
        int[] raw = new int[length];
        intBuffer.get(offset, raw, 0, raw.length);
        byte[] bytes = new byte[raw.length * 4];
        for (int i = 0; i < raw.length; i++) {
            int value = raw[i];
            int byteOffset = i * 4;
            bytes[byteOffset] = (byte) value;
            bytes[byteOffset + 1] = (byte) (value >>> 8);
            bytes[byteOffset + 2] = (byte) (value >>> 16);
            bytes[byteOffset + 3] = (byte) (value >>> 24);
        }
        return bytes;
    }
    throw new IllegalArgumentException("data");
}

private void drawOgl(int mode, int first, int count, OglIndexSource indexSource) {
    // An earlier error remains reportable, but must not suppress subsequent valid draws.
    int pendingError = ogl.lastError;
    ogl.lastError = GraphicsOGL.GL_NO_ERROR;
    try {
        drawOglCommand(mode, first, count, indexSource);
    } finally {
        if (pendingError != GraphicsOGL.GL_NO_ERROR) ogl.lastError = pendingError;
    }
}

private void drawOglCommand(int mode, int first, int count, OglIndexSource indexSource) {
    if (ogl.vertexPointer == null || count <= 0) {
        return;
    }
    if (usesHardwareRenderer() && hardware.draw(mode, first, count, indexSource)) {
        return;
    }
    hardware.flush();
    host.onSoftwareSurfaceMutation();
    software.draw(mode, first, count, indexSource);
}

    // Shared transform and buffer-decoding helpers used by both backends.
void transformVertex(ClipVector target, ClipVector eyeTarget, float x, float y, float z, int vertexIndex, boolean useExtensionMatrices) {
    if (ogl.usesMatrixPalette()) {
        float eyeX = 0f;
        float eyeY = 0f;
        float eyeZ = 0f;
        float eyeW = 0f;
        int unitCount = Math.min(
                Math.min(ogl.matrixIndexPointer.size(), ogl.weightPointer.size()),
                OGL_MAX_VERTEX_UNITS);
        boolean weighted = false;
        for (int unit = 0; unit < unitCount; unit++) {
            int matrixIndex = readUnsignedByteComponent(ogl.matrixIndexPointer, vertexIndex, unit);
            if (ogl.lastError != GraphicsOGL.GL_NO_ERROR) {
                return;
            }
            if (matrixIndex < 0 || matrixIndex >= OGL_MAX_PALETTE_MATRICES) {
                ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
                return;
            }
            float weight = readFloatComponent(ogl.weightPointer, vertexIndex, unit);
            if (ogl.lastError != GraphicsOGL.GL_NO_ERROR) {
                return;
            }
            if (Math.abs(weight) < 0.000001f) {
                continue;
            }
            multiply(clipVectorTemp, ogl.paletteMatrices[matrixIndex], x, y, z, 1f);
            eyeX += clipVectorTemp.x * weight;
            eyeY += clipVectorTemp.y * weight;
            eyeZ += clipVectorTemp.z * weight;
            eyeW += clipVectorTemp.w * weight;
            weighted = true;
        }
        if (weighted) {
            eyeTarget.set(eyeX, eyeY, eyeZ, eyeW);
            multiply(target, ogl.projectionMatrix, eyeX, eyeY, eyeZ, eyeW);
            return;
        }
    }
    if (useExtensionMatrices) {
        multiply(clipVectorTemp, ogl.renderer.extensionWorldMatrix(), x, y, z, 1f);
        eyeTarget.set(clipVectorTemp.x, clipVectorTemp.y, clipVectorTemp.z, clipVectorTemp.w);
        multiply(target, ogl.renderer.extensionCameraMatrix(), clipVectorTemp.x, clipVectorTemp.y, clipVectorTemp.z, clipVectorTemp.w);
        return;
    }
    multiply(eyeTarget, ogl.modelViewMatrix, x, y, z, 1f);
    multiply(target, ogl.projectionMatrix, eyeTarget.x, eyeTarget.y, eyeTarget.z, eyeTarget.w);
}

void transformNormal(ClipVector target, float nx, float ny, float nz, int vertexIndex) {
    if (ogl.usesMatrixPalette()) {
        float eyeNx = 0f;
        float eyeNy = 0f;
        float eyeNz = 0f;
        int unitCount = Math.min(
                Math.min(ogl.matrixIndexPointer.size(), ogl.weightPointer.size()),
                OGL_MAX_VERTEX_UNITS);
        boolean weighted = false;
        for (int unit = 0; unit < unitCount; unit++) {
            int matrixIndex = readUnsignedByteComponent(ogl.matrixIndexPointer, vertexIndex, unit);
            if (ogl.lastError != GraphicsOGL.GL_NO_ERROR) {
                return;
            }
            float weight = readFloatComponent(ogl.weightPointer, vertexIndex, unit);
            if (ogl.lastError != GraphicsOGL.GL_NO_ERROR) {
                return;
            }
            if (Math.abs(weight) < 0.000001f) {
                continue;
            }
            transformNormalByMatrix(
                    ogl.normalMatrixForPalette(matrixIndex),
                    ogl.normalMatrixValidForPalette(matrixIndex),
                    nx,
                    ny,
                    nz,
                    clipVectorTemp);
            eyeNx += clipVectorTemp.x * weight;
            eyeNy += clipVectorTemp.y * weight;
            eyeNz += clipVectorTemp.z * weight;
            weighted = true;
        }
        if (weighted) {
            target.set(eyeNx, eyeNy, eyeNz, 0f);
            return;
        }
    }
    transformNormalByMatrix(
            ogl.normalMatrixForModelView(),
            ogl.normalMatrixValidForModelView(),
            nx,
            ny,
            nz,
            target);
}

private void transformNormalByMatrix(float[] normalMatrix, boolean valid, float nx, float ny, float nz, ClipVector target) {
    if (!valid) {
        target.set(nx, ny, nz, 0f);
        return;
    }
    target.set(
            (normalMatrix[0] * nx) + (normalMatrix[3] * ny) + (normalMatrix[6] * nz),
            (normalMatrix[1] * nx) + (normalMatrix[4] * ny) + (normalMatrix[7] * nz),
            (normalMatrix[2] * nx) + (normalMatrix[5] * ny) + (normalMatrix[8] * nz),
            0f
    );
    if (ogl.normalizeEnabled || ogl.rescaleNormalEnabled) {
        float length = vectorLength(target.x, target.y, target.z);
        if (length > 0.000001f) {
            float inverseLength = 1f / length;
            target.x *= inverseLength;
            target.y *= inverseLength;
            target.z *= inverseLength;
        }
    }
}

void resolveEyeNormal(ClipVector target, int vertexIndex, boolean backFace) {
    float nx;
    float ny;
    float nz;
    if (!ogl.normalArrayEnabled || ogl.normalPointer == null) {
        nx = ogl.currentNormal[0];
        ny = ogl.currentNormal[1];
        nz = ogl.currentNormal[2];
    } else {
        nx = readNormalComponent(ogl.normalPointer, vertexIndex, 0);
        if (ogl.lastError != GraphicsOGL.GL_NO_ERROR) {
            target.set(0f, 0f, 1f, 0f);
            return;
        }
        ny = readNormalComponent(ogl.normalPointer, vertexIndex, 1);
        if (ogl.lastError != GraphicsOGL.GL_NO_ERROR) {
            target.set(0f, 0f, 1f, 0f);
            return;
        }
        nz = readNormalComponent(ogl.normalPointer, vertexIndex, 2);
        if (ogl.lastError != GraphicsOGL.GL_NO_ERROR) {
            target.set(0f, 0f, 1f, 0f);
            return;
        }
    }
    transformNormal(target, nx, ny, nz, vertexIndex);
    float length = vectorLength(target.x, target.y, target.z);
    if (length <= 0.000001f) {
        target.set(0f, 0f, 0f, 0f);
        return;
    }
    float inverseLength = 1f / length;
    target.x *= inverseLength;
    target.y *= inverseLength;
    target.z *= inverseLength;
    if (backFace) {
        target.x = -target.x;
        target.y = -target.y;
        target.z = -target.z;
    }
}

int computeLightingColor(ClipVector eyePosition, float normalX, float normalY, float normalZ,
                                 float ambientRed, float ambientGreen, float ambientBlue,
                                 float diffuseRed, float diffuseGreen, float diffuseBlue, float diffuseAlpha,
                                 float specularRed, float specularGreen, float specularBlue,
                                 float emissionRed, float emissionGreen, float emissionBlue,
                                 float shininess) {
    float red = emissionRed + (ambientRed * ogl.lightModelAmbient[0]);
    float green = emissionGreen + (ambientGreen * ogl.lightModelAmbient[1]);
    float blue = emissionBlue + (ambientBlue * ogl.lightModelAmbient[2]);
    for (int i = 0; i < ogl.lights.length; i++) {
        OglLight light = ogl.lights[i];
        if (!ogl.lightEnabled[i]) {
            continue;
        }
        float lightX;
        float lightY;
        float lightZ;
        float attenuation;
        float lightDistance = 0f;
        if (Math.abs(light.position[3]) < 0.000001f) {
            float length = vectorLength(light.position[0], light.position[1], light.position[2]);
            if (length <= 0.000001f) {
                lightX = 0f;
                lightY = 0f;
                lightZ = 0f;
            } else {
                float inverseLength = 1f / length;
                lightX = light.position[0] * inverseLength;
                lightY = light.position[1] * inverseLength;
                lightZ = light.position[2] * inverseLength;
            }
            attenuation = 1f;
        } else {
            float lx = light.position[0] - eyePosition.x;
            float ly = light.position[1] - eyePosition.y;
            float lz = light.position[2] - eyePosition.z;
            lightDistance = vectorLength(lx, ly, lz);
            if (lightDistance > 0.000001f) {
                float inverseDistance = 1f / lightDistance;
                lightX = lx * inverseDistance;
                lightY = ly * inverseDistance;
                lightZ = lz * inverseDistance;
            } else {
                lightX = 0f;
                lightY = 0f;
                lightZ = 0f;
            }
            attenuation = 1f / Math.max(0.000001f, light.constantAttenuation
                    + (light.linearAttenuation * lightDistance)
                    + (light.quadraticAttenuation * lightDistance * lightDistance));
        }
        float spotlight = 1f;
        if (light.spotCutoff != 180f) {
            float spotLength = vectorLength(light.spotDirection[0], light.spotDirection[1], light.spotDirection[2]);
            float spotX = 0f;
            float spotY = 0f;
            float spotZ = 0f;
            if (spotLength > 0.000001f) {
                float inverseSpotLength = 1f / spotLength;
                spotX = light.spotDirection[0] * inverseSpotLength;
                spotY = light.spotDirection[1] * inverseSpotLength;
                spotZ = light.spotDirection[2] * inverseSpotLength;
            }
            float spotCos = dot(-lightX, -lightY, -lightZ, spotX, spotY, spotZ);
            float cutoffCos = (float) Math.cos(Math.toRadians(light.spotCutoff));
            if (spotCos < cutoffCos) {
                spotlight = 0f;
            } else {
                spotlight = (float) Math.pow(Math.max(0f, spotCos), light.spotExponent);
            }
        }
        float scale = attenuation * spotlight;
        if (scale <= 0f) {
            continue;
        }
        red += ambientRed * light.ambient[0] * scale;
        green += ambientGreen * light.ambient[1] * scale;
        blue += ambientBlue * light.ambient[2] * scale;

        float diffuseFactor = Math.max(0f, dot(normalX, normalY, normalZ, lightX, lightY, lightZ));
        red += diffuseRed * light.diffuse[0] * diffuseFactor * scale;
        green += diffuseGreen * light.diffuse[1] * diffuseFactor * scale;
        blue += diffuseBlue * light.diffuse[2] * diffuseFactor * scale;

        if (diffuseFactor > 0f && shininess > 0f
                && (specularRed != 0f || specularGreen != 0f || specularBlue != 0f)
                && (light.specular[0] != 0f || light.specular[1] != 0f || light.specular[2] != 0f)) {
            float halfX = lightX;
            float halfY = lightY;
            float halfZ = lightZ + 1f;
            float halfLength = vectorLength(halfX, halfY, halfZ);
            if (halfLength > 0.000001f) {
                float inverseHalfLength = 1f / halfLength;
                halfX *= inverseHalfLength;
                halfY *= inverseHalfLength;
                halfZ *= inverseHalfLength;
            }
            float specularFactor = (float) Math.pow(Math.max(0f,
                    dot(normalX, normalY, normalZ, halfX, halfY, halfZ)), shininess);
            red += specularRed * light.specular[0] * specularFactor * scale;
            green += specularGreen * light.specular[1] * specularFactor * scale;
            blue += specularBlue * light.specular[2] * specularFactor * scale;
        }
    }
    return packColor(red, green, blue, diffuseAlpha);
}

float readFloatComponent(OglPointer pointer, int vertexIndex, int componentIndex) {
    int byteOffset = pointer.componentByteOffset(vertexIndex, componentIndex);
    if (pointer.bufferObject() != null) {
        return readTypedFloat(pointer.type(), pointer.bufferObject().data(), byteOffset);
    }
    return switch (pointer.type()) {
        case GraphicsOGL.GL_FLOAT -> readDirectFloatComponent(pointer, byteOffset);
        case GraphicsOGL.GL_BYTE -> readDirectByteComponent(pointer, byteOffset);
        case GraphicsOGL.GL_SHORT -> readDirectShortComponent(pointer, byteOffset);
        default -> {
            ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
            yield 0f;
        }
    };
}

private float readDirectFloatComponent(OglPointer pointer, int byteOffset) {
    if (pointer.pointer() instanceof FloatBuffer floatBuffer) {
        if ((byteOffset & 3) != 0) {
            ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
            return 0f;
        }
        int elementIndex = DirectBufferFactory.getSegmentOffset(floatBuffer) + (byteOffset / 4);
        if (elementIndex < 0 || elementIndex >= DirectBufferFactory.getSegmentOffset(floatBuffer)
                + DirectBufferFactory.getSegmentLength(floatBuffer)) {
            ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
            return 0f;
        }
        return DirectBufferFactory.getFloat(floatBuffer, elementIndex);
    }
    if (pointer.pointer() instanceof ByteBuffer byteBuffer) {
        byte[] raw = new byte[4];
        int baseIndex = DirectBufferFactory.getSegmentOffset(byteBuffer) + byteOffset;
        if (baseIndex < 0 || baseIndex + raw.length > DirectBufferFactory.getSegmentOffset(byteBuffer)
                + DirectBufferFactory.getSegmentLength(byteBuffer)) {
            ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
            return 0f;
        }
        byteBuffer.get(baseIndex, raw, 0, raw.length);
        return readFloat(raw, 0);
    }
    ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
    return 0f;
}

int readColorComponent(OglPointer pointer, int vertexIndex, int componentIndex) {
    return switch (pointer.type()) {
        case GraphicsOGL.GL_UNSIGNED_BYTE -> readUnsignedByteComponent(pointer, vertexIndex, componentIndex);
        case GraphicsOGL.GL_FLOAT -> clampOglChannel(readFloatComponent(pointer, vertexIndex, componentIndex));
        default -> {
            ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
            yield 0;
        }
    };
}

float readNormalComponent(OglPointer pointer, int vertexIndex, int componentIndex) {
    int byteOffset = pointer.componentByteOffset(vertexIndex, componentIndex);
    if (pointer.bufferObject() != null) {
        return readTypedFloat(pointer.type(), pointer.bufferObject().data(), byteOffset);
    }
    return switch (pointer.type()) {
        case GraphicsOGL.GL_FLOAT -> readFloatComponent(pointer, vertexIndex, componentIndex);
        case GraphicsOGL.GL_BYTE -> readDirectByteComponent(pointer, byteOffset);
        case GraphicsOGL.GL_SHORT -> readDirectShortComponent(pointer, byteOffset);
        default -> {
            ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
            yield 0f;
        }
    };
}

int readUnsignedByteComponent(OglPointer pointer, int vertexIndex, int componentIndex) {
    int byteOffset = pointer.componentByteOffset(vertexIndex, componentIndex);
    if (pointer.bufferObject() != null) {
        return readUnsignedByte(pointer.bufferObject().data(), byteOffset);
    }
    if (pointer.pointer() instanceof ByteBuffer byteBuffer) {
        int baseIndex = DirectBufferFactory.getSegmentOffset(byteBuffer) + byteOffset;
        if (baseIndex < 0 || baseIndex >= DirectBufferFactory.getSegmentOffset(byteBuffer)
                + DirectBufferFactory.getSegmentLength(byteBuffer)) {
            ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
            return 0;
        }
        byte[] raw = new byte[1];
        byteBuffer.get(baseIndex, raw, 0, 1);
        return raw[0] & 0xFF;
    }
    ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
    return 0;
}

private float readDirectByteComponent(OglPointer pointer, int byteOffset) {
    if (!(pointer.pointer() instanceof ByteBuffer byteBuffer)) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
        return 0f;
    }
    int baseIndex = DirectBufferFactory.getSegmentOffset(byteBuffer) + byteOffset;
    if (baseIndex < 0 || baseIndex >= DirectBufferFactory.getSegmentOffset(byteBuffer)
            + DirectBufferFactory.getSegmentLength(byteBuffer)) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
        return 0f;
    }
    byte[] raw = new byte[1];
    byteBuffer.get(baseIndex, raw, 0, 1);
    return raw[0];
}

private float readDirectShortComponent(OglPointer pointer, int byteOffset) {
    if (pointer.pointer() instanceof ShortBuffer shortBuffer) {
        if ((byteOffset & 1) != 0) {
            ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
            return 0f;
        }
        int elementIndex = DirectBufferFactory.getSegmentOffset(shortBuffer) + (byteOffset / 2);
        if (elementIndex < 0 || elementIndex >= DirectBufferFactory.getSegmentOffset(shortBuffer)
                + DirectBufferFactory.getSegmentLength(shortBuffer)) {
            ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
            return 0f;
        }
        return DirectBufferFactory.getShort(shortBuffer, elementIndex);
    }
    if (pointer.pointer() instanceof ByteBuffer byteBuffer) {
        int baseIndex = DirectBufferFactory.getSegmentOffset(byteBuffer) + byteOffset;
        if (baseIndex < 0 || baseIndex + 1 >= DirectBufferFactory.getSegmentOffset(byteBuffer)
                + DirectBufferFactory.getSegmentLength(byteBuffer)) {
            ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
            return 0f;
        }
        byte[] raw = new byte[2];
        byteBuffer.get(baseIndex, raw, 0, raw.length);
        return readSignedShort(raw, 0);
    }
    ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
    return 0f;
}

private float readTypedFloat(int type, byte[] data, int byteOffset) {
    return switch (type) {
        case GraphicsOGL.GL_FLOAT -> readFloat(data, byteOffset);
        case GraphicsOGL.GL_BYTE -> readSignedByte(data, byteOffset);
        case GraphicsOGL.GL_SHORT -> readSignedShort(data, byteOffset);
        default -> {
            ogl.lastError = GraphicsOGL.GL_INVALID_ENUM;
            yield 0f;
        }
    };
}

private static int readUnsignedShort(byte[] data, int byteOffset) {
    if (byteOffset < 0 || byteOffset + 1 >= data.length) {
        return -1;
    }
    return (data[byteOffset] & 0xFF) | ((data[byteOffset + 1] & 0xFF) << 8);
}

private float readSignedByte(byte[] data, int byteOffset) {
    if (byteOffset < 0 || byteOffset >= data.length) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
        return 0f;
    }
    return data[byteOffset];
}

private float readSignedShort(byte[] data, int byteOffset) {
    if (byteOffset < 0 || byteOffset + 1 >= data.length) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
        return 0f;
    }
    return (short) ((data[byteOffset] & 0xFF) | ((data[byteOffset + 1] & 0xFF) << 8));
}

private int readUnsignedByte(byte[] data, int byteOffset) {
    if (byteOffset < 0 || byteOffset >= data.length) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
        return 0;
    }
    return data[byteOffset] & 0xFF;
}

private float readFloat(byte[] data, int byteOffset) {
    if (byteOffset < 0 || byteOffset + 3 >= data.length) {
        ogl.lastError = GraphicsOGL.GL_INVALID_VALUE;
        return 0f;
    }
    int bits = (data[byteOffset] & 0xFF)
            | ((data[byteOffset + 1] & 0xFF) << 8)
            | ((data[byteOffset + 2] & 0xFF) << 16)
            | ((data[byteOffset + 3] & 0xFF) << 24);
    return Float.intBitsToFloat(bits);
}

void prepareSoftwareDraw() {
    OglTextureUnit unit0 = ogl.textureUnits[0], unit1 = ogl.textureUnits[1];
    softwareTexture0 = unit0.enabled(ogl.textures) && !preservesPreviousColor(unit0) ? unit0.boundTexture(ogl.textures) : null;
    softwareTexture1 = unit1.enabled(ogl.textures) && !preservesPreviousColor(unit1) ? unit1.boundTexture(ogl.textures) : null;
    softwareSample0 = softwareTexture0 != null && usesTextureSample(unit0);
    softwareSample1 = softwareTexture1 != null && usesTextureSample(unit1);
    unit0.packedModulate = isTexturePreviousModulate(unit0);
    unit1.packedModulate = isTexturePreviousModulate(unit1);
    int reference = Float.floatToIntBits(ogl.alphaRef);
    if (softwareAlphaFunction != ogl.alphaFunc || softwareAlphaReference != reference
            || softwareAlphaEnabled != ogl.alphaTestEnabled) {
        softwareAlphaFunction = ogl.alphaFunc;
        softwareAlphaReference = reference;
        softwareAlphaEnabled = ogl.alphaTestEnabled;
        for (int alpha = 0; alpha < 256; alpha++) softwareAlphaPass[alpha] = passesAlphaTestAlpha(alpha);
    }
}

boolean usesSoftwareTextureCoordinate(int unit) {
    return unit == 0 ? softwareSample0 : softwareSample1;
}

private static boolean addsConstantRgb(OglTextureUnit unit) {
    return unit.combineRgb == GraphicsOGL.GL_ADD
            && unit.operandRgb[0] == GraphicsOGL.GL_SRC_COLOR && unit.operandRgb[1] == GraphicsOGL.GL_SRC_COLOR
            && ((unit.srcRgb[0] == GraphicsOGL.GL_CONSTANT && unit.srcRgb[1] == GraphicsOGL.GL_PREVIOUS)
            || (unit.srcRgb[1] == GraphicsOGL.GL_CONSTANT && unit.srcRgb[0] == GraphicsOGL.GL_PREVIOUS));
}

private static boolean addsConstantAlpha(OglTextureUnit unit) {
    return unit.combineAlpha == GraphicsOGL.GL_ADD
            && unit.operandAlpha[0] == GraphicsOGL.GL_SRC_ALPHA && unit.operandAlpha[1] == GraphicsOGL.GL_SRC_ALPHA
            && ((unit.srcAlpha[0] == GraphicsOGL.GL_CONSTANT && unit.srcAlpha[1] == GraphicsOGL.GL_PREVIOUS)
            || (unit.srcAlpha[1] == GraphicsOGL.GL_CONSTANT && unit.srcAlpha[0] == GraphicsOGL.GL_PREVIOUS));
}

private static boolean preservesPreviousColor(OglTextureUnit unit) {
    if (unit.textureEnvMode != GraphicsOGL.GL_COMBINE || unit.rgbScale != 1 || unit.alphaScale != 1) return false;
    boolean rgb = (unit.combineRgb == GraphicsOGL.GL_REPLACE && unit.srcRgb[0] == GraphicsOGL.GL_PREVIOUS
            && unit.operandRgb[0] == GraphicsOGL.GL_SRC_COLOR)
            || (addsConstantRgb(unit) && (unit.textureEnvColor & 0x00FFFFFF) == 0);
    boolean alpha = (unit.combineAlpha == GraphicsOGL.GL_REPLACE && unit.srcAlpha[0] == GraphicsOGL.GL_PREVIOUS
            && unit.operandAlpha[0] == GraphicsOGL.GL_SRC_ALPHA)
            || (addsConstantAlpha(unit) && (unit.textureEnvColor >>> 24) == 0);
    return rgb && alpha;
}

private static int combineArgumentCount(int operation) {
    return switch (operation) {
        case GraphicsOGL.GL_REPLACE -> 1;
        case GraphicsOGL.GL_INTERPOLATE -> 3;
        case GraphicsOGL.GL_MODULATE, GraphicsOGL.GL_ADD, GraphicsOGL.GL_ADD_SIGNED, GraphicsOGL.GL_SUBTRACT -> 2;
        default -> 0;
    };
}

private static boolean usesTextureSample(OglTextureUnit unit) {
    if (unit.textureEnvMode != GraphicsOGL.GL_COMBINE) return true;
    int rgbArguments = combineArgumentCount(unit.combineRgb), alphaArguments = combineArgumentCount(unit.combineAlpha);
    if (rgbArguments == 0 || alphaArguments == 0) return true;
    for (int i = 0; i < rgbArguments; i++) {
        if (unit.srcRgb[i] == GraphicsOGL.GL_TEXTURE) return true;
    }
    for (int i = 0; i < alphaArguments; i++) {
        if (unit.srcAlpha[i] == GraphicsOGL.GL_TEXTURE) return true;
    }
    return false;
}

static final class SpriteScratch {
    private static final int MAX_CACHED_PIXELS = 65536;
    int[] left = new int[0], right = new int[0], weight = new int[0];
    int[] colors = new int[0], rowGeneration = new int[0];
    java.lang.ref.WeakReference<OglTexture> cachedTexture;
    int generation, revision, columns, rows, primary, filterMin, filterMag, wrapS, wrapT, textureWidth, textureHeight, format, textureFunction;
    long originU, originV, extentX, extentY;
    float u0, v0, u1, v1;

    void ensureColumns(int count) {
        if (left.length >= count) return;
        left = new int[count]; right = new int[count]; weight = new int[count];
    }

    boolean cacheRows(OglTexture texture, int color, int function, int count, int height, long startU, long startV,
                      long width, long depth, float leftU, float topV, float rightU, float bottomV) {
        if (texture == null || height <= 0 || (long) count * height > MAX_CACHED_PIXELS) return false;
        boolean sameTexture = cachedTexture != null && cachedTexture.get() == texture;
        if (sameTexture && textureWidth == texture.width && textureHeight == texture.height && format == texture.baseFormat
                && revision == texture.uploadRevision && columns == count && rows == height && primary == color && textureFunction == function
                && filterMin == texture.minFilter && filterMag == texture.magFilter && wrapS == texture.wrapS && wrapT == texture.wrapT
                && originU == startU && originV == startV && extentX == width && extentY == depth
                && u0 == leftU && v0 == topV && u1 == rightU && v1 == bottomV) return true;
        if (!sameTexture) cachedTexture = new java.lang.ref.WeakReference<>(texture);
        revision = texture.uploadRevision; columns = count; rows = height; primary = color; textureFunction = function;
        textureWidth = texture.width; textureHeight = texture.height; format = texture.baseFormat;
        filterMin = texture.minFilter; filterMag = texture.magFilter; wrapS = texture.wrapS; wrapT = texture.wrapT;
        originU = startU; originV = startV; extentX = width; extentY = depth;
        u0 = leftU; v0 = topV; u1 = rightU; v1 = bottomV;
        if (colors.length < count * height) colors = new int[count * height];
        if (rowGeneration.length < height) rowGeneration = new int[height];
        if (++generation == 0) { Arrays.fill(rowGeneration, 0); generation = 1; }
        return true;
    }
}

boolean drawSoftwareSprite(RasterVertex[] vertices, int[] pixels, float[] depth, Rectangle clip,
                            int width, int height, SpriteScratch scratch) {
    OglTextureUnit unit = ogl.textureUnits[0];
    RasterVertex a = vertices[0], b = vertices[1], c = vertices[2], d = vertices[3];
    long ax = Math.round((double) a.x * 256), ay = Math.round((double) a.y * 256);
    long bx = Math.round((double) b.x * 256), by = Math.round((double) b.y * 256);
    long cx = Math.round((double) c.x * 256), cy = Math.round((double) c.y * 256);
    long dx = Math.round((double) d.x * 256), dy = Math.round((double) d.y * 256);
    if ((ogl.lightingEnabled() && ogl.lightModelTwoSide)
            || (ogl.depthEnabled() && ogl.depthFunc != GraphicsOGL.GL_ALWAYS)
            || softwareTexture1 != null || (softwareTexture0 != null && unit.textureEnvMode != GraphicsOGL.GL_MODULATE && !unit.packedModulate)
            || a.color != b.color || a.color != c.color || a.color != d.color
            || a.reciprocalW != b.reciprocalW || a.reciprocalW != c.reciprocalW || a.reciprocalW != d.reciprocalW
            || a.depth != b.depth || a.depth != c.depth || a.depth != d.depth
            || ax != bx || cx != dx || ay != cy || by != dy
            || a.u != b.u || c.u != d.u || a.v != c.v || b.v != d.v
            || a.clipW <= 0 || b.clipW <= 0 || c.clipW <= 0 || d.clipW <= 0
            || ((clipCode(a) | clipCode(b) | clipCode(c) | clipCode(d)) & 48) != 0) return false;
    if (ax == cx || ay == by) return false;
    if (isCulled(a, b, c)) return true;
    long leftBound = Math.max(ogl.viewportX, (Math.min(ax, cx) + 127) >> 8);
    long rightBound = Math.min((long) ogl.viewportX + ogl.viewportWidth - 1, (Math.max(ax, cx) - 129) >> 8);
    long topBound = Math.max((long) height - ogl.viewportY - ogl.viewportHeight, (Math.min(ay, by) + 127) >> 8);
    long bottomBound = Math.min((long) height - ogl.viewportY - 1, (Math.max(ay, by) - 129) >> 8);
    int left = (int) Math.min(width, Math.max(0, leftBound));
    int right = (int) Math.max(-1, Math.min(width - 1L, rightBound));
    int top = (int) Math.min(height, Math.max(0, topBound));
    int bottom = (int) Math.max(-1, Math.min(height - 1L, bottomBound));
    if (clip != null) {
        left = Math.max(left, clip.x); right = Math.min(right, clip.x + clip.width - 1);
        top = Math.max(top, clip.y); bottom = Math.min(bottom, clip.y + clip.height - 1);
    }
    if (left > right || top > bottom) return true;
    OglTexture texture = softwareTexture0;
    boolean linear = texture != null && (texture.minFilter == GraphicsOGL.GL_LINEAR || texture.magFilter == GraphicsOGL.GL_LINEAR);
    int columns = right - left + 1;
    if (texture != null) {
        scratch.ensureColumns(columns);
        double step = ((double) c.u - a.u) * 256 / (cx - ax);
        double u = a.u + ((long) left * 256 + 128 - ax) * ((double) c.u - a.u) / (cx - ax);
        for (int x = 0; x < columns; x++, u += step) {
            float coordinate = OglTexture.wrapCoordinate((float) u, texture.wrapS);
            if (linear) {
                float position = coordinate * texture.width - 0.5f;
                int base = position < 0 ? -1 : (int) position;
                scratch.left[x] = OglTexture.addressTexel(base, texture.width, texture.wrapS);
                scratch.right[x] = OglTexture.addressTexel(base + 1, texture.width, texture.wrapS);
                scratch.weight[x] = (int) ((position - base) * 256 + 0.5f);
            } else {
                scratch.left[x] = Math.min((int) (coordinate * texture.width), texture.width - 1);
            }
        }
    }
    double stepV = ((double) b.v - a.v) * 256 / (by - ay);
    double v = a.v + ((long) top * 256 + 128 - ay) * ((double) b.v - a.v) / (by - ay);
    boolean blendEnabled = ogl.blendCapEnabled, depthWrite = ogl.depthEnabled() && ogl.depthMask;
    int primary = a.color;
    if (texture == null) {
        if (!softwareAlphaPass[primary >>> 24]) return true;
        boolean sourceAlpha = ogl.blendSrcFactor == GraphicsOGL.GL_SRC_ALPHA
                && ogl.blendDstFactor == GraphicsOGL.GL_ONE_MINUS_SRC_ALPHA;
        boolean replace = !blendEnabled || (sourceAlpha && (primary >>> 24) == 255)
                || (ogl.blendSrcFactor == GraphicsOGL.GL_ONE && ogl.blendDstFactor == GraphicsOGL.GL_ZERO);
        boolean preserve = blendEnabled && sourceAlpha && (primary >>> 24) == 0;
        if (replace || preserve) {
            for (int y = top; y <= bottom; y++) {
                int start = y * width + left;
                if (replace) Arrays.fill(pixels, start, start + columns, primary);
                if (depthWrite) Arrays.fill(depth, start, start + columns, a.depth);
            }
            return true;
        }
    }
    long firstRow = (Math.min(ay, by) + 127) >> 8;
    long rowCount = ((Math.max(ay, by) - 129) >> 8) - firstRow + 1;
    int textureFunction = unit.packedModulate ? (unit.rgbScale << 8) | unit.alphaScale : 0;
    boolean cache = rowCount <= Integer.MAX_VALUE && scratch.cacheRows(texture, primary, textureFunction, columns, (int) rowCount,
            (long) left * 256 + 128 - ax, firstRow * 256 + 128 - ay, cx - ax, by - ay, a.u, a.v, c.u, b.v);
    for (int y = top; y <= bottom; y++, v += stepV) {
        int cacheRow = cache ? (int) (y - firstRow) : 0;
        boolean cached = cache && scratch.rowGeneration[cacheRow] == scratch.generation;
        int cacheOffset = cacheRow * columns;
        int row0 = 0, row1 = 0, weightY = 0;
        if (texture != null && !cached) {
            float coordinate = OglTexture.wrapCoordinate((float) v, texture.wrapT);
            if (linear) {
                float position = coordinate * texture.height - 0.5f;
                int base = position < 0 ? -1 : (int) position;
                row0 = OglTexture.addressTexel(base, texture.height, texture.wrapT) * texture.width;
                row1 = OglTexture.addressTexel(base + 1, texture.height, texture.wrapT) * texture.width;
                weightY = (int) ((position - base) * 256 + 0.5f);
            } else {
                row0 = Math.min((int) (coordinate * texture.height), texture.height - 1) * texture.width;
            }
        }
        int offset = y * width + left;
        for (int x = 0; x < columns; x++, offset++) {
            int color = cached ? scratch.colors[cacheOffset + x] : primary;
            if (texture != null && !cached) {
                int l = scratch.left[x];
                if (linear) {
                    int r = scratch.right[x];
                    color = OglTexture.bilinearColor(texture.pixels[row0 + l], texture.pixels[row0 + r],
                            texture.pixels[row1 + l], texture.pixels[row1 + r], scratch.weight[x], weightY);
                } else color = texture.pixels[row0 + l];
                if (unit.packedModulate) color = applyScaledModulateTextureFunction(primary, color, texture.baseFormat, unit.rgbScale, unit.alphaScale);
                else if (primary != 0xFFFFFFFF) color = applyModulateTextureFunction(primary, color, texture.baseFormat);
            }
            if (cache && !cached) scratch.colors[cacheOffset + x] = color;
            if (!softwareAlphaPass[color >>> 24]) continue;
            pixels[offset] = blendEnabled ? blend(color, pixels[offset], ogl.blendSrcFactor, ogl.blendDstFactor) : color;
            if (depthWrite) depth[offset] = a.depth;
        }
        if (cache && !cached) scratch.rowGeneration[cacheRow] = scratch.generation;
    }
    return true;
}

void drawRasterTriangle(RasterVertex v0, RasterVertex v1, RasterVertex v2, int[] pixels, float[] depthBuffer,
                        Rectangle clip, int width, int height, RasterVertex[] clipInput, RasterVertex[] clipScratch,
                        RasterVertex project0, RasterVertex project1, RasterVertex project2) {
    processRasterTriangle(v0, v1, v2, null, pixels, depthBuffer, clip, width, height,
            clipInput, clipScratch, project0, project1, project2);
}

void prepareRasterTriangle(RasterVertex v0, RasterVertex v1, RasterVertex v2, TriangleBatch batch,
                           Rectangle clip, int width, int height, RasterVertex[] clipInput, RasterVertex[] clipScratch,
                           RasterVertex project0, RasterVertex project1, RasterVertex project2) {
    processRasterTriangle(v0, v1, v2, batch, null, null, clip, width, height,
            clipInput, clipScratch, project0, project1, project2);
}

private void submitProjectedTriangle(TriangleBatch batch, RasterVertex v0, RasterVertex v1, RasterVertex v2,
                                     int[] pixels, float[] depths, Rectangle clip, int width, int height) {
    if (batch != null) batch.add(v0, v1, v2, clip, width, height);
    else rasterizeProjectedTriangle(v0, v1, v2, pixels, depths, clip, width, height);
}

private void processRasterTriangle(RasterVertex v0, RasterVertex v1, RasterVertex v2, TriangleBatch batch, int[] pixels, float[] depthBuffer,
                                Rectangle clip, int width, int height, RasterVertex[] clipInput,
                                RasterVertex[] clipScratch, RasterVertex project0, RasterVertex project1,
                                RasterVertex project2) {
    int code0 = clipCode(v0), code1 = clipCode(v1), code2 = clipCode(v2);
    if ((code0 & code1 & code2) != 0) return;
    if ((code0 | code1 | code2) == 0) {
        submitProjectedTriangle(batch, v0, v1, v2, pixels, depthBuffer, clip, width, height);
        return;
    }
    RasterVertex[] input = clipInput;
    RasterVertex[] scratch = clipScratch;
    input[0].copyFrom(v0);
    input[1].copyFrom(v1);
    input[2].copyFrom(v2);
    int count = 3;
    for (int plane = 0; plane < 6 && count > 0; plane++) {
        count = clipPolygonAgainstPlane(input, count, scratch, plane);
        RasterVertex[] swap = input;
        input = scratch;
        scratch = swap;
    }
    if (count < 3) {
        return;
    }
    RasterVertex first = input[0];
    for (int i = 1; i + 1 < count; i++) {
        submitProjectedTriangle(batch, projectClipVertex(project0, first),
                projectClipVertex(project1, input[i]),
                projectClipVertex(project2, input[i + 1]),
                pixels,
                depthBuffer,
                clip,
                width,
                height);
    }
}

private static int clipCode(RasterVertex vertex) {
    int code = 0;
    if (vertex.clipX < -vertex.clipW) code |= 1;
    if (vertex.clipX > vertex.clipW) code |= 2;
    if (vertex.clipY < -vertex.clipW) code |= 4;
    if (vertex.clipY > vertex.clipW) code |= 8;
    if (vertex.clipZ < -vertex.clipW) code |= 16;
    if (vertex.clipZ > vertex.clipW) code |= 32;
    return code;
}

private int clipPolygonAgainstPlane(RasterVertex[] input, int inputCount, RasterVertex[] output, int plane) {
    int outputCount = 0;
    RasterVertex previous = input[inputCount - 1];
    float previousDistance = clipDistance(previous, plane);
    boolean previousInside = previousDistance >= 0f;
    for (int i = 0; i < inputCount; i++) {
        RasterVertex current = input[i];
        float currentDistance = clipDistance(current, plane);
        boolean currentInside = currentDistance >= 0f;
        if (currentInside != previousInside) {
            float t = previousDistance / (previousDistance - currentDistance);
            output[outputCount++].interpolateFrom(previous, current, t);
        }
        if (currentInside) {
            output[outputCount++].copyFrom(current);
        }
        previous = current;
        previousDistance = currentDistance;
        previousInside = currentInside;
    }
    return outputCount;
}

private float clipDistance(RasterVertex vertex, int plane) {
    return switch (plane) {
        case 0 -> vertex.clipX + vertex.clipW;
        case 1 -> vertex.clipW - vertex.clipX;
        case 2 -> vertex.clipY + vertex.clipW;
        case 3 -> vertex.clipW - vertex.clipY;
        case 4 -> vertex.clipZ + vertex.clipW;
        case 5 -> vertex.clipW - vertex.clipZ;
        default -> 0f;
    };
}

private RasterVertex projectClipVertex(RasterVertex projected, RasterVertex clipVertex) {
    float w = Math.abs(clipVertex.clipW) < 0.000001f
            ? (clipVertex.clipW < 0f ? -0.000001f : 0.000001f)
            : clipVertex.clipW;
    float ndcX = clipVertex.clipX / w;
    float ndcY = clipVertex.clipY / w;
    float ndcZ = clipVertex.clipZ / w;
    float windowDepth = ogl.depthRangeNear + (((ndcZ + 1f) * 0.5f) * (ogl.depthRangeFar - ogl.depthRangeNear));
    float depth = 1f - windowDepth;
    float reciprocalW = 1f / Math.max(0.000001f, Math.abs(w));
    projected.set(
            clipVertex.clipX,
            clipVertex.clipY,
            clipVertex.clipZ,
            clipVertex.clipW,
            viewportX(ndcX),
            viewportY(ndcY),
            depth,
            reciprocalW,
            clipVertex.u,
            clipVertex.v,
            clipVertex.color,
            clipVertex.backColor
    );
    projected.u1 = clipVertex.u1; projected.v1 = clipVertex.v1;
    return projected;
}

static RasterVertex[] createRasterVertexArray(int length) {
    RasterVertex[] vertices = new RasterVertex[length];
    for (int i = 0; i < vertices.length; i++) {
        vertices[i] = new RasterVertex();
    }
    return vertices;
}

float viewportX(float ndcX) {
    return ogl.viewportX + (((ndcX + 1f) * 0.5f) * ogl.viewportWidth);
}

float viewportY(float ndcY) {
    float bottomLeftY = ogl.viewportY + (((ndcY + 1f) * 0.5f) * ogl.viewportHeight);
    return host.surface().height() - bottomLeftY;
}

private PreparedTriangle immediateTriangle;

private void rasterizeProjectedTriangle(RasterVertex v0, RasterVertex v1, RasterVertex v2, int[] pixels, float[] depthBuffer,
                                        Rectangle clip, int width, int height) {
    if (immediateTriangle == null) immediateTriangle = new PreparedTriangle();
    immediateTriangle.prepare(v0, v1, v2, clip, width, height);
    rasterizePreparedTriangle(immediateTriangle, pixels, depthBuffer, clip, width);
}

final class PreparedTriangle {
    boolean valid, texturedSpan;
    int spanBlend;
    float depth0, depth1, depth2;
    long e0Row, e1Row, e2Row, step0X, step0Y, step1X, step1Y, step2X, step2Y, bias0, bias1, bias2;
    boolean sample0, sample1, depthEnabled, depthWrite, blendEnabled, affine, constantColor;
    int minX, maxX, minY, maxY, c2;
    double inverseArea, q0, q1, q2, dq, dz;
    double u0, u1, u2, du, uvV0, uvV1, uvV2, dv;
    double s0, s1, s2, ds, t0, t1, t2, dt;
    double r0, r1, r2, dr, g0, g1, g2, dg;
    double blue0, blue1, blue2, db, a0, a1, a2, da;
    void prepare(RasterVertex v0, RasterVertex v1, RasterVertex v2, Rectangle clip, int width, int height) {
        depth0 = v0.depth; depth1 = v1.depth; depth2 = v2.depth;
        valid = false;
        if (isCulled(v0, v1, v2)) return;
        long x0 = Math.round((double) v0.x * 256); long y0 = Math.round((double) v0.y * 256);
        long x1 = Math.round((double) v1.x * 256); long y1 = Math.round((double) v1.y * 256);
        long x2 = Math.round((double) v2.x * 256); long y2 = Math.round((double) v2.y * 256);
        long area = fixedEdge(x0, y0, x1, y1, x2, y2);
        if (area == 0) return;
        long sign = area > 0 ? 1 : -1;
        boolean useBackColor = ogl.lightModelTwoSide && !isFrontFacing(v0, v1, v2);
        minX = (int) Math.max(0, (Math.min(x0, Math.min(x1, x2)) + 127) >> 8);
        maxX = (int) Math.min(width - 1, (Math.max(x0, Math.max(x1, x2)) - 128) >> 8);
        minY = (int) Math.max(0, (Math.min(y0, Math.min(y1, y2)) + 127) >> 8);
        maxY = (int) Math.min(height - 1, (Math.max(y0, Math.max(y1, y2)) - 128) >> 8);
        if (clip != null) {
            minX = Math.max(minX, clip.x); minY = Math.max(minY, clip.y);
            maxX = Math.min(maxX, clip.x + clip.width - 1); maxY = Math.min(maxY, clip.y + clip.height - 1);
        }
        if (minX > maxX || minY > maxY) return;
        inverseArea = 1.0 / (area * sign);
        long sampleX = ((long) minX << 8) + 128; long sampleY = ((long) minY << 8) + 128;
        e0Row = sign * fixedEdge(x1, y1, x2, y2, sampleX, sampleY);
        e1Row = sign * fixedEdge(x2, y2, x0, y0, sampleX, sampleY);
        e2Row = sign * fixedEdge(x0, y0, x1, y1, sampleX, sampleY);
        step0X = sign * (y2 - y1) * 256; step0Y = sign * (x1 - x2) * 256;
        step1X = sign * (y0 - y2) * 256; step1Y = sign * (x2 - x0) * 256;
        step2X = sign * (y1 - y0) * 256; step2Y = sign * (x0 - x1) * 256;
        bias0 = topLeftEdge(sign * (x2 - x1), sign * (y2 - y1)) ? 0 : -1;
        bias1 = topLeftEdge(sign * (x0 - x2), sign * (y0 - y2)) ? 0 : -1;
        bias2 = topLeftEdge(sign * (x1 - x0), sign * (y1 - y0)) ? 0 : -1;
        OglTextureUnit unit0 = ogl.textureUnits[0];
        OglTexture texture0 = softwareTexture0, texture1 = softwareTexture1;
        sample0 = softwareSample0; sample1 = softwareSample1;
        depthEnabled = ogl.depthEnabled(); depthWrite = depthEnabled && ogl.depthMask;
        blendEnabled = ogl.blendCapEnabled;
        affine = v0.reciprocalW == v1.reciprocalW && v1.reciprocalW == v2.reciprocalW;
        int c0 = useBackColor ? v0.backColor : v0.color;
        int c1 = useBackColor ? v1.backColor : v1.color;
        c2 = useBackColor ? v2.backColor : v2.color;
        constantColor = ogl.shadeModel == GraphicsOGL.GL_FLAT || (c0 == c1 && c1 == c2);
        spanBlend = !blendEnabled ? 0
                : ogl.blendSrcFactor == GraphicsOGL.GL_SRC_ALPHA && ogl.blendDstFactor == GraphicsOGL.GL_ONE_MINUS_SRC_ALPHA ? 1
                : ogl.blendSrcFactor == GraphicsOGL.GL_ONE && ogl.blendDstFactor == GraphicsOGL.GL_ONE ? 2 : -1;
        texturedSpan = spanBlend >= 0 && sample0 && texture1 == null && (texture0.baseFormat == GraphicsOGL.GL_RGBA || texture0.baseFormat == GraphicsOGL.GL_RGB)
                && unit0.textureEnvMode == GraphicsOGL.GL_MODULATE && depthEnabled && ogl.depthFunc == GraphicsOGL.GL_LESS;
        double dw0 = step0X * inverseArea; double dw1 = step1X * inverseArea; double dw2 = step2X * inverseArea;
        q0 = affine ? 1 : v0.reciprocalW; q1 = affine ? 1 : v1.reciprocalW; q2 = affine ? 1 : v2.reciprocalW;
        dq = affine ? 0 : dw0 * q0 + dw1 * q1 + dw2 * q2;
        dz = dw0 * v0.depth + dw1 * v1.depth + dw2 * v2.depth;
        u0 = v0.u * q0; u1 = v1.u * q1; u2 = v2.u * q2;
        du = dw0 * u0 + dw1 * u1 + dw2 * u2;
        uvV0 = v0.v * q0; uvV1 = v1.v * q1; uvV2 = v2.v * q2;
        dv = dw0 * uvV0 + dw1 * uvV1 + dw2 * uvV2;
        s0 = v0.u1 * q0; s1 = v1.u1 * q1; s2 = v2.u1 * q2;
        ds = dw0 * s0 + dw1 * s1 + dw2 * s2;
        t0 = v0.v1 * q0; t1 = v1.v1 * q1; t2 = v2.v1 * q2;
        dt = dw0 * t0 + dw1 * t1 + dw2 * t2;
        r0 = constantColor ? 0 : ((c0 >>> 16) & 255) * q0; r1 = constantColor ? 0 : ((c1 >>> 16) & 255) * q1; r2 = constantColor ? 0 : ((c2 >>> 16) & 255) * q2;
        dr = dw0 * r0 + dw1 * r1 + dw2 * r2;
        g0 = constantColor ? 0 : ((c0 >>> 8) & 255) * q0; g1 = constantColor ? 0 : ((c1 >>> 8) & 255) * q1; g2 = constantColor ? 0 : ((c2 >>> 8) & 255) * q2;
        dg = dw0 * g0 + dw1 * g1 + dw2 * g2;
        blue0 = constantColor ? 0 : (c0 & 255) * q0; blue1 = constantColor ? 0 : (c1 & 255) * q1; blue2 = constantColor ? 0 : (c2 & 255) * q2;
        db = dw0 * blue0 + dw1 * blue1 + dw2 * blue2;
        a0 = constantColor ? 0 : ((c0 >>> 24) & 255) * q0; a1 = constantColor ? 0 : ((c1 >>> 24) & 255) * q1; a2 = constantColor ? 0 : ((c2 >>> 24) & 255) * q2;
        da = dw0 * a0 + dw1 * a1 + dw2 * a2;
        valid = true;
    }
}

static final class TriangleBatch {
    private final OglRenderer owner;
    PreparedTriangle[] triangles = new PreparedTriangle[0];
    int count;
    TriangleBatch(OglRenderer owner) { this.owner = owner; }
    void add(RasterVertex a, RasterVertex b, RasterVertex c, Rectangle clip, int width, int height) {
        if (count == triangles.length) triangles = Arrays.copyOf(triangles, Math.max(16, count * 2));
        PreparedTriangle triangle = triangles[count];
        if (triangle == null) triangles[count] = triangle = owner.new PreparedTriangle();
        triangle.prepare(a, b, c, clip, width, height);
        if (triangle.valid) count++;
    }
}

void rasterizePreparedTriangle(PreparedTriangle triangle, int[] pixels, float[] depthBuffer, Rectangle clip, int width) {
    if (!triangle.valid) return;
    boolean texturedSpan = triangle.texturedSpan;
    int minX = triangle.minX;
    int maxX = triangle.maxX;
    int minY = triangle.minY;
    int maxY = triangle.maxY;
    double inverseArea = triangle.inverseArea;
    long e0Row = triangle.e0Row;
    long e1Row = triangle.e1Row;
    long e2Row = triangle.e2Row;
    long step0X = triangle.step0X;
    long step0Y = triangle.step0Y;
    long step1X = triangle.step1X;
    long step1Y = triangle.step1Y;
    long step2X = triangle.step2X;
    long step2Y = triangle.step2Y;
    long bias0 = triangle.bias0;
    long bias1 = triangle.bias1;
    long bias2 = triangle.bias2;
    OglTextureUnit unit0 = ogl.textureUnits[0], unit1 = ogl.textureUnits[1];
    OglTexture texture0 = softwareTexture0, texture1 = softwareTexture1;
    boolean sample0 = triangle.sample0;
    boolean sample1 = triangle.sample1;
    boolean depthEnabled = triangle.depthEnabled;
    boolean depthWrite = triangle.depthWrite;
    boolean blendEnabled = triangle.blendEnabled;
    boolean affine = triangle.affine;
    int c2 = triangle.c2;
    boolean constantColor = triangle.constantColor;
    double q0 = triangle.q0;
    double q1 = triangle.q1;
    double q2 = triangle.q2;
    double dq = triangle.dq;
    double dz = triangle.dz;
    double u0 = triangle.u0;
    double u1 = triangle.u1;
    double u2 = triangle.u2;
    double du = triangle.du;
    double uvV0 = triangle.uvV0;
    double uvV1 = triangle.uvV1;
    double uvV2 = triangle.uvV2;
    double dv = triangle.dv;
    double s0 = triangle.s0;
    double s1 = triangle.s1;
    double s2 = triangle.s2;
    double ds = triangle.ds;
    double t0 = triangle.t0;
    double t1 = triangle.t1;
    double t2 = triangle.t2;
    double dt = triangle.dt;
    double r0 = triangle.r0;
    double r1 = triangle.r1;
    double r2 = triangle.r2;
    double dr = triangle.dr;
    double g0 = triangle.g0;
    double g1 = triangle.g1;
    double g2 = triangle.g2;
    double dg = triangle.dg;
    double blue0 = triangle.blue0;
    double blue1 = triangle.blue1;
    double blue2 = triangle.blue2;
    double db = triangle.db;
    double a0 = triangle.a0;
    double a1 = triangle.a1;
    double a2 = triangle.a2;
    double da = triangle.da;
    if (clip != null) {
        minX = Math.max(minX, clip.x); maxX = Math.min(maxX, clip.x + clip.width - 1);
        minY = Math.max(minY, clip.y); maxY = Math.min(maxY, clip.y + clip.height - 1);
    }
    if (minX > maxX || minY > maxY) return;
    e0Row += (long) (minY - triangle.minY) * step0Y + (long) (minX - triangle.minX) * step0X;
    e1Row += (long) (minY - triangle.minY) * step1Y + (long) (minX - triangle.minX) * step1X;
    e2Row += (long) (minY - triangle.minY) * step2Y + (long) (minX - triangle.minX) * step2X;
    float depth0 = triangle.depth0, depth1 = triangle.depth1, depth2 = triangle.depth2;
    for (int y = minY; y <= maxY; y++, e0Row += step0Y, e1Row += step1Y, e2Row += step2Y) {
        int from = 0, to = maxX - minX;
        long b0 = e0Row + bias0;
        if (step0X > 0) {
            if (b0 < 0) from = Math.max(from, (int) Math.min(Integer.MAX_VALUE, (-b0 + step0X - 1) / step0X));
        } else if (b0 < 0) {
            continue;
        } else if (step0X < 0) {
            to = (int) Math.min(to, b0 / -step0X);
        }
        long b1 = e1Row + bias1;
        if (step1X > 0) {
            if (b1 < 0) from = Math.max(from, (int) Math.min(Integer.MAX_VALUE, (-b1 + step1X - 1) / step1X));
        } else if (b1 < 0) {
            continue;
        } else if (step1X < 0) {
            to = (int) Math.min(to, b1 / -step1X);
        }
        long b2 = e2Row + bias2;
        if (step2X > 0) {
            if (b2 < 0) from = Math.max(from, (int) Math.min(Integer.MAX_VALUE, (-b2 + step2X - 1) / step2X));
        } else if (b2 < 0) {
            continue;
        } else if (step2X < 0) {
            to = (int) Math.min(to, b2 / -step2X);
        }
        if (from > to) continue;
        double w0 = (e0Row + from * step0X) * inverseArea;
        double w1 = (e1Row + from * step1X) * inverseArea;
        double w2 = (e2Row + from * step2X) * inverseArea;
        double q = affine ? 1 : w0 * q0 + w1 * q1 + w2 * q2;
        double z = w0 * depth0 + w1 * depth1 + w2 * depth2;
        double u = w0 * u0 + w1 * u1 + w2 * u2;
        double v = w0 * uvV0 + w1 * uvV1 + w2 * uvV2;
        double s = w0 * s0 + w1 * s1 + w2 * s2;
        double t = w0 * t0 + w1 * t1 + w2 * t2;
        double r = w0 * r0 + w1 * r1 + w2 * r2;
        double g = w0 * g0 + w1 * g1 + w2 * g2;
        double b = w0 * blue0 + w1 * blue1 + w2 * blue2;
        double a = w0 * a0 + w1 * a1 + w2 * a2;
        int offset = y * width + minX + from;
        if (texturedSpan) {
            drawModulatedSpan(pixels, depthBuffer, offset, to - from + 1, texture0, triangle.spanBlend, depthWrite, constantColor, c2,
                    affine, q, z, u, v, r, g, b, a, dq, dz, du, dv, dr, dg, db, da);
            continue;
        }
        for (int x = from; x <= to; x++, offset++, q += dq, z += dz,
                u += du, v += dv, s += ds, t += dt, r += dr, g += dg, b += db, a += da) {
            float depth = (float) z;
            if (depthEnabled && !passesDepth(depth, depthBuffer[offset])) continue;
            double reciprocal = affine ? 1 : 1 / q;
            int primaryColor = constantColor ? c2 : packInterpolatedColor(r * reciprocal, g * reciprocal, b * reciprocal, a * reciprocal);
            int sampled = sample0 ? texture0.sample((float) (u * reciprocal), (float) (v * reciprocal)) : 0xFFFFFFFF;
            int color = applyTextureEnvironment(unit0, primaryColor, primaryColor, sampled, texture0);
            if (texture1 != null) {
                sampled = sample1 ? texture1.sample((float) (s * reciprocal), (float) (t * reciprocal)) : 0xFFFFFFFF;
                color = applyTextureEnvironment(unit1, primaryColor, color, sampled, texture1);
            }
            if (!softwareAlphaPass[color >>> 24]) continue;
            pixels[offset] = blendEnabled ? blend(color, pixels[offset], ogl.blendSrcFactor, ogl.blendDstFactor) : color;
            if (depthWrite) depthBuffer[offset] = depth;
        }
    }
}

private void drawModulatedSpan(int[] pixels, float[] depths, int offset, int length, OglTexture texture, int blendMode,
                               boolean depthWrite, boolean constantColor, int color, boolean affine,
                               double q, double z, double u, double v, double r, double g, double b, double a,
                               double dq, double dz, double du, double dv, double dr, double dg, double db, double da) {
    int end = offset + length;
    for (; offset < end; offset++, q += dq, z += dz, u += du, v += dv,
            r += dr, g += dg, b += db, a += da) {
        float depth = (float) z;
        if (!(depth > depths[offset])) continue;
        double reciprocal = affine ? 1 : 1 / q;
        int primary = constantColor ? color : packInterpolatedColor(r * reciprocal, g * reciprocal, b * reciprocal, a * reciprocal);
        int sampled = texture.sample((float) (u * reciprocal), (float) (v * reciprocal));
        if (texture.baseFormat == GraphicsOGL.GL_RGB) sampled |= 0xFF000000;
        int fragment = primary == 0xFFFFFFFF ? sampled : modulateRgba(primary, sampled);
        if (!softwareAlphaPass[fragment >>> 24]) continue;
        pixels[offset] = blendMode == 1 ? blendSourceAlpha(fragment, pixels[offset])
                : blendMode == 2 ? addPackedColors(fragment, pixels[offset]) : fragment;
        if (depthWrite) depths[offset] = depth;
    }
}

private static int modulateRgba(int color, int texel) {
    return (modulateColorChannel(color >>> 24, texel >>> 24) << 24)
            | (modulateColorChannel((color >>> 16) & 255, (texel >>> 16) & 255) << 16)
            | (modulateColorChannel((color >>> 8) & 255, (texel >>> 8) & 255) << 8)
            | modulateColorChannel(color & 255, texel & 255);
}

private static long fixedEdge(long ax, long ay, long bx, long by, long px, long py) {
    return (px - ax) * (by - ay) - (py - ay) * (bx - ax);
}

private static boolean topLeftEdge(long dx, long dy) {
    return dy > 0 || (dy == 0 && dx < 0);
}

private static int packInterpolatedColor(double red, double green, double blue, double alpha) {
    return ((int) (alpha + 0.5) << 24) | ((int) (red + 0.5) << 16)
            | ((int) (green + 0.5) << 8) | (int) (blue + 0.5);
}

void drawLineLoop(int first, int primitiveCount, OglIndexSource elementIndices, Rectangle clip, int width, int height,
                          RasterVertex firstVertex, RasterVertex previousVertex, RasterVertex currentVertex,
                          ClipVector clip0, ClipVector clip1) {
    if (primitiveCount < 2) {
        return;
    }
    if (!software.populateRasterVertex(firstVertex, clip0, software.resolveVertexIndex(first, elementIndices, 0))) {
        return;
    }
    previousVertex.copyFrom(firstVertex);
    Color old = host.delegate().getColor();
    Shape oldClip = host.delegate().getClip();
    host.delegate().setColor(new Color(firstVertex.color, true));
    if (clip != null) {
        host.delegate().setClip(clip);
    }
    try {
        for (int i = 1; i < primitiveCount; i++) {
            if (!software.populateRasterVertex(currentVertex, clip1, software.resolveVertexIndex(first, elementIndices, i))) {
                continue;
            }
            host.delegate().drawLine(clamp(Math.round(previousVertex.x), 0, width - 1),
                    clamp(Math.round(previousVertex.y), 0, height - 1),
                    clamp(Math.round(currentVertex.x), 0, width - 1),
                    clamp(Math.round(currentVertex.y), 0, height - 1));
            RasterVertex swap = previousVertex;
            previousVertex = currentVertex;
            currentVertex = swap;
        }
        host.delegate().drawLine(clamp(Math.round(previousVertex.x), 0, width - 1),
                clamp(Math.round(previousVertex.y), 0, height - 1),
                clamp(Math.round(firstVertex.x), 0, width - 1),
                clamp(Math.round(firstVertex.y), 0, height - 1));
    } finally {
        host.delegate().setColor(old);
        host.delegate().setClip(oldClip);
    }
}

private boolean isCulled(RasterVertex v0, RasterVertex v1, RasterVertex v2) {
    if (!ogl.cullFaceEnabled) {
        return false;
    }
    boolean frontFacing = isFrontFacing(v0, v1, v2);
    return switch (ogl.cullFace) {
        case GraphicsOGL.GL_FRONT -> frontFacing;
        case GraphicsOGL.GL_FRONT_AND_BACK -> true;
        default -> !frontFacing;
    };
}

private boolean isFrontFacing(RasterVertex v0, RasterVertex v1, RasterVertex v2) {
    float area = edge(v0.x, v0.y, v1.x, v1.y, v2.x, v2.y);
    boolean ccw = area > 0f;
    return ogl.frontFace == GraphicsOGL.GL_CCW ? ccw : !ccw;
}

private boolean passesDepth(float incoming, float existing) {
    if (!ogl.depthEnabled()) {
        return true;
    }
    return switch (ogl.depthFunc) {
        case GraphicsOGL.GL_LESS -> incoming > existing;
        case GraphicsOGL.GL_LEQUAL -> incoming >= existing;
        case GraphicsOGL.GL_EQUAL -> incoming == existing;
        case GraphicsOGL.GL_NOTEQUAL -> incoming != existing;
        case GraphicsOGL.GL_GREATER -> incoming < existing;
        case GraphicsOGL.GL_GEQUAL -> incoming <= existing;
        case GraphicsOGL.GL_ALWAYS -> true;
        case GraphicsOGL.GL_NEVER -> false;
        default -> incoming > existing;
    };
}

private boolean passesAlphaTestAlpha(int alphaByte) {
    if (!ogl.alphaTestEnabled) {
        return true;
    }
    float alpha = alphaByte / 255f;
    return switch (ogl.alphaFunc) {
        case GraphicsOGL.GL_NOTEQUAL -> Math.abs(alpha - ogl.alphaRef) > 0.0001f;
        case GraphicsOGL.GL_GREATER -> alpha > ogl.alphaRef;
        case GraphicsOGL.GL_GEQUAL -> alpha >= ogl.alphaRef;
        case GraphicsOGL.GL_EQUAL -> Math.abs(alpha - ogl.alphaRef) <= 0.0001f;
        case GraphicsOGL.GL_LESS -> alpha < ogl.alphaRef;
        case GraphicsOGL.GL_LEQUAL -> alpha <= ogl.alphaRef;
        case GraphicsOGL.GL_ALWAYS -> true;
        default -> true;
    };
}

private static void multiply(ClipVector out, float[] matrix, float x, float y, float z, float w) {
    if (matrix == null) {
        out.set(x, y, z, w);
        return;
    }
    out.set(
            matrix[0] * x + matrix[4] * y + matrix[8] * z + matrix[12] * w,
            matrix[1] * x + matrix[5] * y + matrix[9] * z + matrix[13] * w,
            matrix[2] * x + matrix[6] * y + matrix[10] * z + matrix[14] * w,
            matrix[3] * x + matrix[7] * y + matrix[11] * z + matrix[15] * w
    );
}

private int applyTextureEnvironment(OglTextureUnit unit, int primaryColor, int previousColor, int sampledColor, OglTexture texture) {
    if (texture == null) {
        return previousColor;
    }
    int baseFormat = texture.baseFormat();
    if (unit.textureEnvMode == GraphicsOGL.GL_MODULATE) {
        if (previousColor == 0xFFFFFFFF && baseFormat == GraphicsOGL.GL_RGBA) return sampledColor;
        return applyModulateTextureFunction(previousColor, sampledColor, baseFormat);
    }
    if (unit.packedModulate) {
        return applyScaledModulateTextureFunction(previousColor, sampledColor, baseFormat, unit.rgbScale, unit.alphaScale);
    }
    if (unit.textureEnvMode == GraphicsOGL.GL_COMBINE && unit.rgbScale == 1 && unit.alphaScale == 1
            && addsConstantRgb(unit) && addsConstantAlpha(unit)) {
        return addPackedColors(previousColor, unit.textureEnvColor);
    }
    float pr = packedComponent(previousColor, 0);
    float pg = packedComponent(previousColor, 1);
    float pb = packedComponent(previousColor, 2);
    float pa = packedComponent(previousColor, 3);
    float tr = textureComponent(sampledColor, 0, baseFormat);
    float tg = textureComponent(sampledColor, 1, baseFormat);
    float tb = textureComponent(sampledColor, 2, baseFormat);
    float ta = textureComponent(sampledColor, 3, baseFormat);
    float er = packedComponent(unit.textureEnvColor, 0);
    float eg = packedComponent(unit.textureEnvColor, 1);
    float eb = packedComponent(unit.textureEnvColor, 2);
    return switch (unit.textureEnvMode) {
        case GraphicsOGL.GL_REPLACE ->
                applyReplaceTextureFunction(pr, pg, pb, pa, tr, tg, tb, ta, baseFormat);
        case GraphicsOGL.GL_MODULATE ->
                applyModulateTextureFunction(previousColor, sampledColor, baseFormat);
        case GraphicsOGL.GL_DECAL ->
                applyDecalTextureFunction(pr, pg, pb, pa, tr, tg, tb, ta, baseFormat);
        case GraphicsOGL.GL_BLEND ->
                applyBlendTextureFunction(pr, pg, pb, pa, tr, tg, tb, ta, er, eg, eb, baseFormat);
        case GraphicsOGL.GL_ADD ->
                applyAddTextureFunction(pr, pg, pb, pa, tr, tg, tb, ta, baseFormat);
        case GraphicsOGL.GL_COMBINE ->
                applyCombineTextureEnvironment(unit, primaryColor, previousColor, sampledColor, baseFormat);
        default -> previousColor;
    };
}

private int applyReplaceTextureFunction(float pr, float pg, float pb, float pa,
                                        float tr, float tg, float tb, float ta, int baseFormat) {
    return switch (baseFormat) {
        case GraphicsOGL.GL_ALPHA -> packColor(pr, pg, pb, ta);
        case GraphicsOGL.GL_LUMINANCE -> packColor(tr, tg, tb, pa);
        case GraphicsOGL.GL_LUMINANCE_ALPHA,
                GraphicsOGL.GL_RGBA -> packColor(tr, tg, tb, ta);
        case GraphicsOGL.GL_RGB -> packColor(tr, tg, tb, pa);
        default -> packColor(tr, tg, tb, ta);
    };
}

private int applyModulateTextureFunction(int primaryColor, int sampledColor, int baseFormat) {
    if ((primaryColor & 0xFFFFFF) == 0xFFFFFF && baseFormat == GraphicsOGL.GL_RGBA) {
        return (modulateColorChannel(primaryColor >>> 24, sampledColor >>> 24) << 24) | (sampledColor & 0xFFFFFF);
    }
    int primaryAlpha = (primaryColor >>> 24) & 0xFF;
    int primaryRed = (primaryColor >>> 16) & 0xFF;
    int primaryGreen = (primaryColor >>> 8) & 0xFF;
    int primaryBlue = primaryColor & 0xFF;
    int sampledAlpha = (sampledColor >>> 24) & 0xFF;
    int sampledRed = (sampledColor >>> 16) & 0xFF;
    int sampledGreen = (sampledColor >>> 8) & 0xFF;
    int sampledBlue = sampledColor & 0xFF;
    return switch (baseFormat) {
        case GraphicsOGL.GL_ALPHA ->
                (modulateColorChannel(primaryAlpha, sampledAlpha) << 24) | (primaryColor & 0x00FFFFFF);
        case GraphicsOGL.GL_LUMINANCE,
                GraphicsOGL.GL_RGB ->
                (primaryAlpha << 24)
                        | (modulateColorChannel(primaryRed, sampledRed) << 16)
                        | (modulateColorChannel(primaryGreen, sampledGreen) << 8)
                        | modulateColorChannel(primaryBlue, sampledBlue);
        case GraphicsOGL.GL_LUMINANCE_ALPHA,
                GraphicsOGL.GL_RGBA ->
                (modulateColorChannel(primaryAlpha, sampledAlpha) << 24)
                        | (modulateColorChannel(primaryRed, sampledRed) << 16)
                        | (modulateColorChannel(primaryGreen, sampledGreen) << 8)
                        | modulateColorChannel(primaryBlue, sampledBlue);
        default ->
                (modulateColorChannel(primaryAlpha, sampledAlpha) << 24)
                        | (modulateColorChannel(primaryRed, sampledRed) << 16)
                        | (modulateColorChannel(primaryGreen, sampledGreen) << 8)
                        | modulateColorChannel(primaryBlue, sampledBlue);
    };
}

/** The common Eruption combine state is texture * previous, with an RGB scale of two. */
private static boolean isTexturePreviousModulate(OglTextureUnit unit) {
    return unit.textureEnvMode == GraphicsOGL.GL_COMBINE
            && unit.combineRgb == GraphicsOGL.GL_MODULATE && unit.combineAlpha == GraphicsOGL.GL_MODULATE
            && unit.operandRgb[0] == GraphicsOGL.GL_SRC_COLOR && unit.operandRgb[1] == GraphicsOGL.GL_SRC_COLOR
            && unit.operandAlpha[0] == GraphicsOGL.GL_SRC_ALPHA && unit.operandAlpha[1] == GraphicsOGL.GL_SRC_ALPHA
            && texturePreviousPair(unit.srcRgb) && texturePreviousPair(unit.srcAlpha);
}

private static boolean texturePreviousPair(int[] sources) {
    return (sources[0] == GraphicsOGL.GL_TEXTURE && sources[1] == GraphicsOGL.GL_PREVIOUS)
            || (sources[1] == GraphicsOGL.GL_TEXTURE && sources[0] == GraphicsOGL.GL_PREVIOUS);
}

private static int applyScaledModulateTextureFunction(int previous, int sampled, int baseFormat, int rgbScale, int alphaScale) {
    // COMBINE expands missing texture components differently from fixed MODULATE.
    int texture = switch (baseFormat) {
        case GraphicsOGL.GL_ALPHA -> sampled & 0xff000000;
        case GraphicsOGL.GL_RGB -> sampled | 0xff000000;
        case GraphicsOGL.GL_LUMINANCE -> 0xff000000 | (((sampled >>> 16) & 255) * 0x010101);
        case GraphicsOGL.GL_LUMINANCE_ALPHA -> (sampled & 0xff000000) | (((sampled >>> 16) & 255) * 0x010101);
        default -> sampled;
    };
    return (scaledModulateChannel(previous >>> 24, texture >>> 24, alphaScale) << 24)
            | (scaledModulateChannel((previous >>> 16) & 255, (texture >>> 16) & 255, rgbScale) << 16)
            | (scaledModulateChannel((previous >>> 8) & 255, (texture >>> 8) & 255, rgbScale) << 8)
            | scaledModulateChannel(previous & 255, texture & 255, rgbScale);
}

private static int scaledModulateChannel(int first, int second, int scale) {
    return Math.min(255, (first * second * scale + 127) / 255);
}

private int applyDecalTextureFunction(float pr, float pg, float pb, float pa,
                                      float tr, float tg, float tb, float ta, int baseFormat) {
    return switch (baseFormat) {
        case GraphicsOGL.GL_RGB -> packColor(tr, tg, tb, pa);
        case GraphicsOGL.GL_RGBA -> packColor(
                (pr * (1f - ta)) + (tr * ta),
                (pg * (1f - ta)) + (tg * ta),
                (pb * (1f - ta)) + (tb * ta),
                pa);
        default -> packColor(pr, pg, pb, pa);
    };
}

private int applyBlendTextureFunction(float pr, float pg, float pb, float pa,
                                      float tr, float tg, float tb, float ta,
                                      float er, float eg, float eb, int baseFormat) {
    return switch (baseFormat) {
        case GraphicsOGL.GL_ALPHA -> packColor(pr, pg, pb, pa * ta);
        case GraphicsOGL.GL_LUMINANCE,
                GraphicsOGL.GL_RGB -> packColor(
                (pr * (1f - tr)) + (er * tr),
                (pg * (1f - tg)) + (eg * tg),
                (pb * (1f - tb)) + (eb * tb),
                pa);
        case GraphicsOGL.GL_LUMINANCE_ALPHA,
                GraphicsOGL.GL_RGBA -> packColor(
                (pr * (1f - tr)) + (er * tr),
                (pg * (1f - tg)) + (eg * tg),
                (pb * (1f - tb)) + (eb * tb),
                pa * ta);
        default -> packColor(
                (pr * (1f - tr)) + (er * tr),
                (pg * (1f - tg)) + (eg * tg),
                (pb * (1f - tb)) + (eb * tb),
                pa * ta);
    };
}

private int applyAddTextureFunction(float pr, float pg, float pb, float pa,
                                    float tr, float tg, float tb, float ta, int baseFormat) {
    return switch (baseFormat) {
        case GraphicsOGL.GL_ALPHA -> packColor(pr, pg, pb, pa * ta);
        case GraphicsOGL.GL_LUMINANCE,
                GraphicsOGL.GL_RGB -> packColor(pr + tr, pg + tg, pb + tb, pa);
        case GraphicsOGL.GL_LUMINANCE_ALPHA,
                GraphicsOGL.GL_RGBA -> packColor(pr + tr, pg + tg, pb + tb, pa * ta);
        default -> packColor(pr + tr, pg + tg, pb + tb, pa * ta);
    };
}

private int applyCombineTextureEnvironment(OglTextureUnit unit, int primaryColor, int previousColor, int sampledColor, int baseFormat) {
    float r = combineRgbComponent(unit, 0, primaryColor, previousColor, sampledColor, baseFormat);
    float g = combineRgbComponent(unit, 1, primaryColor, previousColor, sampledColor, baseFormat);
    float b = combineRgbComponent(unit, 2, primaryColor, previousColor, sampledColor, baseFormat);
    float alpha0 = textureAlphaArgument(unit, 0, primaryColor, previousColor, sampledColor, baseFormat);
    float alpha1 = unit.combineAlpha == GraphicsOGL.GL_REPLACE ? 0f
            : textureAlphaArgument(unit, 1, primaryColor, previousColor, sampledColor, baseFormat);
    float a = switch (unit.combineAlpha) {
        case GraphicsOGL.GL_REPLACE -> alpha0;
        case GraphicsOGL.GL_MODULATE -> alpha0 * alpha1;
        case GraphicsOGL.GL_ADD -> alpha0 + alpha1;
        case GraphicsOGL.GL_ADD_SIGNED -> alpha0 + alpha1 - 0.5f;
        case GraphicsOGL.GL_INTERPOLATE -> {
            float alpha2 = textureAlphaArgument(unit, 2, primaryColor, previousColor, sampledColor, baseFormat);
            yield (alpha0 * alpha2) + (alpha1 * (1f - alpha2));
        }
        case GraphicsOGL.GL_SUBTRACT -> alpha0 - alpha1;
        default -> textureComponent(sampledColor, 3, baseFormat);
    };
    return packColor(clampUnit(r * unit.rgbScale), clampUnit(g * unit.rgbScale),
            clampUnit(b * unit.rgbScale), clampUnit(a * unit.alphaScale));
}

private float combineRgbComponent(OglTextureUnit unit, int channel, int primaryColor, int previousColor, int sampledColor, int baseFormat) {
    float arg0 = textureRgbArgument(unit, 0, channel, primaryColor, previousColor, sampledColor, baseFormat);
    float arg1 = unit.combineRgb == GraphicsOGL.GL_REPLACE ? 0f
            : textureRgbArgument(unit, 1, channel, primaryColor, previousColor, sampledColor, baseFormat);
    return switch (unit.combineRgb) {
        case GraphicsOGL.GL_REPLACE -> arg0;
        case GraphicsOGL.GL_MODULATE -> arg0 * arg1;
        case GraphicsOGL.GL_ADD -> arg0 + arg1;
        case GraphicsOGL.GL_ADD_SIGNED -> arg0 + arg1 - 0.5f;
        case GraphicsOGL.GL_INTERPOLATE -> {
            float arg2 = textureRgbArgument(unit, 2, channel, primaryColor, previousColor, sampledColor, baseFormat);
            yield (arg0 * arg2) + (arg1 * (1f - arg2));
        }
        case GraphicsOGL.GL_SUBTRACT -> arg0 - arg1;
        default -> textureComponent(sampledColor, channel, baseFormat);
    };
}

private float textureRgbArgument(OglTextureUnit unit, int index, int channel, int primaryColor, int previousColor, int sampledColor, int baseFormat) {
    int source = unit.srcRgb[index];
    int operand = unit.operandRgb[index];
    return switch (operand) {
        case GraphicsOGL.GL_SRC_ALPHA -> textureSourceComponent(unit, source, 3, primaryColor, previousColor, sampledColor, baseFormat);
        case GraphicsOGL.GL_ONE_MINUS_SRC_ALPHA -> 1f - textureSourceComponent(unit, source, 3, primaryColor, previousColor, sampledColor, baseFormat);
        case GraphicsOGL.GL_ONE_MINUS_SRC_COLOR -> 1f - textureSourceComponent(unit, source, channel, primaryColor, previousColor, sampledColor, baseFormat);
        default -> textureSourceComponent(unit, source, channel, primaryColor, previousColor, sampledColor, baseFormat);
    };
}

private float textureAlphaArgument(OglTextureUnit unit, int index, int primaryColor, int previousColor, int sampledColor, int baseFormat) {
    float alpha = textureSourceComponent(unit, unit.srcAlpha[index], 3, primaryColor, previousColor, sampledColor, baseFormat);
    return unit.operandAlpha[index] == GraphicsOGL.GL_ONE_MINUS_SRC_ALPHA ? 1f - alpha : alpha;
}

private float textureSourceComponent(OglTextureUnit unit, int source, int channel, int primaryColor, int previousColor, int sampledColor, int baseFormat) {
    return switch (source) {
        case GraphicsOGL.GL_TEXTURE -> textureComponent(sampledColor, channel, baseFormat);
        case GraphicsOGL.GL_CONSTANT -> packedComponent(unit.textureEnvColor, channel);
        case GraphicsOGL.GL_PRIMARY_COLOR -> packedComponent(primaryColor, channel);
        case GraphicsOGL.GL_PREVIOUS -> packedComponent(previousColor, channel);
        default -> packedComponent(primaryColor, channel);
    };
}

private static float textureComponent(int packed, int channel, int baseFormat) {
    return switch (baseFormat) {
        case GraphicsOGL.GL_ALPHA -> channel == 3 ? packedComponent(packed, 3) : 0f;
        case GraphicsOGL.GL_LUMINANCE -> channel == 3 ? 1f : packedComponent(packed, 0);
        case GraphicsOGL.GL_LUMINANCE_ALPHA ->
                channel == 3 ? packedComponent(packed, 3) : packedComponent(packed, 0);
        case GraphicsOGL.GL_RGB -> channel == 3 ? 1f : packedComponent(packed, channel);
        default -> packedComponent(packed, channel);
    };
}

static float packedComponent(int packed, int channel) {
    int shift = switch (channel) {
        case 0 -> 16;
        case 1 -> 8;
        case 2 -> 0;
        default -> 24;
    };
    return ((packed >>> shift) & 0xFF) / 255f;
}

float[] unpackColor(int packed) {
    return new float[]{
            ((packed >>> 16) & 0xFF) / 255f,
            ((packed >>> 8) & 0xFF) / 255f,
            (packed & 0xFF) / 255f,
            ((packed >>> 24) & 0xFF) / 255f
    };
}

private float vectorLength(float x, float y, float z) {
    return (float) Math.sqrt((x * x) + (y * y) + (z * z));
}

private float dot(float ax, float ay, float az, float bx, float by, float bz) {
    return (ax * bx) + (ay * by) + (az * bz);
}

private float clampUnit(float value) {
    return Math.max(0f, Math.min(1f, value));
}

private static int blend(int source, int destination, int srcFactor, int dstFactor) {
    if (srcFactor == GraphicsOGL.GL_ONE && dstFactor == GraphicsOGL.GL_ZERO) {
        return source;
    }
    if (srcFactor == GraphicsOGL.GL_SRC_ALPHA && dstFactor == GraphicsOGL.GL_ONE_MINUS_SRC_ALPHA) {
        return blendSourceAlpha(source, destination);
    }
    if (srcFactor == GraphicsOGL.GL_ONE && dstFactor == GraphicsOGL.GL_ONE_MINUS_SRC_ALPHA) {
        return blendOneOneMinusSourceAlpha(source, destination);
    }
    if (srcFactor == GraphicsOGL.GL_ONE && dstFactor == GraphicsOGL.GL_ONE) {
        return addPackedColors(source, destination);
    }
    if (srcFactor == GraphicsOGL.GL_ZERO
            && (dstFactor == GraphicsOGL.GL_SRC_COLOR || dstFactor == GraphicsOGL.GL_ONE_MINUS_SRC_COLOR)) {
        int multiplier = dstFactor == GraphicsOGL.GL_SRC_COLOR ? source : ~source;
        return (modulateColorChannel(destination >>> 24, multiplier >>> 24) << 24)
                | (modulateColorChannel((destination >>> 16) & 255, (multiplier >>> 16) & 255) << 16)
                | (modulateColorChannel((destination >>> 8) & 255, (multiplier >>> 8) & 255) << 8)
                | modulateColorChannel(destination & 255, multiplier & 255);
    }
    float sourceR = ((source >>> 16) & 0xFF) / 255f;
    float sourceG = ((source >>> 8) & 0xFF) / 255f;
    float sourceB = (source & 0xFF) / 255f;
    float sourceA = ((source >>> 24) & 0xFF) / 255f;
    float destinationR = ((destination >>> 16) & 0xFF) / 255f;
    float destinationG = ((destination >>> 8) & 0xFF) / 255f;
    float destinationB = (destination & 0xFF) / 255f;
    float destinationA = ((destination >>> 24) & 0xFF) / 255f;
    float srcBlendR = blendFactorComponent(srcFactor, 0, sourceR, sourceG, sourceB, sourceA,
            destinationR, destinationG, destinationB, destinationA);
    float srcBlendG = blendFactorComponent(srcFactor, 1, sourceR, sourceG, sourceB, sourceA,
            destinationR, destinationG, destinationB, destinationA);
    float srcBlendB = blendFactorComponent(srcFactor, 2, sourceR, sourceG, sourceB, sourceA,
            destinationR, destinationG, destinationB, destinationA);
    float srcBlendA = blendFactorComponent(srcFactor, 3, sourceR, sourceG, sourceB, sourceA,
            destinationR, destinationG, destinationB, destinationA);
    float dstBlendR = blendFactorComponent(dstFactor, 0, sourceR, sourceG, sourceB, sourceA,
            destinationR, destinationG, destinationB, destinationA);
    float dstBlendG = blendFactorComponent(dstFactor, 1, sourceR, sourceG, sourceB, sourceA,
            destinationR, destinationG, destinationB, destinationA);
    float dstBlendB = blendFactorComponent(dstFactor, 2, sourceR, sourceG, sourceB, sourceA,
            destinationR, destinationG, destinationB, destinationA);
    float dstBlendA = blendFactorComponent(dstFactor, 3, sourceR, sourceG, sourceB, sourceA,
            destinationR, destinationG, destinationB, destinationA);
    return (clamp(Math.round(((sourceA * srcBlendA) + (destinationA * dstBlendA)) * 255f), 0, 255) << 24)
            | (clamp(Math.round(((sourceR * srcBlendR) + (destinationR * dstBlendR)) * 255f), 0, 255) << 16)
            | (clamp(Math.round(((sourceG * srcBlendG) + (destinationG * dstBlendG)) * 255f), 0, 255) << 8)
            | clamp(Math.round(((sourceB * srcBlendB) + (destinationB * dstBlendB)) * 255f), 0, 255);
}

private static int addPackedColors(int first, int second) {
    return (Math.min(255, (first >>> 24) + (second >>> 24)) << 24)
            | (Math.min(255, ((first >>> 16) & 255) + ((second >>> 16) & 255)) << 16)
            | (Math.min(255, ((first >>> 8) & 255) + ((second >>> 8) & 255)) << 8)
            | Math.min(255, (first & 255) + (second & 255));
}

private static float blendFactorComponent(int factor, int channel,
                                          float sourceR, float sourceG, float sourceB, float sourceA,
                                          float destinationR, float destinationG, float destinationB,
                                          float destinationA) {
    return switch (factor) {
        case GraphicsOGL.GL_ZERO -> 0f;
        case GraphicsOGL.GL_ONE -> 1f;
        case GraphicsOGL.GL_SRC_COLOR -> channelComponent(channel, sourceR, sourceG, sourceB, sourceA);
        case GraphicsOGL.GL_ONE_MINUS_SRC_COLOR ->
                1f - channelComponent(channel, sourceR, sourceG, sourceB, sourceA);
        case GraphicsOGL.GL_DST_COLOR ->
                channelComponent(channel, destinationR, destinationG, destinationB, destinationA);
        case GraphicsOGL.GL_ONE_MINUS_DST_COLOR ->
                1f - channelComponent(channel, destinationR, destinationG, destinationB, destinationA);
        case GraphicsOGL.GL_SRC_ALPHA -> sourceA;
        case GraphicsOGL.GL_ONE_MINUS_SRC_ALPHA -> 1f - sourceA;
        case GraphicsOGL.GL_DST_ALPHA -> destinationA;
        case GraphicsOGL.GL_ONE_MINUS_DST_ALPHA -> 1f - destinationA;
        case GraphicsOGL.GL_SRC_ALPHA_SATURATE ->
                channel == 3 ? 1f : Math.min(sourceA, 1f - destinationA);
        default -> 1f;
    };
}

private static float channelComponent(int channel, float red, float green, float blue, float alpha) {
    return switch (channel) {
        case 0 -> red;
        case 1 -> green;
        case 2 -> blue;
        default -> alpha;
    };
}

private static int blendSourceAlpha(int source, int destination) {
    int sourceAlpha = (source >>> 24) & 0xFF;
    if (sourceAlpha <= 0) {
        return destination;
    }
    if (sourceAlpha >= 255) {
        return source;
    }
    int inverseAlpha = 255 - sourceAlpha;
    int rb = blendPackedPair(source, destination, sourceAlpha, inverseAlpha);
    int ag = blendPackedPair(source >>> 8, destination >>> 8, sourceAlpha, inverseAlpha);
    return rb | (ag << 8);
}

private static int blendOneOneMinusSourceAlpha(int source, int destination) {
    int sourceAlpha = (source >>> 24) & 0xFF;
    if (sourceAlpha >= 255) {
        return source;
    }
    int inverseAlpha = 255 - sourceAlpha;
    int destinationAlpha = (destination >>> 24) & 0xFF;
    return (clamp(((sourceAlpha * 255) + (destinationAlpha * inverseAlpha) + 127) / 255, 0, 255) << 24)
            | (clamp(((source >>> 16) & 0xFF) + (((destination >>> 16) & 0xFF) * inverseAlpha + 127) / 255, 0, 255) << 16)
            | (clamp(((source >>> 8) & 0xFF) + (((destination >>> 8) & 0xFF) * inverseAlpha + 127) / 255, 0, 255) << 8)
            | clamp((source & 0xFF) + (((destination & 0xFF) * inverseAlpha) + 127) / 255, 0, 255);
}

private static int blendPackedPair(int source, int destination, int alpha, int inverseAlpha) {
    int value = (source & 0x00FF00FF) * alpha + (destination & 0x00FF00FF) * inverseAlpha + 0x00800080;
    value += (value >>> 8) & 0x00FF00FF;
    return (value >>> 8) & 0x00FF00FF;
}

private static boolean isValidBlendSrcFactor(int factor) {
    return switch (factor) {
        case GraphicsOGL.GL_ZERO,
                GraphicsOGL.GL_ONE,
                GraphicsOGL.GL_SRC_COLOR,
                GraphicsOGL.GL_ONE_MINUS_SRC_COLOR,
                GraphicsOGL.GL_DST_COLOR,
                GraphicsOGL.GL_ONE_MINUS_DST_COLOR,
                GraphicsOGL.GL_SRC_ALPHA,
                GraphicsOGL.GL_ONE_MINUS_SRC_ALPHA,
                GraphicsOGL.GL_DST_ALPHA,
                GraphicsOGL.GL_ONE_MINUS_DST_ALPHA,
                GraphicsOGL.GL_SRC_ALPHA_SATURATE -> true;
        default -> false;
    };
}

private static boolean isValidBlendDstFactor(int factor) {
    return switch (factor) {
        case GraphicsOGL.GL_ZERO,
                GraphicsOGL.GL_ONE,
                GraphicsOGL.GL_SRC_COLOR,
                GraphicsOGL.GL_ONE_MINUS_SRC_COLOR,
                GraphicsOGL.GL_SRC_ALPHA,
                GraphicsOGL.GL_ONE_MINUS_SRC_ALPHA,
                GraphicsOGL.GL_DST_ALPHA,
                GraphicsOGL.GL_ONE_MINUS_DST_ALPHA -> true;
        default -> false;
    };
}

private static float edge(float ax, float ay, float bx, float by, float px, float py) {
    return ((px - ax) * (by - ay)) - ((py - ay) * (bx - ax));
}

private static int modulateColorChannel(int primary, int sampled) {
    return ((primary * sampled) + 127) / 255;
}

private static int clamp(int value, int min, int max) {
    return Math.max(min, Math.min(max, value));
}

private static final class SharedGlObjectStore {
    private final AtomicInteger nextTextureId = new AtomicInteger(1);
    private final AtomicInteger nextBufferId = new AtomicInteger(1);
    private final Map<Integer, OglTexture> textures = new ConcurrentHashMap<>();
    private final Map<Integer, OglBufferObject> buffers = new ConcurrentHashMap<>();

    int createTextureId() {
        while (true) {
            int id = nextTextureId.getAndIncrement();
            if (id != 0 && textures.putIfAbsent(id, new OglTexture()) == null) return id;
        }
    }

    int createBufferId() {
        int id = nextBufferId.getAndIncrement();
        buffers.put(id, new OglBufferObject());
        return id;
    }
}

static final class RasterVertex {
    float clipX;
    float clipY;
    float clipZ;
    float clipW;
    float x;
    float y;
    float depth;
    float reciprocalW;
    float u;
    float v;
    float u1, v1;
    int color;
    int backColor;

    void set(float clipX, float clipY, float clipZ, float clipW,
             float x, float y, float depth, float reciprocalW, float u, float v, int color, int backColor) {
        this.clipX = clipX;
        this.clipY = clipY;
        this.clipZ = clipZ;
        this.clipW = clipW;
        this.x = x;
        this.y = y;
        this.depth = depth;
        this.reciprocalW = reciprocalW;
        this.u = u;
        this.v = v;
        this.color = color;
        this.backColor = backColor;
    }

    void copyFrom(RasterVertex other) {
        set(other.clipX, other.clipY, other.clipZ, other.clipW,
                other.x, other.y, other.depth, other.reciprocalW, other.u, other.v, other.color, other.backColor);
        u1 = other.u1; v1 = other.v1;
    }

    RasterVertex copyOf(RasterVertex other) {
        copyFrom(other);
        return this;
    }

    void interpolateFrom(RasterVertex from, RasterVertex to, float t) {
        set(
                lerp(from.clipX, to.clipX, t),
                lerp(from.clipY, to.clipY, t),
                lerp(from.clipZ, to.clipZ, t),
                lerp(from.clipW, to.clipW, t),
                0f,
                0f,
                0f,
                0f,
                lerp(from.u, to.u, t),
                lerp(from.v, to.v, t),
                lerpColor(from.color, to.color, t),
                lerpColor(from.backColor, to.backColor, t)
        );
        u1 = lerp(from.u1, to.u1, t); v1 = lerp(from.v1, to.v1, t);
    }

    private static float lerp(float from, float to, float t) {
        return from + ((to - from) * t);
    }

    private static int lerpColor(int from, int to, float t) {
        int fromA = (from >>> 24) & 0xFF;
        int fromR = (from >>> 16) & 0xFF;
        int fromG = (from >>> 8) & 0xFF;
        int fromB = from & 0xFF;
        int toA = (to >>> 24) & 0xFF;
        int toR = (to >>> 16) & 0xFF;
        int toG = (to >>> 8) & 0xFF;
        int toB = to & 0xFF;
        int alpha = Math.round(fromA + ((toA - fromA) * t));
        int red = Math.round(fromR + ((toR - fromR) * t));
        int green = Math.round(fromG + ((toG - fromG) * t));
        int blue = Math.round(fromB + ((toB - fromB) * t));
        return (alpha << 24) | (red << 16) | (green << 8) | blue;
    }
}

static final class ClipVector {
    float x;
    float y;
    float z;
    float w;

    void set(float x, float y, float z, float w) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.w = w;
    }
}

record OglPointer(int size, int type, int stride, DirectBuffer pointer,
                          OglBufferObject bufferObject, int byteOffset) {
    static OglPointer direct(int size, int type, int stride, DirectBuffer pointer) {
        return new OglPointer(size, type, stride, pointer, null, 0);
    }

    static OglPointer bufferObject(int size, int type, int stride, OglBufferObject bufferObject, int byteOffset) {
        if (bufferObject == null) {
            return null;
        }
        return new OglPointer(size, type, stride, null, bufferObject, byteOffset);
    }

    int componentByteOffset(int vertexIndex, int componentIndex) {
        int componentSize = bytesPerComponent(type);
        if (componentSize <= 0) {
            return -1;
        }
        int byteStride = stride > 0 ? stride : Math.max(1, size) * componentSize;
        return byteOffset + (vertexIndex * byteStride) + (componentIndex * componentSize);
    }

    private static int bytesPerComponent(int type) {
        return switch (type) {
            case GraphicsOGL.GL_UNSIGNED_BYTE,
                    GraphicsOGL.GL_BYTE -> 1;
            case GraphicsOGL.GL_SHORT,
                    GraphicsOGL.GL_UNSIGNED_SHORT -> 2;
            case GraphicsOGL.GL_FLOAT -> 4;
            default -> -1;
        };
    }
}

static final class OglBufferObject {
    private byte[] data = new byte[0];
    private int usage = GraphicsOGL.GL_STATIC_DRAW;

    byte[] data() {
        return data;
    }

    void replace(byte[] data, int usage) {
        this.data = data == null ? new byte[0] : data.clone();
        this.usage = usage;
    }

    boolean update(int offset, byte[] updateBytes) {
        if (offset < 0 || updateBytes == null) {
            return false;
        }
        int requiredLength = offset + updateBytes.length;
        if (requiredLength > data.length) {
            data = Arrays.copyOf(data, requiredLength);
        }
        System.arraycopy(updateBytes, 0, data, offset, updateBytes.length);
        return true;
    }
}

record OglIndexSource(ShortBuffer pointer, OglBufferObject bufferObject, int byteOffset) {
    static OglIndexSource direct(ShortBuffer pointer) {
        return new OglIndexSource(pointer, null, 0);
    }

    static OglIndexSource bufferObject(OglBufferObject bufferObject, int byteOffset) {
        return new OglIndexSource(null, bufferObject, byteOffset);
    }

    int elementCount() {
        if (pointer != null) {
            return DirectBufferFactory.getSegmentLength(pointer);
        }
        if (bufferObject == null || byteOffset < 0 || byteOffset > bufferObject.data().length) {
            return 0;
        }
        return (bufferObject.data().length - byteOffset) / 2;
    }

    int indexAt(int primitiveIndex) {
        if (pointer != null) {
            int elementIndex = DirectBufferFactory.getSegmentOffset(pointer) + primitiveIndex;
            return DirectBufferFactory.getShort(pointer, elementIndex) & 0xFFFF;
        }
        if (bufferObject == null) {
            return 0;
        }
        return readUnsignedShort(bufferObject.data(), byteOffset + (primitiveIndex * 2));
    }
}

static final class OglTexture {
    int width;
    int height;
    int[] pixels = new int[0];
    int baseFormat = GraphicsOGL.GL_RGBA;
    int compressedInternalFormat;
    int minFilter = GraphicsOGL.GL_NEAREST;
    int magFilter = GraphicsOGL.GL_NEAREST;
    int wrapS = GraphicsOGL.GL_REPEAT;
    int wrapT = GraphicsOGL.GL_REPEAT;
    int uploadRevision;

    void setParameter(int pname, int value) {
        switch (pname) {
            case GraphicsOGL.GL_TEXTURE_MIN_FILTER -> minFilter = value;
            case GraphicsOGL.GL_TEXTURE_MAG_FILTER -> magFilter = value;
            case GraphicsOGL.GL_TEXTURE_WRAP_S -> wrapS = value;
            case GraphicsOGL.GL_TEXTURE_WRAP_T -> wrapT = value;
            default -> {
            }
        }
    }

    static boolean supportsCompressedInternalFormat(int internalFormat) {
        return CompressedPaletteFormatInfo.forInternalFormat(internalFormat) != null;
    }

    boolean loadCompressed(int internalFormat, int width, int height, byte[] raw) {
        CompressedPaletteFormatInfo format = CompressedPaletteFormatInfo.forInternalFormat(internalFormat);
        if (format == null) {
            return false;
        }
        if (width <= 0 || height <= 0 || width > OGL_MAX_TEXTURE_SIZE || height > OGL_MAX_TEXTURE_SIZE) return false;
        int pixelCount = width * height;
        int paletteBytes = format.paletteEntries() * format.paletteEntrySize();
        int indexBytes = format.indexByteCount(pixelCount);
        if (raw.length < paletteBytes + indexBytes) {
            return false;
        }
        this.width = width; this.height = height;
        this.baseFormat = format.baseFormat();
        this.compressedInternalFormat = internalFormat;
        int[] palette = new int[format.paletteEntries()];
        for (int i = 0; i < palette.length; i++) {
            int entryOffset = i * format.paletteEntrySize();
            palette[i] = decodePaletteEntry(format, raw, entryOffset);
        }
        this.pixels = new int[pixelCount];
        if (format.bitsPerIndex() == 8) {
            for (int i = 0; i < this.pixels.length; i++) {
                this.pixels[i] = palette[raw[paletteBytes + i] & 0xFF];
            }
            uploadRevision++;
            return true;
        }
        for (int i = 0; i < this.pixels.length; i += 2) {
            int packed = raw[paletteBytes + (i >> 1)] & 0xFF;
            this.pixels[i] = palette[(packed >>> 4) & 0x0F];
            if (i + 1 < this.pixels.length) {
                this.pixels[i + 1] = palette[packed & 0x0F];
            }
        }
        uploadRevision++;
        return true;
    }

    boolean loadUncompressed(int width, int height, int format, int type, DirectBuffer source) {
        this.compressedInternalFormat = 0;
        this.width = Math.max(1, width);
        this.height = Math.max(1, height);
        this.baseFormat = format;
        int pixelCount = this.width * this.height;
        int[] decoded = new int[pixelCount];
        if (source instanceof ShortBuffer shortBuffer) {
            int offset = DirectBufferFactory.getSegmentOffset(shortBuffer);
            if (offset < 0 || offset + pixelCount > shortBuffer.length()) {
                return false;
            }
            for (int i = 0; i < pixelCount; i++) {
                int value = DirectBufferFactory.getShort(shortBuffer, offset + i) & 0xFFFF;
                decoded[i] = switch (type) {
                    case GraphicsOGL.GL_UNSIGNED_SHORT_4_4_4_4 ->
                            decodeRgba4444(value);
                    case GraphicsOGL.GL_UNSIGNED_SHORT_5_5_5_1 ->
                            decodeRgb5a1(value);
                    case GraphicsOGL.GL_UNSIGNED_SHORT_5_6_5 ->
                            decodeRgb565(value);
                    default -> 0;
                };
                if (decoded[i] == 0 && type != GraphicsOGL.GL_UNSIGNED_SHORT_4_4_4_4
                        && type != GraphicsOGL.GL_UNSIGNED_SHORT_5_5_5_1
                        && type != GraphicsOGL.GL_UNSIGNED_SHORT_5_6_5) {
                    return false;
                }
            }
            this.pixels = decoded;
            uploadRevision++;
            return true;
        }
        if (source instanceof com.nttdocomo.ui.ogl.ByteBuffer byteBuffer) {
            int bytesPerPixel = bytesPerPixel(format, type);
            if (bytesPerPixel <= 0) {
                return false;
            }
            int totalBytes = pixelCount * bytesPerPixel;
            int offset = DirectBufferFactory.getSegmentOffset(byteBuffer);
            if (offset < 0 || offset + totalBytes > byteBuffer.length()) {
                return false;
            }
            byte[] raw = new byte[totalBytes];
            byteBuffer.get(offset, raw, 0, raw.length);
            for (int i = 0; i < pixelCount; i++) {
                decoded[i] = decodeBytePixel(raw, i * bytesPerPixel, format, type);
            }
            this.pixels = decoded;
            uploadRevision++;
            return true;
        }
        return false;
    }

    int uploadRevision() {
        return uploadRevision;
    }

    int sample(float u, float v) {
        if (pixels.length == 0 || width <= 0 || height <= 0) {
            return 0xFFFFFFFF;
        }
        if (wrapS == GraphicsOGL.GL_REPEAT && wrapT == GraphicsOGL.GL_REPEAT
                && (width & (width - 1)) == 0 && (height & (height - 1)) == 0
                && Math.abs(u) < 1024 && Math.abs(v) < 1024) {
            return sampleRepeatPowerOfTwo(u, v);
        }
        float sampledU = wrapCoordinate(u, wrapS);
        float sampledV = wrapCoordinate(v, wrapT);
        if (minFilter == GraphicsOGL.GL_LINEAR || magFilter == GraphicsOGL.GL_LINEAR) {
            return bilinearSample(sampledU, sampledV);
        }
        int x = Math.min((int) (sampledU * width), width - 1);
        int y = Math.min((int) (sampledV * height), height - 1);
        return pixels[(y * width) + x];
    }

    private int sampleRepeatPowerOfTwo(float u, float v) {
        float x = u * width, y = v * height;
        if (minFilter != GraphicsOGL.GL_LINEAR && magFilter != GraphicsOGL.GL_LINEAR) {
            int ix = (int) x, iy = (int) y;
            if (x < ix) ix--; if (y < iy) iy--;
            return pixels[(iy & (height - 1)) * width + (ix & (width - 1))];
        }
        x -= 0.5f; y -= 0.5f;
        int ix = (int) x, iy = (int) y;
        if (x < ix) ix--; if (y < iy) iy--;
        int x0 = ix & (width - 1), x1 = (ix + 1) & (width - 1);
        int row0 = (iy & (height - 1)) * width, row1 = ((iy + 1) & (height - 1)) * width;
        return bilinearColor(pixels[row0 + x0], pixels[row0 + x1], pixels[row1 + x0], pixels[row1 + x1],
                (int) ((x - ix) * 256 + 0.5f), (int) ((y - iy) * 256 + 0.5f));
    }

    int baseFormat() {
        return baseFormat;
    }

    private int bilinearSample(float u, float v) {
        // GLES texel centers are (i + 0.5) / size. Using size - 1 here blends
        // adjacent atlas regions even when the caller supplies a half-texel inset.
        float x = u * width - 0.5f;
        float y = v * height - 0.5f;
        int floorX = x < 0 ? -1 : (int) x;
        int floorY = y < 0 ? -1 : (int) y;
        int x0 = addressTexel(floorX, width, wrapS);
        int y0 = addressTexel(floorY, height, wrapT);
        int x1 = addressTexel(floorX + 1, width, wrapS);
        int y1 = addressTexel(floorY + 1, height, wrapT);
        int tx = (int) ((x - floorX) * 256f + 0.5f);
        int ty = (int) ((y - floorY) * 256f + 0.5f);
        int c00 = pixels[(y0 * width) + x0];
        int c10 = pixels[(y0 * width) + x1];
        int c01 = pixels[(y1 * width) + x0];
        int c11 = pixels[(y1 * width) + x1];
        return bilinearColor(c00, c10, c01, c11, tx, ty);
    }

    private static int bilinearColor(int c00, int c10, int c01, int c11, int tx, int ty) {
        if (c00 == c10 && c00 == c01 && c00 == c11) return c00;
        int w00 = (256 - tx) * (256 - ty), w10 = tx * (256 - ty);
        int w01 = (256 - tx) * ty, w11 = tx * ty;
        long rb = spreadChannels(c00) * w00 + spreadChannels(c10) * w10
                + spreadChannels(c01) * w01 + spreadChannels(c11) * w11 + 0x800000008000L;
        if (((c00 & c10 & c01 & c11) >>> 24) == 255) {
            int green = (((c00 >>> 8) & 255) * w00 + ((c10 >>> 8) & 255) * w10
                    + ((c01 >>> 8) & 255) * w01 + ((c11 >>> 8) & 255) * w11 + 32768) >>> 16;
            return 0xFF000000 | ((int) (rb >>> 16) & 255) | ((int) (rb >>> 32) & 0xFF0000) | (green << 8);
        }
        long ag = spreadChannels(c00 >>> 8) * w00 + spreadChannels(c10 >>> 8) * w10
                + spreadChannels(c01 >>> 8) * w01 + spreadChannels(c11 >>> 8) * w11 + 0x800000008000L;
        return ((int) (rb >>> 16) & 255) | ((int) (rb >>> 32) & 0xFF0000)
                | ((int) (ag >>> 8) & 0xFF00) | ((int) (ag >>> 24) & 0xFF000000);
    }

    private static long spreadChannels(int color) {
        return (color & 255L) | ((color & 0xFF0000L) << 16);
    }

    private static int addressTexel(int index, int size, int wrapMode) {

        if (index < 0) return wrapMode == GraphicsOGL.GL_CLAMP_TO_EDGE ? 0 : size - 1;
        if (index >= size) return wrapMode == GraphicsOGL.GL_CLAMP_TO_EDGE ? size - 1 : 0;
        return index;
    }

    private static float wrapCoordinate(float value, int wrapMode) {
        if (wrapMode == GraphicsOGL.GL_CLAMP_TO_EDGE) {
            return Math.max(0f, Math.min(1f, value));
        }
        if (value >= 0f && value < 1f) return value;
        // Every finite float at this magnitude is already an integer. For the
        // usual repeat range, truncation plus one correction avoids floor().
        if (value >= 0x1.0p23f || value <= -0x1.0p23f) return 0f;
        float wrapped = value - (int) value;
        return wrapped < 0f ? wrapped + 1f : wrapped;
    }

    private static int decodeRgb5a1(int value) {
        int alpha = (value & 0x1) != 0 ? 0xFF : 0x00;
        int red = ((value >>> 11) & 0x1F) * 255 / 31;
        int green = ((value >>> 6) & 0x1F) * 255 / 31;
        int blue = ((value >>> 1) & 0x1F) * 255 / 31;
        return (alpha << 24) | (red << 16) | (green << 8) | blue;
    }

    private static int decodeRgba4444(int value) {
        int red = ((value >>> 12) & 0x0F) * 17;
        int green = ((value >>> 8) & 0x0F) * 17;
        int blue = ((value >>> 4) & 0x0F) * 17;
        int alpha = (value & 0x0F) * 17;
        return (alpha << 24) | (red << 16) | (green << 8) | blue;
    }

    private static int decodeRgb565(int value) {
        int red = ((value >>> 11) & 0x1F) * 255 / 31;
        int green = ((value >>> 5) & 0x3F) * 255 / 63;
        int blue = (value & 0x1F) * 255 / 31;
        return 0xFF000000 | (red << 16) | (green << 8) | blue;
    }

    private static int bytesPerPixel(int format, int type) {
        if (type == GraphicsOGL.GL_UNSIGNED_SHORT_5_6_5) {
            return format == GraphicsOGL.GL_RGB ? 2 : -1;
        }
        if (type == GraphicsOGL.GL_UNSIGNED_SHORT_4_4_4_4 || type == GraphicsOGL.GL_UNSIGNED_SHORT_5_5_5_1) {
            return format == GraphicsOGL.GL_RGBA ? 2 : -1;
        }
        if (type != GraphicsOGL.GL_UNSIGNED_BYTE) {
            return -1;
        }
        return switch (format) {
            case GraphicsOGL.GL_ALPHA,
                    GraphicsOGL.GL_LUMINANCE -> 1;
            case GraphicsOGL.GL_LUMINANCE_ALPHA -> 2;
            case GraphicsOGL.GL_RGB -> 3;
            case GraphicsOGL.GL_RGBA -> 4;
            default -> -1;
        };
    }

    private static int decodeBytePixel(byte[] raw, int offset, int format, int type) {
        switch (type) {
            case GraphicsOGL.GL_UNSIGNED_SHORT_5_6_5: return decodeRgb565(readPackedShort(raw, offset));
            case GraphicsOGL.GL_UNSIGNED_SHORT_4_4_4_4: return decodeRgba4444(readPackedShort(raw, offset));
            case GraphicsOGL.GL_UNSIGNED_SHORT_5_5_5_1: return decodeRgb5a1(readPackedShort(raw, offset));
            default: break;
        }
        if (type != GraphicsOGL.GL_UNSIGNED_BYTE) {
            return 0;
        }
        return switch (format) {
            case GraphicsOGL.GL_ALPHA ->
                    ((raw[offset] & 0xFF) << 24) | 0x00FFFFFF;
            case GraphicsOGL.GL_LUMINANCE -> {
                int l = raw[offset] & 0xFF;
                yield 0xFF000000 | (l << 16) | (l << 8) | l;
            }
            case GraphicsOGL.GL_LUMINANCE_ALPHA -> {
                int l = raw[offset] & 0xFF;
                int a = raw[offset + 1] & 0xFF;
                yield (a << 24) | (l << 16) | (l << 8) | l;
            }
            case GraphicsOGL.GL_RGB -> {
                int r = raw[offset] & 0xFF;
                int g = raw[offset + 1] & 0xFF;
                int b = raw[offset + 2] & 0xFF;
                yield 0xFF000000 | (r << 16) | (g << 8) | b;
            }
            case GraphicsOGL.GL_RGBA -> {
                int r = raw[offset] & 0xFF;
                int g = raw[offset + 1] & 0xFF;
                int b = raw[offset + 2] & 0xFF;
                int a = raw[offset + 3] & 0xFF;
                yield (a << 24) | (r << 16) | (g << 8) | b;
            }
            default -> 0;
        };
    }

    private static int decodePaletteEntry(CompressedPaletteFormatInfo format, byte[] raw, int offset) {
        return switch (format.paletteEntryType()) {
            case GraphicsOGL.GL_UNSIGNED_BYTE ->
                    decodeBytePixel(raw, offset, format.baseFormat(), GraphicsOGL.GL_UNSIGNED_BYTE);
            case GraphicsOGL.GL_UNSIGNED_SHORT_5_6_5 ->
                    decodeRgb565(readPackedShort(raw, offset));
            case GraphicsOGL.GL_UNSIGNED_SHORT_4_4_4_4 ->
                    decodeRgba4444(readPackedShort(raw, offset));
            case GraphicsOGL.GL_UNSIGNED_SHORT_5_5_5_1 ->
                    decodeRgb5a1(readPackedShort(raw, offset));
            default -> 0;
        };
    }

    private static int readPackedShort(byte[] raw, int offset) {
        return (raw[offset] & 0xFF) | ((raw[offset + 1] & 0xFF) << 8);
    }
}

private record CompressedPaletteFormatInfo(int internalFormat, int baseFormat, int paletteEntryType,
                                           int paletteEntries, int paletteEntrySize) {
    private static final CompressedPaletteFormatInfo[] VALUES = {
            new CompressedPaletteFormatInfo(GraphicsOGL.GL_PALETTE4_RGB8_OES,
                    GraphicsOGL.GL_RGB,
                    GraphicsOGL.GL_UNSIGNED_BYTE,
                    16,
                    3),
            new CompressedPaletteFormatInfo(GraphicsOGL.GL_PALETTE4_RGBA8_OES,
                    GraphicsOGL.GL_RGBA,
                    GraphicsOGL.GL_UNSIGNED_BYTE,
                    16,
                    4),
            new CompressedPaletteFormatInfo(GraphicsOGL.GL_PALETTE4_R5_G6_B5_OES,
                    GraphicsOGL.GL_RGB,
                    GraphicsOGL.GL_UNSIGNED_SHORT_5_6_5,
                    16,
                    2),
            new CompressedPaletteFormatInfo(GraphicsOGL.GL_PALETTE4_RGBA4_OES,
                    GraphicsOGL.GL_RGBA,
                    GraphicsOGL.GL_UNSIGNED_SHORT_4_4_4_4,
                    16,
                    2),
            new CompressedPaletteFormatInfo(GraphicsOGL.GL_PALETTE4_RGB5_A1_OES,
                    GraphicsOGL.GL_RGBA,
                    GraphicsOGL.GL_UNSIGNED_SHORT_5_5_5_1,
                    16,
                    2),
            new CompressedPaletteFormatInfo(GraphicsOGL.GL_PALETTE8_RGB8_OES,
                    GraphicsOGL.GL_RGB,
                    GraphicsOGL.GL_UNSIGNED_BYTE,
                    256,
                    3),
            new CompressedPaletteFormatInfo(GraphicsOGL.GL_PALETTE8_RGBA8_OES,
                    GraphicsOGL.GL_RGBA,
                    GraphicsOGL.GL_UNSIGNED_BYTE,
                    256,
                    4),
            new CompressedPaletteFormatInfo(GraphicsOGL.GL_PALETTE8_R5_G6_B5_OES,
                    GraphicsOGL.GL_RGB,
                    GraphicsOGL.GL_UNSIGNED_SHORT_5_6_5,
                    256,
                    2),
            new CompressedPaletteFormatInfo(GraphicsOGL.GL_PALETTE8_RGBA4_OES,
                    GraphicsOGL.GL_RGBA,
                    GraphicsOGL.GL_UNSIGNED_SHORT_4_4_4_4,
                    256,
                    2),
            new CompressedPaletteFormatInfo(GraphicsOGL.GL_PALETTE8_RGB5_A1_OES,
                    GraphicsOGL.GL_RGBA,
                    GraphicsOGL.GL_UNSIGNED_SHORT_5_5_5_1,
                    256,
                    2)
    };

    static CompressedPaletteFormatInfo forInternalFormat(int internalFormat) {
        for (CompressedPaletteFormatInfo value : VALUES) {
            if (value.internalFormat == internalFormat) {
                return value;
            }
        }
        return null;
    }

    int bitsPerIndex() {
        return paletteEntries == 16 ? 4 : 8;
    }

    int indexByteCount(int pixelCount) {
        return (pixelCount * bitsPerIndex() + 7) / 8;
    }
}

static final class OglLight {
    final float[] ambient = {0f, 0f, 0f, 1f};
    final float[] diffuse;
    final float[] specular;
    final float[] position = {0f, 0f, 1f, 0f};
    final float[] spotDirection = {0f, 0f, -1f};
    float spotExponent;
    float spotCutoff = 180f;
    float constantAttenuation = 1f;
    float linearAttenuation;
    float quadraticAttenuation;

    private OglLight(int index) {
        diffuse = index == 0 ? new float[]{1f, 1f, 1f, 1f} : new float[]{0f, 0f, 0f, 1f};
        specular = index == 0 ? new float[]{1f, 1f, 1f, 1f} : new float[]{0f, 0f, 0f, 1f};
    }
}

    /**
     * Shared GLES state machine and object lifetime tracked across backends.
     */
static final class OglTextureUnit {
    private final OglTexture defaultTexture;
    boolean texture2DEnabled;
    boolean texCoordArrayEnabled;
    int boundTextureId;
    float[] textureMatrix = OglState.identityMatrix();
    final Deque<float[]> textureStack = new ArrayDeque<>();
    OglPointer texCoordPointer;
    int textureEnvMode = GraphicsOGL.GL_MODULATE;
    int combineRgb = GraphicsOGL.GL_MODULATE;
    int combineAlpha = GraphicsOGL.GL_MODULATE;
    final int[] srcRgb = {
            GraphicsOGL.GL_TEXTURE,
            GraphicsOGL.GL_PREVIOUS,
            GraphicsOGL.GL_CONSTANT
    };
    final int[] srcAlpha = {
            GraphicsOGL.GL_TEXTURE,
            GraphicsOGL.GL_PREVIOUS,
            GraphicsOGL.GL_CONSTANT
    };
    final int[] operandRgb = {
            GraphicsOGL.GL_SRC_COLOR,
            GraphicsOGL.GL_SRC_COLOR,
            GraphicsOGL.GL_SRC_ALPHA
    };
    final int[] operandAlpha = {
            GraphicsOGL.GL_SRC_ALPHA,
            GraphicsOGL.GL_SRC_ALPHA,
            GraphicsOGL.GL_SRC_ALPHA
    };
    int textureEnvColor;
    int rgbScale = 1;
    int alphaScale = 1;
    boolean packedModulate;
    float currentU, currentV, currentR;
    float currentQ = 1f;

    OglTextureUnit(OglTexture defaultTexture) {
        this.defaultTexture = defaultTexture;
    }

    OglTexture boundTexture(Map<Integer, OglTexture> textures) {
        return boundTextureId == 0 ? defaultTexture : textures.get(boundTextureId);
    }
    boolean enabled(Map<Integer, OglTexture> textures) {
        OglTexture texture = boundTexture(textures);
        return texture2DEnabled && texture != null && texture.width > 0 && texture.height > 0
                && (long) texture.width * texture.height <= texture.pixels.length;
    }
}

static final class OglState {
    final OglRenderer renderer;
    final OglTexture defaultTexture = new OglTexture();
    final OglTextureUnit[] textureUnits = {new OglTextureUnit(defaultTexture), new OglTextureUnit(defaultTexture)};
    int activeTextureIndex;

    OglTextureUnit activeTextureUnit() { return textureUnits[activeTextureIndex]; }
    OglTextureUnit clientTextureUnit() { return textureUnits[clientActiveTexture - GraphicsOGL.GL_TEXTURE0]; }

    final Map<Integer, OglTexture> textures;
    final Map<Integer, OglBufferObject> buffers;
    final boolean[] lightEnabled = new boolean[8];
    boolean blendCapEnabled;
    boolean depthTestEnabled;
    boolean lightingCapEnabled;
    boolean colorMaterialEnabled;
    boolean matrixPaletteEnabled;
    boolean normalizeEnabled;
    boolean rescaleNormalEnabled;
    boolean cullFaceEnabled;
    boolean alphaTestEnabled;
    boolean colorArrayEnabled;
    boolean normalArrayEnabled;
    boolean matrixIndexArrayEnabled;
    boolean weightArrayEnabled;
    int lastError = GraphicsOGL.GL_NO_ERROR;
    int matrixMode = GraphicsOGL.GL_MODELVIEW;
    int shadeModel = GraphicsOGL.GL_SMOOTH;
    int clientActiveTexture = GraphicsOGL.GL_TEXTURE0;
    int alphaFunc = GraphicsOGL.GL_ALWAYS;
    float alphaRef;
    boolean depthMask = true;
    float clearDepth = 1f;
    boolean scissorEnabled;
    int scissorX, scissorY;
    int scissorWidth, scissorHeight;
    int depthFunc = GraphicsOGL.GL_LESS;
    float depthRangeNear;
    float depthRangeFar = 1f;
    int blendSrcFactor = GraphicsOGL.GL_ONE;
    int blendDstFactor = GraphicsOGL.GL_ZERO;
    int frontFace = GraphicsOGL.GL_CCW;
    int cullFace = GraphicsOGL.GL_BACK;
    int viewportX;
    int viewportY;
    int viewportWidth = 1;
    int viewportHeight = 1;
    int unpackAlignment = 1;
    int boundArrayBufferId;
    int boundElementArrayBufferId;
    int color = 0xFFFFFFFF;
    final float[] currentNormal = {0f, 0f, 1f};
    final float[] materialAmbient = {0.2f, 0.2f, 0.2f, 1f};
    final float[] materialDiffuse = {0.8f, 0.8f, 0.8f, 1f};
    final float[] materialSpecular = {0f, 0f, 0f, 1f};
    final float[] materialEmission = {0f, 0f, 0f, 1f};
    float materialShininess;
    final float[] lightModelAmbient = {0.2f, 0.2f, 0.2f, 1f};
    boolean lightModelTwoSide;
    final OglLight[] lights = createLights();
    float[] modelViewMatrix = identityMatrix();
    float[] projectionMatrix = identityMatrix();
    final float[] modelViewNormalMatrix = new float[9];
    boolean modelViewNormalMatrixDirty = true;
    boolean modelViewNormalMatrixValid;
    final float[][] paletteMatrices = new float[OGL_MAX_PALETTE_MATRICES][];
    final float[][] paletteNormalMatrices = new float[OGL_MAX_PALETTE_MATRICES][9];
    final boolean[] paletteNormalMatrixDirty = new boolean[OGL_MAX_PALETTE_MATRICES];
    final boolean[] paletteNormalMatrixValid = new boolean[OGL_MAX_PALETTE_MATRICES];
    boolean standardModelViewConfigured;
    boolean standardProjectionConfigured;
    int currentPaletteMatrix;
    final Deque<float[]> modelViewStack = new ArrayDeque<>();
    final Deque<float[]> projectionStack = new ArrayDeque<>();
    final Deque<float[]>[] paletteMatrixStacks = createPaletteMatrixStacks();
    OglPointer vertexPointer;
    OglPointer normalPointer;
    OglPointer colorPointer;
    OglPointer matrixIndexPointer;
    OglPointer weightPointer;

    private OglState(OglRenderer renderer) {
        this.renderer = renderer;
        this.textures = SHARED_GL_OBJECT_STORE.textures;
        this.buffers = SHARED_GL_OBJECT_STORE.buffers;
        for (int i = 0; i < paletteMatrices.length; i++) {
            paletteMatrices[i] = identityMatrix();
            paletteNormalMatrixDirty[i] = true;
        }
    }

    void enableCap(int cap) {
        switch (cap) {
            case GraphicsOGL.GL_TEXTURE_2D -> activeTextureUnit().texture2DEnabled = true;
            case GraphicsOGL.GL_BLEND -> blendCapEnabled = true;
            case GraphicsOGL.GL_DEPTH_TEST -> depthTestEnabled = true;
            case GraphicsOGL.GL_SCISSOR_TEST -> scissorEnabled = true;
            case GraphicsOGL.GL_LIGHTING -> lightingCapEnabled = true;
            case GraphicsOGL.GL_COLOR_MATERIAL -> colorMaterialEnabled = true;
            case GraphicsOGL.GL_MATRIX_PALETTE_OES -> matrixPaletteEnabled = true;
            case GraphicsOGL.GL_NORMALIZE -> normalizeEnabled = true;
            case GraphicsOGL.GL_RESCALE_NORMAL -> rescaleNormalEnabled = true;
            case GraphicsOGL.GL_CULL_FACE -> cullFaceEnabled = true;
            case GraphicsOGL.GL_ALPHA_TEST -> alphaTestEnabled = true;
            default -> {
                int lightIndex = cap - GraphicsOGL.GL_LIGHT0;
                if (lightIndex >= 0 && lightIndex < lightEnabled.length) {
                    lightEnabled[lightIndex] = true;
                }
            }
        }
    }

    void disableCap(int cap) {
        switch (cap) {
            case GraphicsOGL.GL_TEXTURE_2D -> activeTextureUnit().texture2DEnabled = false;
            case GraphicsOGL.GL_BLEND -> blendCapEnabled = false;
            case GraphicsOGL.GL_DEPTH_TEST -> depthTestEnabled = false;
            case GraphicsOGL.GL_SCISSOR_TEST -> scissorEnabled = false;
            case GraphicsOGL.GL_LIGHTING -> lightingCapEnabled = false;
            case GraphicsOGL.GL_COLOR_MATERIAL -> colorMaterialEnabled = false;
            case GraphicsOGL.GL_MATRIX_PALETTE_OES -> matrixPaletteEnabled = false;
            case GraphicsOGL.GL_NORMALIZE -> normalizeEnabled = false;
            case GraphicsOGL.GL_RESCALE_NORMAL -> rescaleNormalEnabled = false;
            case GraphicsOGL.GL_CULL_FACE -> cullFaceEnabled = false;
            case GraphicsOGL.GL_ALPHA_TEST -> alphaTestEnabled = false;
            default -> {
                int lightIndex = cap - GraphicsOGL.GL_LIGHT0;
                if (lightIndex >= 0 && lightIndex < lightEnabled.length) {
                    lightEnabled[lightIndex] = false;
                }
            }
        }
    }

    void enableClientState(int array) {
        switch (array) {
            case GraphicsOGL.GL_TEXTURE_COORD_ARRAY -> clientTextureUnit().texCoordArrayEnabled = true;
            case GraphicsOGL.GL_COLOR_ARRAY -> colorArrayEnabled = true;
            case GraphicsOGL.GL_NORMAL_ARRAY -> normalArrayEnabled = true;
            case GraphicsOGL.GL_MATRIX_INDEX_ARRAY_OES -> matrixIndexArrayEnabled = true;
            case GraphicsOGL.GL_WEIGHT_ARRAY_OES -> weightArrayEnabled = true;
            default -> {
            }
        }
    }

    void disableClientState(int array) {
        switch (array) {
            case GraphicsOGL.GL_TEXTURE_COORD_ARRAY -> clientTextureUnit().texCoordArrayEnabled = false;
            case GraphicsOGL.GL_COLOR_ARRAY -> colorArrayEnabled = false;
            case GraphicsOGL.GL_NORMAL_ARRAY -> normalArrayEnabled = false;
            case GraphicsOGL.GL_MATRIX_INDEX_ARRAY_OES -> matrixIndexArrayEnabled = false;
            case GraphicsOGL.GL_WEIGHT_ARRAY_OES -> weightArrayEnabled = false;
            default -> {
            }
        }
    }

    void beginDrawing() {
        standardModelViewConfigured = false;
        standardProjectionConfigured = false;
        renderer.onBeginDrawing();
    }

    void endDrawing() {
    }

    boolean textureEnabled() {
        return textureUnits[0].enabled(textures);
    }

    boolean blendEnabled() {
        return blendCapEnabled;
    }

    boolean depthEnabled() {
        return depthTestEnabled;
    }

    boolean lightingEnabled() {
        return lightingCapEnabled;
    }

    boolean colorMaterialTracksAmbientAndDiffuse() {
        return colorMaterialEnabled;
    }

    boolean usesExtensionMatrices() {
        return renderer.usesExtensionMatrices(standardModelViewConfigured, standardProjectionConfigured);
    }

    boolean usesMatrixPalette() {
        return matrixPaletteEnabled
                && matrixIndexArrayEnabled
                && weightArrayEnabled
                && matrixIndexPointer != null
                && weightPointer != null;
    }

    OglTexture boundTexture() {
        return activeTextureUnit().boundTexture(textures);
    }

    OglBufferObject boundArrayBuffer() {
        return boundArrayBufferId == 0 ? null : buffers.get(boundArrayBufferId);
    }

    OglBufferObject boundElementArrayBuffer() {
        return boundElementArrayBufferId == 0 ? null : buffers.get(boundElementArrayBufferId);
    }

    OglBufferObject boundBuffer(int target) {
        return switch (target) {
            case GraphicsOGL.GL_ARRAY_BUFFER -> boundArrayBuffer();
            case GraphicsOGL.GL_ELEMENT_ARRAY_BUFFER -> boundElementArrayBuffer();
            default -> null;
        };
    }

    int sampleBoundTexture(float u, float v) {
        OglTexture texture = boundTexture();
        return texture == null ? 0xFFFFFFFF : texture.sample(u, v);
    }

    OglLight light(int lightEnum) {
        int index = lightEnum - GraphicsOGL.GL_LIGHT0;
        return index < 0 || index >= lights.length ? null : lights[index];
    }

    void markModelViewMatrixChanged() {
        modelViewNormalMatrixDirty = true;
    }

    void markPaletteMatrixChanged(int matrixIndex) {
        if (matrixIndex >= 0 && matrixIndex < paletteNormalMatrixDirty.length) {
            paletteNormalMatrixDirty[matrixIndex] = true;
        }
    }

    float[] normalMatrixForModelView() {
        ensureModelViewNormalMatrix();
        return modelViewNormalMatrix;
    }

    boolean normalMatrixValidForModelView() {
        ensureModelViewNormalMatrix();
        return modelViewNormalMatrixValid;
    }

    float[] normalMatrixForPalette(int matrixIndex) {
        ensurePaletteNormalMatrix(matrixIndex);
        return paletteNormalMatrices[matrixIndex];
    }

    boolean normalMatrixValidForPalette(int matrixIndex) {
        ensurePaletteNormalMatrix(matrixIndex);
        return paletteNormalMatrixValid[matrixIndex];
    }

    private void ensureModelViewNormalMatrix() {
        if (!modelViewNormalMatrixDirty) {
            return;
        }
        modelViewNormalMatrixValid = computeNormalMatrix(modelViewMatrix, modelViewNormalMatrix);
        modelViewNormalMatrixDirty = false;
    }

    private void ensurePaletteNormalMatrix(int matrixIndex) {
        if (!paletteNormalMatrixDirty[matrixIndex]) {
            return;
        }
        paletteNormalMatrixValid[matrixIndex] = computeNormalMatrix(
                paletteMatrices[matrixIndex],
                paletteNormalMatrices[matrixIndex]);
        paletteNormalMatrixDirty[matrixIndex] = false;
    }

    @SuppressWarnings("unchecked")
    private static Deque<float[]>[] createPaletteMatrixStacks() {
        Deque<float[]>[] stacks = (Deque<float[]>[]) new Deque<?>[OGL_MAX_PALETTE_MATRICES];
        for (int i = 0; i < stacks.length; i++) {
            stacks[i] = new ArrayDeque<>();
        }
        return stacks;
    }

    private static OglLight[] createLights() {
        OglLight[] lights = new OglLight[8];
        for (int i = 0; i < lights.length; i++) {
            lights[i] = new OglLight(i);
        }
        return lights;
    }

    static float[] identityMatrix() {
        return new float[]{
                1f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f,
                0f, 0f, 1f, 0f,
                0f, 0f, 0f, 1f
        };
    }

    private static boolean computeNormalMatrix(float[] matrix, float[] target) {
        if (matrix == null) {
            return false;
        }
        float a00 = matrix[0];
        float a01 = matrix[4];
        float a02 = matrix[8];
        float a10 = matrix[1];
        float a11 = matrix[5];
        float a12 = matrix[9];
        float a20 = matrix[2];
        float a21 = matrix[6];
        float a22 = matrix[10];
        float c00 = (a11 * a22) - (a12 * a21);
        float c01 = (a02 * a21) - (a01 * a22);
        float c02 = (a01 * a12) - (a02 * a11);
        float c10 = (a12 * a20) - (a10 * a22);
        float c11 = (a00 * a22) - (a02 * a20);
        float c12 = (a02 * a10) - (a00 * a12);
        float c20 = (a10 * a21) - (a11 * a20);
        float c21 = (a01 * a20) - (a00 * a21);
        float c22 = (a00 * a11) - (a01 * a10);
        float determinant = (a00 * c00) + (a01 * c10) + (a02 * c20);
        if (Math.abs(determinant) < 0.000001f) {
            return false;
        }
        float reciprocalDeterminant = 1f / determinant;
        target[0] = c00 * reciprocalDeterminant;
        target[1] = c01 * reciprocalDeterminant;
        target[2] = c02 * reciprocalDeterminant;
        target[3] = c10 * reciprocalDeterminant;
        target[4] = c11 * reciprocalDeterminant;
        target[5] = c12 * reciprocalDeterminant;
        target[6] = c20 * reciprocalDeterminant;
        target[7] = c21 * reciprocalDeterminant;
        target[8] = c22 * reciprocalDeterminant;
        return true;
    }
}
}
