package com.shiroha.mmdskin.ui.selector;

import org.joml.Vector2d;

public interface ModelGrabView {
    boolean cursorOnly();
    boolean isClayMode();
    boolean grabsModel(long handle);
    Vector2d grabMousePosition(boolean initial);
    void finishModelDrag();
    SkinEditorCamera editorCamera();
    default float patchRadius() { return ClayHistoryPanel.defaultPatchRadius(); }
    default float sphereRadius() { return ClayHistoryPanel.defaultSphereRadius(); }
    default int arrangementFlags() { return 0; }
}
