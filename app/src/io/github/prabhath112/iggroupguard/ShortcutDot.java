package io.github.prabhath112.iggroupguard;

import android.accessibilityservice.AccessibilityService;
import android.database.ContentObserver;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.List;

/**
 * Green "ON" dot on Android's floating accessibility shortcut button. The system draws that button
 * with the app icon from the manifest and an app cannot change it, so while the service runs we
 * draw a small dot over it; no dot = guard is off (the service is not running to draw it).
 * The button is a small SystemUI window whose node is labelled with our app name.
 */
final class ShortcutDot {

    // ponytail: 1 s poll of getWindows() (cheap: only small system windows are opened); the dot lags up
    // to 1 s behind a drag. Events cannot drive it: the service only gets events from Instagram.
    private static final long POLL_MS = 1000;

    private final AccessibilityService service;
    private final WindowManager wm;
    private final Handler handler;
    private final String label;
    private final int size;
    private View dot;
    private final Rect shown = new Rect();

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            update(find());
            handler.postDelayed(this, POLL_MS);
        }
    };

    ShortcutDot(AccessibilityService service, WindowManager wm, Handler handler) {
        this.service = service;
        this.wm = wm;
        this.handler = handler;
        this.label = service.getString(R.string.app_name);
        this.size = Math.round(5 * service.getResources().getDisplayMetrics().density);
    }

    // Floating accessibility button targets (Settings.Secure.ACCESSIBILITY_BUTTON_TARGETS, hidden constant).
    private static final String BUTTON_TARGETS = "accessibility_button_targets";

    private final ContentObserver targets = new ContentObserver(null) {
        @Override public void onChange(boolean selfChange) { handler.post(resync); }
    };
    private final Runnable resync = new Runnable() { @Override public void run() { sync(); } };
    private boolean watching;

    /** Polls only while the floating shortcut button is set up for this app, so outside Instagram the
     *  service does nothing at all unless the user added the shortcut. The floating button exists from
     *  Android 11; before that the button sits in the navigation bar and has no dot. */
    void start() {
        if (Build.VERSION.SDK_INT < 30) return;
        if (!watching) {
            service.getContentResolver().registerContentObserver(
                    Settings.Secure.getUriFor(BUTTON_TARGETS), false, targets);
            watching = true;
        }
        sync();
    }

    void stop() {
        if (watching) {
            service.getContentResolver().unregisterContentObserver(targets);
            watching = false;
        }
        handler.removeCallbacks(poll);
        update(null);
    }

    private void sync() {
        handler.removeCallbacks(poll);
        boolean on = shortcutSet();
        android.util.Log.i(GroupGuardService.TAG, "shortcut dot " + (on ? "watching" : "idle"));
        if (on) handler.post(poll); else update(null);
    }

    private boolean shortcutSet() {
        try {
            String t = Settings.Secure.getString(service.getContentResolver(), BUTTON_TARGETS);
            return t != null && t.contains(service.getPackageName() + "/");
        } catch (SecurityException e) {
            return true; // ponytail: setting not readable on this build, keep the old always-poll behaviour
        }
    }

    /** Screen bounds of the floating shortcut button for this app, or null if it is not on screen. */
    private Rect find() {
        List<AccessibilityWindowInfo> windows = service.getWindows();
        if (windows == null) return null;
        int half = service.getResources().getDisplayMetrics().widthPixels / 2;
        Rect r = new Rect();
        for (AccessibilityWindowInfo w : windows) {
            if (w == null || w.getType() != AccessibilityWindowInfo.TYPE_SYSTEM) continue;
            w.getBoundsInScreen(r);
            if (r.width() >= half) continue; // status bar, shade, nav bar: not the small floating button
            AccessibilityNodeInfo node = labelled(w.getRoot(), 0);
            if (node != null) {
                node.getBoundsInScreen(r);
                return r.isEmpty() ? null : r;
            }
        }
        return null;
    }

    private AccessibilityNodeInfo labelled(AccessibilityNodeInfo n, int depth) {
        if (n == null || depth > 4) return null;
        if (label.contentEquals(n.getContentDescription() == null ? "" : n.getContentDescription())) return n;
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo hit = labelled(n.getChild(i), depth + 1);
            if (hit != null) return hit;
        }
        return null;
    }

    private void update(Rect button) {
        if (button == null) {
            if (dot != null) {
                try { wm.removeView(dot); } catch (IllegalArgumentException e) { /* already gone */ }
                dot = null;
                shown.setEmpty();
            }
            return;
        }
        if (dot != null && button.equals(shown)) return;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(size, size,
                // top-right of the icon, which sits in the middle of the button
                button.centerX() + button.width() / 4 - size / 2,
                button.centerY() - button.height() / 4 - size / 2,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE // taps go to the button
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.windowAnimations = 0;
        try {
            if (dot == null) {
                GradientDrawable g = new GradientDrawable();
                g.setShape(GradientDrawable.OVAL);
                g.setColor(0xFF2ECC71); // green = on
                g.setStroke(1, 0x801B1B1B); // hairline ring so it still reads on light backgrounds
                dot = new View(service);
                dot.setBackground(g);
                dot.setAlpha(0.35f); // a hint, not a badge: the shortcut button itself fades when idle
                dot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                wm.addView(dot, lp);
            } else {
                wm.updateViewLayout(dot, lp);
            }
            shown.set(button);
        } catch (RuntimeException e) {
            dot = null; // window token gone (service stopping); next poll retries or stop() cleans up
            shown.setEmpty();
        }
    }
}
