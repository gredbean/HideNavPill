package com.operit.handlehide;

import android.app.Activity;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** Hides the status bar on the home screen of a Launcher3-based launcher. */
public final class NothingLook {

    public static void apply(XC_LoadPackage.LoadPackageParam lpparam) {
        XC_MethodHook hide = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Activity activity = (Activity) param.thisObject;
                if (!isHome(activity.getClass())) return;
                WindowInsetsController c = activity.getWindow().getInsetsController();
                if (c == null) return;
                c.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                c.hide(WindowInsets.Type.statusBars());
            }
        };
        XposedBridge.hookAllMethods(Activity.class, "onResume", hide);
        XposedBridge.hookAllMethods(Activity.class, "onWindowFocusChanged", hide);
        XposedBridge.log("StatusHide: loaded in " + lpparam.packageName);
        try {
            hookDoubleTap(lpparam.classLoader);
        } catch (Throwable t) {
            XposedBridge.log("StatusHide: double tap hook failed: " + t);
        }
    }

    /** Double tap on an empty part of the home screen puts the phone to sleep. */
    private static void hookDoubleTap(ClassLoader loader) {
        Class<?> listener = XposedHelpers.findClass(
                "com.android.launcher3.touch.WorkspaceTouchListener", loader);
        int n = XposedBridge.hookAllMethods(listener, "onTouch", new XC_MethodHook() {
            private GestureDetector detector;

            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                View view = (View) param.args[0];
                if (detector == null) {
                    detector = new GestureDetector(view.getContext(),
                            new GestureDetector.SimpleOnGestureListener() {
                                @Override
                                public boolean onDoubleTapEvent(MotionEvent e) {
                                    if (e.getActionMasked() == MotionEvent.ACTION_UP) sleep();
                                    return true;
                                }
                            });
                }
                detector.onTouchEvent((MotionEvent) param.args[1]);
            }
        }).size();
        XposedBridge.log("StatusHide: double tap methods hooked: " + n);
    }

    private static void sleep() {
        new Thread(() -> {
            try {
                Runtime.getRuntime()
                        .exec(new String[] {"su", "-c", "input keyevent 223"})
                        .waitFor();
            } catch (Exception e) {
                XposedBridge.log("StatusHide: lock failed: " + e);
            }
        }).start();
    }

    private static boolean isHome(Class<?> c) {
        for (; c != null; c = c.getSuperclass()) {
            if ("com.android.launcher3.Launcher".equals(c.getName())) return true;
        }
        return false;
    }
}
