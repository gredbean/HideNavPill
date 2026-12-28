package com.operit.handlehide;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

import java.util.HashMap;
import java.util.Map;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/** Warm white glyphs, clear backgrounds, no status bar on the Nothing home screen. */
public final class NothingLook {

    private static final String TAG = "NothingLook";
    private static final int WARM = 0xFFD8CFC0;
    private static final int CLEAR = Color.TRANSPARENT;

    private static final Map<String, Integer> COLORS = new HashMap<>();

    private static void put(int color, String... names) {
        for (String name : names) COLORS.put(name, color);
    }

    static {
        put(CLEAR,
                // icon plates
                "icon_pack_nothing_icon_bg_color",
                "icon_pack_default_icon_bg_color",
                "mono_nothing_background_color",
                "mono_color_background_color",
                "themed_icon_background_color",
                "themed_icon_adaptive_background_color",
                // folders
                "nt_folder_background",
                "color_folder_background",
                "folder_background_dark",
                "folder_background_light",
                // app page
                "nt_all_apps_scrim_color",
                "nt_all_apps_scrim_color_nt_mono",
                "nt_all_apps_content_background_color",
                "color_all_apps_content_background_color",
                "color_all_apps_content_background_color_in_icon_pack");
        put(WARM,
                "icon_pack_nothing_icon_content_color",
                "icon_pack_default_icon_fg_color",
                "icon_pack_themed_icon_tint_color",
                "mono_nothing_foreground_color",
                "mono_color_foreground_color",
                "themed_icon_color");
    }

    private static Integer lookup(Resources res, int id) {
        if ((id >>> 24) != 0x7f) return null; // launcher resources only
        try {
            if (!"color".equals(res.getResourceTypeName(id))) return null;
            return COLORS.get(res.getResourceEntryName(id));
        } catch (Resources.NotFoundException e) {
            return null;
        }
    }

    public static void apply(XC_LoadPackage.LoadPackageParam lpparam) {
        hookColors();
        hookStatusBar();
        try {
            hookIcons(lpparam.classLoader);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": icon hook failed: " + t);
        }
        try {
            hookFolders(lpparam.classLoader);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": folder hook failed: " + t);
        }
        XposedBridge.log(TAG + ": loaded in " + lpparam.packageName);
    }

    /** Dark pixels become clear, bright pixels become warm white. */
    private static Paint warmPaint() {
        float cut = 60f;                    // anything darker than this disappears
        float gain = 255f / (255f - cut);
        float[] m = {
                0, 0, 0, 0, Color.red(WARM),
                0, 0, 0, 0, Color.green(WARM),
                0, 0, 0, 0, Color.blue(WARM),
                0.299f * gain, 0.587f * gain, 0.114f * gain, 0, -cut * gain,
        };
        Paint paint = new Paint();
        paint.setColorFilter(new ColorMatrixColorFilter(m));
        return paint;
    }

    private static void hookIcons(ClassLoader loader) {
        Class<?> icon = XposedHelpers.findClass(
                "com.android.launcher3.icons.FastBitmapDrawable", loader);
        final Paint paint = warmPaint();
        final ThreadLocal<Boolean> busy = new ThreadLocal<>();
        int n = XposedBridge.hookAllMethods(icon, "draw", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (busy.get() != null) return; // already inside a recoloured layer
                Canvas canvas = (Canvas) param.args[0];
                Rect b = ((Drawable) param.thisObject).getBounds();
                busy.set(true);
                int save = canvas.saveLayer(b.left, b.top, b.right, b.bottom, paint);
                canvas.drawColor(Color.BLACK); // so soft edges fade out correctly
                param.setObjectExtra("save", save);
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Object save = param.getObjectExtra("save");
                if (save == null) return;
                ((Canvas) param.args[0]).restoreToCount((Integer) save);
                busy.remove();
            }
        }).size();
        XposedBridge.log(TAG + ": icon draw methods hooked: " + n);
    }

    private static void hookFolders(ClassLoader loader) {
        Class<?> bg = XposedHelpers.findClass(
                "com.android.launcher3.folder.PreviewBackground", loader);
        XC_MethodHook skip = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                param.setResult(null);
            }
        };
        int n = 0;
        for (String name : new String[] {"drawBackground", "drawBackgroundStroke", "drawShadow"}) {
            n += XposedBridge.hookAllMethods(bg, name, skip).size();
        }
        XposedBridge.log(TAG + ": folder background methods hooked: " + n);
    }

    private static void hookColors() {
        XC_MethodHook byId = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Integer c = lookup((Resources) param.thisObject, (Integer) param.args[0]);
                if (c == null) return;
                boolean list = param.getResult() instanceof ColorStateList;
                param.setResult(list ? (Object) ColorStateList.valueOf(c) : (Object) c);
            }
        };
        XposedBridge.hookAllMethods(Resources.class, "getColor", byId);
        XposedBridge.hookAllMethods(Resources.class, "getColorStateList", byId);

        XC_MethodHook byAttr = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                TypedArray a = (TypedArray) param.thisObject;
                int id = a.getResourceId((Integer) param.args[0], 0);
                Integer c = lookup(a.getResources(), id);
                if (c == null) return;
                if ("getColor".equals(param.method.getName())) {
                    param.setResult(c);
                } else {
                    param.setResult(ColorStateList.valueOf(c));
                }
            }
        };
        XposedBridge.hookAllMethods(TypedArray.class, "getColor", byAttr);
        XposedBridge.hookAllMethods(TypedArray.class, "getColorStateList", byAttr);
    }

    private static void hookStatusBar() {
        XC_MethodHook hide = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Activity activity = (Activity) param.thisObject;
                if (!isHome(activity.getClass())) return;
                Window window = activity.getWindow();
                WindowInsetsController controller = window.getInsetsController();
                if (controller == null) return;
                controller.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                controller.hide(WindowInsets.Type.statusBars());
            }
        };
        XposedBridge.hookAllMethods(Activity.class, "onResume", hide);
        XposedBridge.hookAllMethods(Activity.class, "onWindowFocusChanged", hide);
    }

    private static boolean isHome(Class<?> c) {
        for (; c != null; c = c.getSuperclass()) {
            if ("com.android.launcher3.Launcher".equals(c.getName())) return true;
        }
        return false;
    }
}
