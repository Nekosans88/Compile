package com.unityport.overlay;

import android.os.Bundle;
import android.view.ViewGroup;

/** Activity de Unity + capa de controles táctiles editables. */
public class OverlayActivity extends com.unity3d.player.UnityPlayerActivity {
    private ControlsOverlay overlay;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        overlay = new ControlsOverlay(this);
        addContentView(overlay, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }
}
