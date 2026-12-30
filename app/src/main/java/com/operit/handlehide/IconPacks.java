package com.operit.handlehide;

import android.app.AlertDialog;
import android.app.Application;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ComponentInfo;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.PackageItemInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.os.Process;
import android.view.MotionEvent;
import android.view.View;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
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
            }
        });
        try {
            Class<?> provider = XposedHelpers.findClass(
                    "com.android.launcher3.icons.IconProvider", loader);
            int n = XposedBridge.hookAllMethods(provider, "getIcon", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Drawable d = find(param.args);
                    if (d != null) param.setResult(d);
                }
            }).size();
            XposedBridge.log("IconPacks: getIcon methods hooked: " + n);
        } catch (Throwable t) {
            XposedBridge.log("IconPacks: hook failed: " + t);
        }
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
                    app.deleteDatabase("app_icons.db");
                    app.createDeviceProtectedStorageContext().deleteDatabase("app_icons.db");
                    Process.killProcess(Process.myPid()); // the launcher restarts itself
                })
                .show();
    }
}
