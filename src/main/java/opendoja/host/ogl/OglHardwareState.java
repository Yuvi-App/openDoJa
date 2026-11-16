package opendoja.host.ogl;

/** Allocation-free snapshots of the virtual state last applied to a native context. */
final class OglHardwareState {
    private int[] values;
    private int cursor;
    private int count;
    private boolean valid;
    private boolean matches;

    void invalidate() { valid = false; }

    boolean renderMatches(OglRenderer.OglState state, float[] modelView, float[] projection) {
        begin();
        put(modelView); put(projection);
        put(state.depthEnabled()); put(state.depthFunc); put(state.depthMask);
        put(state.depthRangeNear); put(state.depthRangeFar);
        put(state.blendEnabled()); put(state.blendSrcFactor); put(state.blendDstFactor);
        put(state.alphaTestEnabled); put(state.alphaFunc); put(state.alphaRef);
        put(state.cullFaceEnabled); put(state.frontFace); put(state.cullFace);
        put(state.normalizeEnabled); put(state.rescaleNormalEnabled); put(state.shadeModel);
        put(state.colorMaterialEnabled); put(state.lightingEnabled());
        if (state.lightingEnabled()) {
            put(state.materialAmbient); put(state.materialDiffuse); put(state.materialSpecular);
            put(state.materialEmission); put(state.materialShininess);
            put(state.lightModelAmbient); put(state.lightModelTwoSide);
            for (int i = 0; i < state.lights.length; i++) {
                put(state.lightEnabled[i]);
                OglRenderer.OglLight light = state.lights[i];
                put(light.ambient); put(light.diffuse); put(light.specular); put(light.position);
                put(light.spotDirection); put(light.spotExponent); put(light.spotCutoff);
                put(light.constantAttenuation); put(light.linearAttenuation); put(light.quadraticAttenuation);
            }
        }
        return end();
    }

    boolean textureMatches(OglRenderer.OglTextureUnit unit, OglRenderer.OglTexture texture, boolean enabled) {
        begin();
        put(enabled);
        if (enabled) {
            put(unit.boundTextureId); put(texture.uploadRevision());
            put(texture.minFilter); put(texture.magFilter); put(texture.wrapS); put(texture.wrapT);
            put(unit.textureMatrix); put(unit.textureEnvMode);
            put(unit.combineRgb); put(unit.combineAlpha);
            put(unit.srcRgb); put(unit.srcAlpha); put(unit.operandRgb); put(unit.operandAlpha);
            put(unit.textureEnvColor); put(unit.rgbScale); put(unit.alphaScale);
        }
        return end();
    }

    private void begin() {
        if (values == null) values = new int[512];
        cursor = 0;
        matches = valid;
    }
    private boolean end() {
        boolean result = matches && cursor == count;
        count = cursor;
        valid = true;
        return result;
    }
    private void put(int value) {
        if (values[cursor] != value) matches = false;
        values[cursor++] = value;
    }
    private void put(boolean value) { put(value ? 1 : 0); }
    private void put(float value) { put(Float.floatToIntBits(value)); }
    private void put(float[] array) { for (float value : array) put(value); }
    private void put(int[] array) { for (int value : array) put(value); }
}
