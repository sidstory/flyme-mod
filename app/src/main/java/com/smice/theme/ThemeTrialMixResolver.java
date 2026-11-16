package com.smice.theme;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;

import org.json.JSONObject;
import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.FieldData;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;
import org.luckypray.dexkit.result.UsingFieldData;
import org.luckypray.dexkit.wrap.DexField;
import org.luckypray.dexkit.wrap.DexMethod;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;

final class ThemeTrialMixResolver {
    private static final String PREFS_NAME = "theme_trial_mix_dexkit";
    private static final int RULE_VERSION = 1;
    private static final String THEME_DATA =
            "com.meizu.customizecenter.manager.managermoduls.theme.common.theme.ThemeData";
    private static final String LICENSE_MANAGER =
            "com.meizu.customizecenter.manager.managermoduls.base.BaseLicenseManager";

    private ThemeTrialMixResolver() {}

    static Targets resolve(Context context, ClassLoader loader) throws Exception {
        PackageInfo info = context.getPackageManager().getPackageInfo(DexKitResolver.TARGET_PACKAGE, 0);
        File apk = new File(info.applicationInfo.sourceDir);
        String identity = RULE_VERSION + ":" + info.getLongVersionCode() + ":" + info.lastUpdateTime
                + ":" + apk.getPath() + ":" + apk.length() + ":" + apk.lastModified();
        SharedPreferences preferences = context.createDeviceProtectedStorageContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        if (identity.equals(preferences.getString("identity", ""))) {
            try {
                return load(new JSONObject(preferences.getString("targets", "")), loader, true);
            } catch (Exception ignored) {
                // A stale descriptor must never disable the existing trial/font hooks.
            }
        }
        JSONObject descriptors = scan(apk.getPath());
        Targets result = load(descriptors, loader, false);
        preferences.edit().putString("identity", identity)
                .putString("targets", descriptors.toString()).apply();
        return result;
    }

    private static JSONObject scan(String apkPath) throws Exception {
        try (DexKitBridge bridge = DexKitBridge.create(apkPath)) {
            bridge.setThreadNum(2);
            MethodData query = findOne(bridge, "component query", new MethodMatcher()
                    .returnType("java.util.List").paramTypes("java.lang.String[]")
                    .usingEqStrings("/custom/meizu/theme/mtpks/%", "/system/customizecenter/theme/mtpks%"));
            MethodData wallpaper = findOne(bridge, "wallpaper trial mode", new MethodMatcher()
                    .returnType("boolean").paramCount(3).usingEqStrings("setWallpaper")
                    .addInvoke("L" + THEME_DATA.replace('.', '/') + ";->isTrialTheme()Z"));
            // Read the directory already used by the native trial-license branch. Do not hook it.
            MethodData trialMarker = findOne(bridge, "theme trial directory", new MethodMatcher()
                    .declaredClass(new ClassMatcher().superClass(LICENSE_MANAGER)
                            .usingEqStrings("/themes/public/license/load"))
                    .returnType("boolean").paramCount(1)
                    .addInvoke("Ljava/lang/String;->startsWith(Ljava/lang/String;)Z"));
            FieldData directory = null;
            for (UsingFieldData use : trialMarker.getUsingFields()) {
                FieldData field = use.getField();
                if (!Modifier.isStatic(field.getModifiers())
                        || !"java.lang.String".equals(field.getTypeName())) continue;
                boolean pathsClass = field.getDeclaredClass().getMethods().stream().anyMatch(method ->
                        method.isStaticInitializer()
                                && method.getUsingStrings().contains("TrialThemes")
                                && method.getUsingStrings().contains("Themes"));
                if (!pathsClass) continue;
                if (directory != null && !directory.equals(field)) {
                    throw new IOException("Ambiguous theme trial directory field");
                }
                directory = field;
            }
            if (directory == null) throw new IOException("Theme trial directory field not found");
            return new JSONObject().put("query", query.getDescriptor())
                    .put("wallpaper", wallpaper.getDescriptor())
                    .put("directory", directory.getDescriptor());
        }
    }

    private static Targets load(JSONObject descriptors, ClassLoader loader, boolean cacheHit)
            throws Exception {
        Method query = new DexMethod(descriptors.getString("query")).getMethodInstance(loader);
        Method wallpaper = new DexMethod(descriptors.getString("wallpaper")).getMethodInstance(loader);
        Field directory = new DexField(descriptors.getString("directory")).getFieldInstance(loader);
        Class<?>[] parameters = wallpaper.getParameterTypes();
        if (query.getReturnType() != List.class || Modifier.isStatic(query.getModifiers())
                || query.getParameterCount() != 1 || query.getParameterTypes()[0] != String[].class
                || wallpaper.getReturnType() != boolean.class || Modifier.isStatic(wallpaper.getModifiers())
                || parameters.length != 3 || parameters[0] != int.class
                || !THEME_DATA.equals(parameters[1].getName())
                || directory.getType() != String.class || !Modifier.isStatic(directory.getModifiers())) {
            throw new IOException("Unexpected theme mix target signatures");
        }
        Method path = parameters[1].getDeclaredMethod("getPath");
        Method isTrial = parameters[1].getDeclaredMethod("isTrialTheme");
        Method setTrial = parameters[1].getDeclaredMethod("setIsTrialTheme", boolean.class);
        if (path.getReturnType() != String.class || isTrial.getReturnType() != boolean.class
                || setTrial.getReturnType() != void.class) {
            throw new IOException("Unexpected ThemeData accessors");
        }
        for (Method method : new Method[]{query, wallpaper, path, isTrial, setTrial}) {
            method.setAccessible(true);
        }
        directory.setAccessible(true);
        // Do not get the static directory here: its initializer needs the attached application.
        return new Targets(query, wallpaper, directory, path, isTrial, setTrial, cacheHit);
    }

    private static MethodData findOne(DexKitBridge bridge, String role, MethodMatcher matcher)
            throws IOException {
        MethodDataList matches = bridge.findMethod(new FindMethod().matcher(matcher));
        if (matches.size() != 1) {
            throw new IOException("DexKit mix " + role + " matched " + matches.size() + " methods");
        }
        return matches.get(0);
    }

    static final class Targets {
        final Method query, wallpaper, path, isTrial, setTrial;
        final Field directory;
        final boolean cacheHit;

        Targets(Method query, Method wallpaper, Field directory, Method path,
                Method isTrial, Method setTrial, boolean cacheHit) {
            this.query = query;
            this.wallpaper = wallpaper;
            this.directory = directory;
            this.path = path;
            this.isTrial = isTrial;
            this.setTrial = setTrial;
            this.cacheHit = cacheHit;
        }
    }
}
