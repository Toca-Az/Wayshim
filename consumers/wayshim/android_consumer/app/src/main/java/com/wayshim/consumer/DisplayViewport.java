package com.wayshim.consumer;

import android.app.Activity;
import android.view.Gravity;
import android.view.PointerIcon;
import android.view.SurfaceView;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;

/**
 * Single owner of the display SurfaceView geometry, aspect-ratio letterboxing,
 * and view-to-desktop coordinate conversion.
 */
final class DisplayViewport {
    private SurfaceView surfaceView;
    private FrameLayout root;

    private boolean surfaceReady = false;
    private int viewWidth = 0;
    private int viewHeight = 0;
    private int customWidth = 0;
    private int customHeight = 0;
    private boolean autoStretch = true;

    private float surfaceOffsetX = 0f;
    private float surfaceOffsetY = 0f;
    private float surfaceScale = 1f;

    void attach(FrameLayout root, SurfaceView surfaceView) {
        this.root = root;
        this.surfaceView = surfaceView;
    }

    SurfaceView getSurfaceView() {
        return surfaceView;
    }

    FrameLayout getRoot() {
        return root;
    }

    boolean isSurfaceReady() {
        return surfaceReady;
    }

    void setSurfaceReady(boolean ready) {
        this.surfaceReady = ready;
    }

    int getViewWidth() {
        return viewWidth;
    }

    int getViewHeight() {
        return viewHeight;
    }

    void setViewSize(int width, int height) {
        this.viewWidth = width;
        this.viewHeight = height;
    }

    void updateDisplayConfig(int customWidth, int customHeight, boolean autoStretch) {
        this.customWidth = customWidth;
        this.customHeight = customHeight;
        this.autoStretch = autoStretch;
    }

    boolean isAutoStretch() {
        return autoStretch;
    }

    int getCustomWidth() {
        return customWidth;
    }

    int getCustomHeight() {
        return customHeight;
    }

    float getSurfaceOffsetX() {
        return surfaceOffsetX;
    }

    float getSurfaceOffsetY() {
        return surfaceOffsetY;
    }

    float getSurfaceScale() {
        return surfaceScale;
    }

    int pointerViewWidth() {
        if (viewWidth > 0) return viewWidth;
        if (surfaceView != null && surfaceView.getWidth() > 0) return surfaceView.getWidth();
        return root != null ? root.getWidth() : 0;
    }

    int pointerViewHeight() {
        if (viewHeight > 0) return viewHeight;
        if (surfaceView != null && surfaceView.getHeight() > 0) return surfaceView.getHeight();
        return root != null ? root.getHeight() : 0;
    }

    float pointerOriginX() {
        return autoStretch ? 0f : surfaceOffsetX;
    }

    float pointerOriginY() {
        return autoStretch ? 0f : surfaceOffsetY;
    }

    float pointerScaleX() {
        int vw = pointerViewWidth();
        return (customWidth > 0 && vw > 0) ? (float) customWidth / vw : 1.0f;
    }

    float pointerScaleY() {
        int vh = pointerViewHeight();
        return (customHeight > 0 && vh > 0) ? (float) customHeight / vh : 1.0f;
    }

    float nativeScaleX() {
        if (!autoStretch) return 1.0f / surfaceScale;
        return (customWidth > 0 && viewWidth > 0) ? (float) customWidth / viewWidth : 1.0f;
    }

    float nativeScaleY() {
        if (!autoStretch) return 1.0f / surfaceScale;
        return (customHeight > 0 && viewHeight > 0) ? (float) customHeight / viewHeight : 1.0f;
    }

    float[] convertToNativeCoords(float x, float y) {
        if (!autoStretch && customWidth > 0 && surfaceScale == 1f
                && root != null && root.getWidth() > 0 && root.getWidth() != customWidth) {
            relayout();
        }
        float sx = nativeScaleX();
        float sy = nativeScaleY();
        if (autoStretch) {
            return new float[]{x * sx, y * sy};
        }
        return new float[]{(x - surfaceOffsetX) * sx, (y - surfaceOffsetY) * sy};
    }

    void relayout() {
        if (surfaceView == null) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) surfaceView.getLayoutParams();
        if (lp == null) return;
        if (autoStretch) {
            resetSurfaceLayout(lp);
        } else {
            adjustSurfaceViewLayout(lp);
        }
    }

    private void resetSurfaceLayout(FrameLayout.LayoutParams lp) {
        boolean changed = lp.width != FrameLayout.LayoutParams.MATCH_PARENT
                || lp.height != FrameLayout.LayoutParams.MATCH_PARENT
                || lp.gravity != Gravity.NO_GRAVITY
                || lp.leftMargin != 0
                || lp.topMargin != 0
                || lp.bottomMargin != 0;
        lp.width = FrameLayout.LayoutParams.MATCH_PARENT;
        lp.height = FrameLayout.LayoutParams.MATCH_PARENT;
        lp.gravity = Gravity.NO_GRAVITY;
        lp.leftMargin = 0;
        lp.topMargin = 0;
        lp.bottomMargin = 0;
        surfaceOffsetX = 0f;
        surfaceOffsetY = 0f;
        surfaceScale = 1f;
        if (changed) surfaceView.setLayoutParams(lp);
    }

    private void adjustSurfaceViewLayout(FrameLayout.LayoutParams lp) {
        if (customWidth <= 0 || customHeight <= 0 || root == null) {
            resetSurfaceLayout(lp);
            return;
        }
        int parentW = root.getWidth();
        int parentH = root.getHeight();
        if (parentW <= 0 || parentH <= 0) {
            root.post(this::relayout);
            return;
        }
        int availH = Math.max(1, parentH);
        float customRatio = (float) customWidth / customHeight;
        float screenRatio = (float) parentW / availH;

        int surfaceW;
        int surfaceH;
        if (customRatio > screenRatio) {
            surfaceW = parentW;
            surfaceH = Math.max(1, (int) (parentW / customRatio));
        } else {
            surfaceH = availH;
            surfaceW = Math.max(1, (int) (availH * customRatio));
        }

        boolean changed = lp.width != surfaceW
                || lp.height != surfaceH
                || lp.gravity != Gravity.CENTER
                || lp.leftMargin != 0
                || lp.topMargin != 0
                || lp.bottomMargin != 0;
        lp.width = surfaceW;
        lp.height = surfaceH;
        lp.gravity = Gravity.CENTER;
        lp.leftMargin = 0;
        lp.topMargin = 0;
        lp.bottomMargin = 0;
        if (changed) surfaceView.setLayoutParams(lp);

        surfaceOffsetX = (parentW - surfaceW) / 2f;
        surfaceOffsetY = (availH - surfaceH) / 2f;
        surfaceScale = (float) surfaceW / customWidth;
    }

    static void setupFullscreen(Activity act) {
        WindowInsetsController ctrl = act.getWindow().getInsetsController();
        if (ctrl != null) {
            ctrl.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
            ctrl.setSystemBarsBehavior(
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        }
        act.getWindow().getAttributes().layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
    }

    static void setupCursorHiding(Activity act, SurfaceView surfaceView) {
        if (surfaceView != null) {
            surfaceView.setPointerIcon(PointerIcon.getSystemIcon(act, PointerIcon.TYPE_NULL));
        }
    }
}
