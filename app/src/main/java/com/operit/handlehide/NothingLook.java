package com.operit.handlehide;

import android.app.Activity;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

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
                final Activity activity = (Activity) param.thisObject;
                XposedBridge.log("StatusHide: launcher event");
                if (!isHome(activity.getClass())) return;
                final View decor = activity.getWindow().getDecorView();
                Runnable run = () -> hideBar(activity);
                decor.post(run);
                decor.postDelayed(run, 500); // again, after the launcher has finished
            }
        };
        XposedBridge.log("StatusHide: build 3 loaded in " + lpparam.packageName);
        try {
            Class<?> launcher = XposedHelpers.findClass(
                    "com.android.launcher3.Launcher", lpparam.classLoader);
            int n = XposedBridge.hookAllMethods(launcher, "onResume", hide).size()
                    + XposedBridge.hookAllMethods(launcher, "onWindowFocusChanged", hide).size();
            XposedBridge.log("StatusHide: launcher methods hooked: " + n);
        } catch (Throwable t) {
            XposedBridge.log("StatusHide: launcher hook failed: " + t);
        }
        // second route, in case the launcher's own methods are never reached
        XposedBridge.hookAllMethods(android.app.Instrumentation.class,
                "callActivityOnResume", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                final Activity activity = (Activity) param.args[0];
                XposedBridge.log("StatusHide: resumed " + activity.getClass().getName());
                if (!isHome(activity.getClass())) return;
                activity.getWindow().getDecorView().postDelayed(() -> hideBar(activity), 500);
            }
        });
        IconPacks.apply(lpparam.classLoader);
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
                IconPacks.onTouch(view, (MotionEvent) param.args[1]);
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

    @SuppressWarnings("deprecation")
    private static void hideBar(Activity activity) {
        Window window = activity.getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        WindowInsetsController c = window.getInsetsController();
        if (c != null) {
            c.setSystemBarsBehavior(
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            c.hide(WindowInsets.Type.statusBars());
        }
        XposedBridge.log("StatusHide: hid bar on " + activity.getClass().getName());
    }

    private static boolean isHome(Class<?> c) {
        if (c.getName().endsWith("Launcher")) return true;
        for (; c != null; c = c.getSuperclass()) {
            if ("com.android.launcher3.Launcher".equals(c.getName())) return true;
        }
        return false;
    }
}
