package com.wayshim.consumer;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.util.Log;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.wayshim.consumer.hud.HudOverlayView;

import java.nio.charset.StandardCharsets;

/**
 * Root view, SurfaceView container, HUD overlay, virtual keyboard, layout/insets
 * callbacks, display error dialog, and background-whitelist helper for {@link MainActivity}.
 */
final class MainActivityOverlayHelper {

    interface Host {
        Activity getActivity();
        Native getNative();
        Clipboard getClipboard();
        AppSettingsStore getSettingsStore();
        DisplaySessionController getSessionController();
        InputBridgeController getInputBridge();
        CapturedPointerController getPointerController();
        KeyInputDispatcher getKeyDispatcher();
        DisplayViewport getViewport();
        void relayout();
        boolean onActivityTouchEvent(MotionEvent event);
        boolean onActivityGenericMotionEvent(MotionEvent event);
        void stopDisplaySession();
    }

    private static final String TAG = "Wayshim";

    private final Host host;
    private FrameLayout mRoot;
    private SurfaceView mSurfaceView;
    private HudOverlayView mHudOverlay;
    private VirtualKeyboardView mVirtualKeyboardView;
    private float mDensity = 1f;

    MainActivityOverlayHelper(Host host) {
        this.host = host;
    }

    FrameLayout getRoot() {
        return mRoot;
    }

    SurfaceView getSurfaceView() {
        return mSurfaceView;
    }

    HudOverlayView getHudOverlay() {
        return mHudOverlay;
    }

    VirtualKeyboardView getVirtualKeyboardView() {
        return mVirtualKeyboardView;
    }

    void buildContentView() {
        Activity act = host.getActivity();
        mSurfaceView = new SurfaceView(act);
        // Give the content view an explicit focus target. Pointer-captured events
        // are routed along the focused-view path; the root override below then
        // intercepts them before the focused child handles them.
        mSurfaceView.setFocusable(true);
        mSurfaceView.setFocusableInTouchMode(true);

        // Pointer-captured mouse/touchpad events are dispatched by ViewRootImpl to the
        // focused view hierarchy, not to Activity.onGenericMotionEvent(). Intercept
        // them at the root before they are routed to the hidden IME or any overlay;
        // this keeps capture working even while the soft keyboard owns focus.
        FrameLayout root = new FrameLayout(act) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent event) {
                if (!TabletBridge.containsTabletPointer(event))
                    return super.dispatchTouchEvent(event);

                // HUD children otherwise receive stylus DOWN first and can
                // turn it into a mouse click. Route the pen at the window edge,
                // then let only the remaining finger pointers reach the views.
                host.getInputBridge().tabletBridge.handleTabletMotionEvent(event);
                MotionEvent fingers = TabletBridge.filterTabletPointers(event, false);
                if (fingers == null)
                    return true;
                try {
                    if (!super.dispatchTouchEvent(fingers))
                        host.onActivityTouchEvent(fingers);
                    return true;
                } finally {
                    fingers.recycle();
                }
            }

            @Override
            public boolean dispatchGenericMotionEvent(MotionEvent event) {
                if (!TabletBridge.containsTabletPointer(event))
                    return super.dispatchGenericMotionEvent(event);

                // Hover and button samples can be consumed by a HUD child just
                // like touch DOWN; deliver the pen first at the window edge.
                host.getInputBridge().tabletBridge.handleTabletMotionEvent(event);
                MotionEvent fingers = TabletBridge.filterTabletPointers(event, false);
                if (fingers == null)
                    return true;
                try {
                    if (!super.dispatchGenericMotionEvent(fingers))
                        host.onActivityGenericMotionEvent(fingers);
                    return true;
                } finally {
                    fingers.recycle();
                }
            }

            @Override
            public boolean dispatchCapturedPointerEvent(MotionEvent event) {
                if (host.getPointerController().handleCapturedPointerEvent(event))
                    return true;
                return super.dispatchCapturedPointerEvent(event);
            }

