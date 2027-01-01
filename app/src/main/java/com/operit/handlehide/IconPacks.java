package com.operit.handlehide;

import android.app.AlertDialog;
import android.app.Application;
import android.app.WallpaperManager;
import android.content.ComponentCallbacks;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ComponentInfo;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.PackageItemInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Picture;
import android.graphics.Rect;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Third-party icon packs for Launcher3. Two-finger tap on the home screen picks one. */
final class IconPacks {

    private static Context app;
    private static String pack = "";
    private static Resources packRes;
    private static final Map<String, String> byComponent = new HashMap<>();
    private static final Map<String, String> byPackage = new HashMap<>();
    private static long downAt;
    private static boolean twoFingers;

    static void apply(ClassLoader loader) {
        XposedBridge.hookAllMethods(android.app.Instrumentation.class,
                "callApplicationOnCreate", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                app = (Application) param.args[0];
                load();
                try {
                    watchWallpaper();
                    watchTheme();
                } catch (Throwable t) {
                    XposedBridge.log("IconPacks: wallpaper watch failed: " + t);
                }
            }
        });
        try {
            hookShortcuts(loader);
        } catch (Throwable t) {
            XposedBridge.log("IconPacks: shortcut hook failed: " + t);
        }
        try {
            Class<?> provider = XposedHelpers.findClass(
                    "com.android.launcher3.icons.IconProvider", loader);
            int n = XposedBridge.hookAllMethods(provider, "getIcon", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object r = param.getResult();
                    if (packRes == null || r instanceof Converted || !(r instanceof Drawable)) return;
                    if (!hasApp(param.args)) return;
                    Drawable d = find(param.args);
                    try {
                        param.setResult(d != null ? d : convert((Drawable) r));
                    } catch (Throwable t) {
                        XposedBridge.log("IconPacks: convert failed: " + t);
                    }
                }
            }).size();
            XposedBridge.log("IconPacks: getIcon methods hooked: " + n);
        } catch (Throwable t) {
            XposedBridge.log("IconPacks: hook failed: " + t);
        }
    }

    private static int plateColor = 0xFF303030;
    private static int glyphColor = 0xFFC6C6C6;

    private static final class Converted extends AdaptiveIconDrawable {
        Converted(Drawable glyph) {
            super(new ColorDrawable(plateColor), glyph);
        }
    }

    /** Takes the plate and glyph colours from one of the pack's own icons. */
    private static void sampleColors() {
        // fallback if no icon can be read: follow the light or dark theme
        boolean dark = night(app.getResources().getConfiguration());
        plateColor = dark ? 0xFF303030 : 0xFFE8E8E8;
        glyphColor = dark ? 0xFFC6C6C6 : 0xFF303030;
        for (String n : new String[] {"settings", "camera", "phone", "clock", "calculator"}) {
            int id = packRes.getIdentifier(n, "drawable", pack);
            if (id == 0) continue;
            try {
                if (sample(packRes.getDrawable(id, null))) {
                    XposedBridge.log("IconPacks: colours from " + n + ": "
                            + Integer.toHexString(plateColor) + " "
                            + Integer.toHexString(glyphColor) + ", dark=" + dark);
                    return;
                }
            } catch (Throwable t) {
                XposedBridge.log("IconPacks: sampling " + n + " failed: " + t);
            }
        }
        XposedBridge.log("IconPacks: using fallback colours, dark=" + dark);
    }

    private static boolean sample(Drawable d) {
        final int s = 192;
        Picture picture = new Picture();
        Canvas canvas = picture.beginRecording(s, s);
        d.setBounds(0, 0, s, s);
        d.draw(canvas);
        picture.endRecording();
        Bitmap bmp = Bitmap.createBitmap(picture, s, s, Bitmap.Config.ARGB_8888);
        int plate = bmp.getPixel(s / 2, s / 10);
        if (Color.alpha(plate) < 250) return false;
        int glyph = plate, best = 0;
        for (int y = s / 4; y < s * 3 / 4; y++) {
            for (int x = s / 4; x < s * 3 / 4; x++) {
                int c = bmp.getPixel(x, y);
                int diff = Math.abs(Color.red(c) - Color.red(plate))
                        + Math.abs(Color.green(c) - Color.green(plate))
                        + Math.abs(Color.blue(c) - Color.blue(plate));
                if (Color.alpha(c) >= 250 && diff > best) {
                    best = diff;
                    glyph = c;
                }
            }
        }
        if (best < 40) return false;
        plateColor = plate;
        glyphColor = glyph;
        return true;
    }

    private static boolean night(Configuration c) {
        return (c.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    /** Rebuilds the icons when the light or dark theme changes. */
    private static void watchTheme() {
        final boolean dark = night(app.getResources().getConfiguration());
        // the theme may have changed while the launcher was not running
        if (prefs().getBoolean("dark", dark) != dark) {
            app.deleteDatabase("app_icons.db");
            app.createDeviceProtectedStorageContext().deleteDatabase("app_icons.db");
        }
        prefs().edit().putBoolean("dark", dark).commit();
        app.registerComponentCallbacks(new ComponentCallbacks() {
            @Override
            public void onConfigurationChanged(Configuration c) {
                if (night(c) == dark) return;
                prefs().edit().putBoolean("dark", night(c)).commit();
                new Handler(Looper.getMainLooper()).postDelayed(IconPacks::refresh, 1500);
            }

            @Override
            public void onLowMemory() {
            }
        });
    }

    private static void watchWallpaper() {
        app.getSystemService(WallpaperManager.class).addOnColorsChangedListener(
                (colors, which) -> {
                    if ((which & WallpaperManager.FLAG_SYSTEM) == 0) return;
                    // give the system a moment to apply the new palette first
                    new Handler(Looper.getMainLooper()).postDelayed(IconPacks::refresh, 3000);
                }, new Handler(Looper.getMainLooper()));
    }

    /** Drops the icon cache and restarts the launcher. */
    private static void refresh() {
        app.deleteDatabase("app_icons.db");
        app.createDeviceProtectedStorageContext().deleteDatabase("app_icons.db");
        Process.killProcess(Process.myPid()); // the launcher restarts itself
    }

    private static boolean hasApp(Object[] args) {
        for (Object a : args) {
            if (a instanceof LauncherActivityInfo || a instanceof PackageItemInfo) return true;
        }
        return false;
    }

    /** Redraws any icon as a light glyph on the grey plate. */
    private static Drawable convert(Drawable src) {
        final int s = 192;
        final int full = s * 3 / 2; // adaptive layers are 1.5x the visible area
        // a Picture can draw bitmaps kept in graphics memory, a plain Canvas cannot
        Picture picture = new Picture();
        Canvas canvas = picture.beginRecording(full, full);
        Rect old = src.copyBounds();
        int sampleX = full / 2, sampleY;
        if (src instanceof AdaptiveIconDrawable) {
            AdaptiveIconDrawable icon = (AdaptiveIconDrawable) src;
            canvas.translate(s / 4f, s / 4f);
            icon.setBounds(0, 0, s, s);
            if (icon.getBackground() != null) icon.getBackground().draw(canvas);
            if (icon.getForeground() != null) icon.getForeground().draw(canvas);
            sampleY = s / 4 + s / 10;
        } else {
            int size = s * 3 / 4;
            canvas.translate((full - size) / 2f, (full - size) / 2f);
            src.setBounds(0, 0, size, size);
            src.draw(canvas);
            sampleY = (full - size) / 2 + size / 10;
        }
        picture.endRecording();
        src.setBounds(old);
        Bitmap bmp = Bitmap.createBitmap(picture, full, full, Bitmap.Config.ARGB_8888);

        int[] px = new int[full * full];
        bmp.getPixels(px, 0, full, 0, 0, full, full);
        int bg = px[sampleY * full + sampleX];
        boolean plate = Color.alpha(bg) > 128;
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            int alpha = Color.alpha(c);
            if (plate) {
                int diff = Math.max(Math.abs(Color.red(c) - Color.red(bg)),
                        Math.max(Math.abs(Color.green(c) - Color.green(bg)),
                                Math.abs(Color.blue(c) - Color.blue(bg))));
                alpha = alpha * Math.min(255, diff * 2) / 255;
            }
            px[i] = (alpha << 24) | (glyphColor & 0x00FFFFFF);
        }
        Bitmap out = Bitmap.createBitmap(px, full, full, Bitmap.Config.ARGB_8888);
        return new Converted(new BitmapDrawable(app.getResources(), out));
    }

    /** Website and settings shortcuts: swap the icon on the view that shows it. */
    private static void restyle(TextView view, Object info) {
        if (packRes == null) return;
        int type = XposedHelpers.getIntField(info, "itemType");
        if (type != 1 && type != 6) return; // 1 and 6 are the shortcut types
        Drawable[] shown = view.getCompoundDrawables();
        int side = shown[1] != null ? 1 : 0;
        if (shown[side] == null) return;

        CharSequence title = (CharSequence) XposedHelpers.getObjectField(info, "title");
        String label = title == null ? "" : title.toString().toLowerCase(Locale.ROOT).trim();
        String name = label.replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
        Drawable d = null;
        String[] tries = {name, name.replace("_", ""), name.split("_")[0]};
        for (String t : tries) {
            int id = t.isEmpty() ? 0 : packRes.getIdentifier(t, "drawable", pack);
            if (id != 0) {
                d = packRes.getDrawable(id, null);
                break;
            }
        }
        if (d == null) d = convert(shown[side]);
        d.setBounds(shown[side].getBounds());
        // remember the pair, so the original is swapped out whenever it comes back
        XposedHelpers.setAdditionalInstanceField(view, SWAP, new Drawable[] {shown[side], d});
        shown[side] = d;
        view.setCompoundDrawables(shown[0], shown[1], shown[2], shown[3]);
    }

    private static final String SWAP = "hnp_swap";

    private static void hookShortcuts(ClassLoader loader) {
        Class<?> bubble = XposedHelpers.findClass("com.android.launcher3.BubbleTextView", loader);
        int n = 0;
        for (Method m : bubble.getDeclaredMethods()) {
            if (!m.getName().startsWith("applyFrom") || m.getParameterTypes().length == 0) continue;
            XposedBridge.hookMethod(m, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    // the view may be reused for another item
                    XposedHelpers.removeAdditionalInstanceField(param.thisObject, SWAP);
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        restyle((TextView) param.thisObject, param.args[0]);
                    } catch (Throwable t) {
                        XposedBridge.log("IconPacks: shortcut failed: " + t);
                    }
                }
            });
            n++;
        }
        XposedBridge.hookAllMethods(TextView.class, "setCompoundDrawables", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Object pair = XposedHelpers.getAdditionalInstanceField(param.thisObject, SWAP);
                if (pair == null) return;
                Drawable[] swap = (Drawable[]) pair;
                for (int i = 0; i < param.args.length; i++) {
                    if (param.args[i] == swap[0]) {
                        swap[1].setBounds(swap[0].getBounds());
                        param.args[i] = swap[1];
                    }
                }
            }
        });
        XposedBridge.log("IconPacks: shortcut methods hooked: " + n);
    }

    private static SharedPreferences prefs() {
        return app.createDeviceProtectedStorageContext()
                .getSharedPreferences("hnp_iconpack", Context.MODE_PRIVATE);
    }

    private static void load() {
        try {
            pack = prefs().getString("pack", "");
            if (pack.isEmpty()) return;
            packRes = app.getPackageManager().getResourcesForApplication(pack);
            XmlPullParser xml;
            int id = packRes.getIdentifier("appfilter", "xml", pack);
            if (id != 0) {
                xml = packRes.getXml(id);
            } else {
                InputStream in = packRes.getAssets().open("appfilter.xml");
                xml = XmlPullParserFactory.newInstance().newPullParser();
                xml.setInput(in, null);
            }
            for (int e = xml.next(); e != XmlPullParser.END_DOCUMENT; e = xml.next()) {
                if (e != XmlPullParser.START_TAG || !"item".equals(xml.getName())) continue;
                String c = xml.getAttributeValue(null, "component");
                String d = xml.getAttributeValue(null, "drawable");
                if (c == null || d == null || !c.startsWith("ComponentInfo{")) continue;
                c = c.substring(14, c.length() - 1);
                int slash = c.indexOf('/');
                if (slash < 0) continue;
                byComponent.put(c, d);
                byPackage.put(c.substring(0, slash), d);
            }
            sampleColors();
            XposedBridge.log("IconPacks: " + pack + ", entries: " + byComponent.size());
        } catch (Throwable t) {
            XposedBridge.log("IconPacks: could not load " + pack + ": " + t);
        }
    }

    private static Drawable find(Object[] args) {
        if (packRes == null) return null;
        String name = null;
        for (Object a : args) {
            if (a instanceof LauncherActivityInfo) {
                ComponentName c = ((LauncherActivityInfo) a).getComponentName();
                name = byComponent.get(c.getPackageName() + "/" + c.getClassName());
                if (name == null) name = byPackage.get(c.getPackageName());
            } else if (a instanceof ComponentInfo) {
                ComponentInfo c = (ComponentInfo) a;
                name = byComponent.get(c.packageName + "/" + c.name);
                if (name == null) name = byPackage.get(c.packageName);
            } else if (a instanceof PackageItemInfo) {
                name = byPackage.get(((PackageItemInfo) a).packageName);
            }
        }
        if (name == null) return null;
        int id = packRes.getIdentifier(name, "drawable", pack);
        return id == 0 ? null : packRes.getDrawable(id, null);
    }

    static void onTouch(View view, MotionEvent e) {
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            downAt = e.getEventTime();
            twoFingers = false;
        } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
            twoFingers = e.getPointerCount() == 2;
        } else if (action == MotionEvent.ACTION_UP && twoFingers
                && e.getEventTime() - downAt < 350) {
            choose(view.getContext());
        }
    }

    private static void choose(Context context) {
        PackageManager pm = context.getPackageManager();
        Map<String, String> found = new LinkedHashMap<>();
        found.put("", "Default icons");
        for (String action : new String[] {"org.adw.launcher.THEMES", "com.novalauncher.THEME"}) {
            for (ResolveInfo r : pm.queryIntentActivities(new Intent(action), 0)) {
                found.put(r.activityInfo.packageName,
                        r.activityInfo.applicationInfo.loadLabel(pm).toString());
            }
        }
        final List<String> ids = new ArrayList<>(found.keySet());
        new AlertDialog.Builder(context)
                .setTitle("Icon pack")
                .setItems(found.values().toArray(new CharSequence[0]), (dialog, i) -> {
                    prefs().edit().putString("pack", ids.get(i)).commit();
                    refresh();
                })
                .show();
    }
}