            @Override
            public void dispatchPointerCaptureChanged(boolean hasCapture) {
                super.dispatchPointerCaptureChanged(hasCapture);
                host.getInputBridge().onPointerCaptureChanged(hasCapture);
            }
        };
        root.addView(mSurfaceView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        mRoot = root;
        mDensity = act.getResources().getDisplayMetrics().density;
        host.getViewport().attach(root, mSurfaceView);

        attachHudOverlay(act, root);
        attachVirtualKeyboard(act, root);

        // Reposition the virtual keyboard when the root layout size changes
        // (e.g. freeform / small-window mode resize).
        root.addOnLayoutChangeListener((v, left, top, right, bottom,
                oldLeft, oldTop, oldRight, oldBottom) -> {
            int newW = right - left;
            int newH = bottom - top;
            int oldW = oldRight - oldLeft;
            int oldH = oldBottom - oldTop;
            Log.d("VirtualKeyboard", "root layout changed: " + newW + "x" + newH
                    + " (was " + oldW + "x" + oldH + ")");
            if (newW != oldW || newH != oldH) {
                host.relayout();
                DisplaySessionController sessionController = host.getSessionController();
                if (host.getViewport().isSurfaceReady() && host.getNative() != null
                        && mSurfaceView != null && sessionController != null) {
                    v.post(sessionController::syncScreenSizeToSurface);
                }
                if (mVirtualKeyboardView != null
                        && mVirtualKeyboardView.getVisibility() == View.VISIBLE) {
                    positionVirtualKeyboard();
                }
            }
        });
        // Positioning happens lazily the first time the keyboard is shown
        // (see toggleVirtualKeyboard). Positioning it here would spin forever:
        // the view starts GONE and a GONE view is never measured.

        act.setContentView(root);
        // Establish a focused descendant after attachment so the DecorView routes
        // captured-pointer events through our content root.
        mSurfaceView.requestFocus();

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (mHudOverlay != null) mHudOverlay.applySystemInsets(insets);
            host.relayout();
            return v.onApplyWindowInsets(insets);
        });
    }

    private void attachHudOverlay(Activity act, FrameLayout root) {
        SharedPreferences hudPrefs = host.getSettingsStore().raw();
        mHudOverlay = new HudOverlayView(act, hudPrefs, new HudOverlayView.HudHost() {
            @Override public void sendKey(int action, int evdevCode) {
                Native n = host.getNative();
                if (n != null) n.sendKey(action, evdevCode);
            }
            @Override public void sendTextInput(byte[] utf8) {
                Native n = host.getNative();
                if (n != null) n.sendTextInput(utf8);
            }
            @Override public void sendMouseMotion(float dx, float dy) {
                host.getPointerController().sendCapturedTouchpadMotion(dx, dy);
            }
            @Override public void sendMouseButton(int button, boolean pressed) {
                Native n = host.getNative();
                if (n != null) n.sendMouseButton(button, pressed);
            }
            @Override public void sendMouseScroll(int axis, float value) {
                Native n = host.getNative();
                if (n != null) n.sendMouseScroll(axis, value);
            }
            @Override public void toggleVirtualKeyboard() {
                MainActivityOverlayHelper.this.toggleVirtualKeyboard();
            }
            @Override public void openSettings() {
                act.startActivity(new Intent(act, SettingsActivity.class));
            }
            @Override public void pushClipboardToRemote() {
                host.getKeyDispatcher().pushClipboardToRemote();
            }
            @Override public void pullClipboardFromRemote() {
                host.getKeyDispatcher().pullClipboardFromRemote();
            }
            @Override public void onLayoutSaved() {
                if (mRoot != null) host.relayout();
            }
            @Override public boolean isNativeReady() {
                return host.getNative() != null && host.getViewport().isSurfaceReady();
            }
            @Override public void onEditModeExited() {}
        });
        root.addView(mHudOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        mHudOverlay.post(() -> {
            if (mHudOverlay != null) mHudOverlay.rebuildActiveLayout();
        });
    }

    private void attachVirtualKeyboard(Activity act, FrameLayout root) {
        mVirtualKeyboardView = new VirtualKeyboardView(act);
        mVirtualKeyboardView.setVisibility(View.GONE);
        // Hiding the keyboard hands the floating layer back to the HUD.
        mVirtualKeyboardView.setOnDismissListener(this::applyHudVisibility);
        mVirtualKeyboardView.setOnKeyEventListener(new VirtualKeyboardView.OnKeyEventListener() {
            @Override
            public void onKeyDown(int scanCode) {
                Native n = host.getNative();
                if (n != null) n.sendKey(0, scanCode);
            }
            @Override
            public void onKeyUp(int scanCode) {
                Native n = host.getNative();
                if (n != null) n.sendKey(1, scanCode);
            }
            @Override
            public void onTextInput(String text) {
                Native n = host.getNative();
                if (n != null && text != null && !text.isEmpty()) {
                    n.sendTextInput(text.getBytes(StandardCharsets.UTF_8));
                }
            }
            @Override
            public void onScroll(float dy) {
                Native n = host.getNative();
                if (n != null) n.sendMouseScroll(0, -dy * 0.5f);
            }
            @Override
            public void onClipboardPush() {
                Clipboard.pushWithFeedback(act, host.getClipboard());
            }
            @Override
            public void onClipboardPull() {
                Clipboard.pullWithFeedback(act, host.getClipboard());
            }
        });
        // Add to root with no gravity - we will position manually.
        root.addView(mVirtualKeyboardView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.NO_GRAVITY
        ));
    }

    void positionVirtualKeyboard() {
        VirtualKeyboardView vk = mVirtualKeyboardView;
        FrameLayout root = mRoot;
        if (vk == null || root == null) return;
        if (!vk.applyContainerLayoutParams()) {
            if (!vk.isSplitArcMode() && vk.getVisibility() == View.VISIBLE) {
                vk.post(this::positionVirtualKeyboard);
            }
            return;
        }

        int w = vk.getMeasuredWidth();
        int h = vk.getMeasuredHeight();
        int parentW = root.getWidth();
        int parentH = root.getHeight();
        if (w <= 0 || h <= 0 || parentW <= 0 || parentH <= 0) {
            if (vk.getVisibility() == View.VISIBLE) {
                vk.post(this::positionVirtualKeyboard);
            }
            return;
        }
        float x = Math.max(0, Math.min((parentW - w) / 2f, parentW - w));
        float y = Math.max(0, Math.min(parentH - h - Math.round(50 * mDensity), parentH - h));
        vk.setTranslationX(x);
        vk.setTranslationY(y);
    }

    void refreshHudOverlay() {
        if (mHudOverlay == null) return;
        mHudOverlay.loadProfile();
        mHudOverlay.rebuildActiveLayout();
        applyHudVisibility();
    }

    void applyHudVisibility() {
        if (mHudOverlay == null) return;
        boolean keyboardUp = mVirtualKeyboardView != null
                && mVirtualKeyboardView.getVisibility() == View.VISIBLE;
        boolean wantHud = host.getSettingsStore().isUseHudOverlay();
        mHudOverlay.setLayer(keyboardUp
                ? HudOverlayView.LAYER_KEYBOARD
                : HudOverlayView.LAYER_HUD);
        int next = wantHud ? View.VISIBLE : View.GONE;
        mHudOverlay.setVisibility(next);
    }

    void toggleVirtualKeyboard() {
        if (mVirtualKeyboardView == null) return;
        if (mVirtualKeyboardView.getVisibility() == View.VISIBLE) {
            mVirtualKeyboardView.hideWithAnimation(null);
            return;
        }

        mVirtualKeyboardView.updateScreenSize();
        mVirtualKeyboardView.bringToFront();
        positionVirtualKeyboard();
        mVirtualKeyboardView.showWithAnimation();
        applyHudVisibility();

        Activity act = host.getActivity();
        InputMethodManager imm = act.getSystemService(InputMethodManager.class);
        if (imm != null && act.getCurrentFocus() != null) {
            imm.hideSoftInputFromWindow(act.getCurrentFocus().getWindowToken(), 0);
        }
    }

    boolean isOverlayControlAt(float x, float y) {
        if (mHudOverlay != null && mHudOverlay.isControlAt(x, y)) return true;
        View kb = mVirtualKeyboardView;
        return kb != null && kb.getVisibility() == View.VISIBLE
                && x >= kb.getX() && y >= kb.getY()
                && x < kb.getX() + kb.getWidth() && y < kb.getY() + kb.getHeight();
    }

    static final int MAX_HUD_RECTS = 64;

    float[] exportHudRectsFlat() {
        java.util.ArrayList<Float> rects = new java.util.ArrayList<>();
        if (mHudOverlay != null && mHudOverlay.getVisibility() == View.VISIBLE) {
            collectViewGroupRects(mHudOverlay, mHudOverlay.getX(), mHudOverlay.getY(), rects);
        }
        View kb = mVirtualKeyboardView;
        if (kb != null && kb.getVisibility() == View.VISIBLE
                && kb.getWidth() > 0 && kb.getHeight() > 0
                && (rects.size() / 4) < MAX_HUD_RECTS) {
            float left = kb.getX();
            float top = kb.getY();
            rects.add(left);
            rects.add(top);
            rects.add(left + kb.getWidth());
            rects.add(top + kb.getHeight());
        }
        float[] out = new float[rects.size()];
        for (int i = 0; i < rects.size(); i++) {
            out[i] = rects.get(i);
        }
        return out;
    }

    private static void collectViewGroupRects(android.view.ViewGroup parent,
                                              float offsetX, float offsetY,
                                              java.util.ArrayList<Float> out) {
        for (int i = 0; i < parent.getChildCount(); i++) {
            if ((out.size() / 4) >= MAX_HUD_RECTS) {
                return;
            }
            View child = parent.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE
                    || child.getWidth() <= 0 || child.getHeight() <= 0) {
                continue;
            }
            float left = offsetX + child.getX();
            float top = offsetY + child.getY();
            if (child instanceof android.view.ViewGroup) {
                collectViewGroupRects((android.view.ViewGroup) child, left, top, out);
            } else {
                out.add(left);
                out.add(top);
                out.add(left + child.getWidth());
                out.add(top + child.getHeight());
            }
        }
    }

    void onResumeVirtualKeyboard() {
        if (mVirtualKeyboardView != null) {
            mVirtualKeyboardView.refreshKeyboardPreferences();
            if (mVirtualKeyboardView.getVisibility() == View.VISIBLE) {
                mVirtualKeyboardView.post(this::positionVirtualKeyboard);
            }
        }
    }

    void handleConfigurationChanged() {
        DisplaySessionController sessionController = host.getSessionController();
        if (mRoot != null) {
            mRoot.post(() -> {
                WindowInsets insets = mRoot.getRootWindowInsets();
                if (insets != null && mHudOverlay != null) {
                    mHudOverlay.applySystemInsets(insets);
                }
                host.relayout();
                host.getInputBridge().updateTouchpadBounds(null);
                if (mHudOverlay != null)
                    mHudOverlay.rebuildActiveLayout();
                if (mVirtualKeyboardView != null)
                    mVirtualKeyboardView.updateScreenSize();
                if (mVirtualKeyboardView != null
                        && mVirtualKeyboardView.getVisibility() == View.VISIBLE) {
                    positionVirtualKeyboard();
                }
            });
            if (sessionController != null) {
                mRoot.postDelayed(sessionController::syncScreenSizeToSurface, 400L);
            }
        } else {
            host.relayout();
        }
    }

    void handleMultiWindowModeChanged() {
        DisplaySessionController sessionController = host.getSessionController();
        if (mRoot != null) {
            mRoot.post(() -> {
                WindowInsets insets = mRoot.getRootWindowInsets();
                if (insets != null && mHudOverlay != null) {
                    mHudOverlay.applySystemInsets(insets);
                }
                host.relayout();
            });
            if (sessionController != null) {
                mRoot.postDelayed(sessionController::syncScreenSizeToSurface, 200L);
            }
        } else {
            host.relayout();
        }
    }

    void showDisplayErrorDialog(int error) {
        Activity act = host.getActivity();
        Log.e(TAG, "HDR display connection rejected: " + error);
        host.stopDisplaySession();
        View dialogView = LayoutInflater.from(act).inflate(R.layout.dialog_editorial_info, null);
        ((TextView) dialogView.findViewById(R.id.txt_dialog_title)).setText(R.string.hdr_error_title);
        ((TextView) dialogView.findViewById(R.id.txt_dialog_message)).setText(
                error == 1 ? R.string.hdr_error_unsupported : R.string.hdr_error_surface);
        Button ok = dialogView.findViewById(R.id.btn_dialog_primary);
        ok.setText(android.R.string.ok);
        AlertDialog dialog = EditorialUi.showDialog(act, dialogView, 440, 0);
        dialog.setCancelable(false);
        ok.setOnClickListener(v -> {
            dialog.dismiss();
            act.finish();
        });
    }

    void ensureBackgroundWhitelistAndGuide(Handler lifecycleHandler) {
        Activity act = host.getActivity();
        final String pkg = act.getPackageName();
        Thread worker = new Thread(() -> {
            String quotedPkg = SuCommand.shellQuote(pkg);
            String cmd = "dumpsys deviceidle whitelist +" + quotedPkg
                    + "; cmd appops set " + quotedPkg + " RUN_ANY_IN_BACKGROUND allow"
                    + "; cmd appops set " + quotedPkg + " RUN_IN_BACKGROUND allow";
            SuCommand.CommandResult res = new SuCommand.SuRunner().run(cmd, 4000L);
            if (res.unavailable || res.timedOut || res.exitCode != 0) {
                Log.w(TAG, "su background whitelist failed: exit=" + res.exitCode
                        + " unavail=" + res.unavailable + " err=" + res.stderr);
            } else {
                Log.i(TAG, "su background whitelist applied for " + pkg);
            }
            lifecycleHandler.post(this::maybeShowKeepaliveGuide);
        }, "wayshim-su-whitelist");
        worker.setDaemon(true);
        worker.start();
    }

    private void maybeShowKeepaliveGuide() {
        Activity act = host.getActivity();
        if (act.isFinishing() || act.isDestroyed()) {
            return;
        }
        AppSettingsStore settingsStore = host.getSettingsStore();
        if (settingsStore.isKeepaliveGuideShown()) {
            return;
        }
        SettingsActivity.showKeepaliveGuideDialog(act, () ->
                settingsStore.setKeepaliveGuideShown(true));
    }
}
