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
import java.util.Map;

final class ThemeMixPurchaseResolver {
    private static final String PREFS_NAME = "theme_mix_purchase_dexkit";
    private static final int RULE_VERSION = 1;
    private static final String THEME_DATA =
            "com.meizu.customizecenter.manager.managermoduls.theme.common.theme.ThemeData";
    private static final String LICENSE_MANAGER =
            "com.meizu.customizecenter.manager.managermoduls.base.BaseLicenseManager";

    private ThemeMixPurchaseResolver() {}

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
                // A stale descriptor must not affect the previously installed theme/font hooks.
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
            MethodData themeLicense = one(bridge, "theme license entry", new MethodMatcher()
                    .declaredClass(new ClassMatcher().superClass(LICENSE_MANAGER)
                            .usingEqStrings("/themes/public/license/load"))
                    .returnType("boolean").paramTypes(THEME_DATA));
            MethodData check = one(bridge, "component mix check", new MethodMatcher()
                    .returnType("boolean").paramCount(1).addInvoke(themeLicense.getDescriptor())
                    .addInvoke("Ljava/util/List;->iterator()Ljava/util/Iterator;"));
            String applyInfo = check.getParamTypeNames().get(0);
            MethodData base = one(bridge, "mix base theme", new MethodMatcher()
                    .declaredClass(applyInfo).returnType(THEME_DATA).paramCount(0));
            MethodData mixed = one(bridge, "mixed theme list", new MethodMatcher()
                    .declaredClass(applyInfo).returnType("java.util.List").paramCount(0));
            MethodData selections = one(bridge, "mixed component map", new MethodMatcher()
                    .declaredClass(applyInfo).returnType("java.util.Map").paramCount(0));
            MethodData entry = one(bridge, "mix check caller", new MethodMatcher()
                    .declaredClass(check.getDeclaredClassName()).returnType("int").paramCount(3)
                    .addInvoke(check.getDescriptor()));
            MethodData license = one(bridge, "purchased-only license condition", new MethodMatcher()
                    .declaredClass(LICENSE_MANAGER).returnType("boolean").paramCount(3)
                    .usingEqStrings("checkLicense, fail to get md5.",
                            "checkLicense, fail to generate verifyBytes.")
                    .addUsingNumber(1005));
            String request = license.getParamTypeNames().get(0);
            MethodData licenseCaller = one(bridge, "license check caller", new MethodMatcher()
                    .declaredClass(LICENSE_MANAGER).returnType("boolean").paramTypes(request)
                    .addInvoke(license.getDescriptor()));
            FieldData manager = usedField(check, themeLicense.getDeclaredClassName());
            FieldData requestPath = usedField(license, "java.lang.String", request);
            return new JSONObject().put("check", check.getDescriptor())
                    .put("license", license.getDescriptor()).put("entry", entry.getDescriptor())
                    .put("licenseCaller", licenseCaller.getDescriptor())
                    .put("base", base.getDescriptor()).put("mixed", mixed.getDescriptor())
                    .put("selections", selections.getDescriptor())
                    .put("manager", manager.getDescriptor()).put("requestPath", requestPath.getDescriptor());
        }
    }

    private static MethodData one(DexKitBridge bridge, String role, MethodMatcher matcher)
            throws IOException {
        MethodDataList matches = bridge.findMethod(new FindMethod().matcher(matcher));
        if (matches.size() != 1) {
            throw new IOException("DexKit mix purchase " + role + " matched " + matches.size() + " methods");
        }
        return matches.get(0);
    }

    private static FieldData usedField(MethodData method, String type) throws IOException {
        return usedField(method, type, null);
    }

    private static FieldData usedField(MethodData method, String type, String owner) throws IOException {
        FieldData result = null;
        for (UsingFieldData use : method.getUsingFields()) {
            FieldData field = use.getField();
            if (Modifier.isStatic(field.getModifiers()) || !type.equals(field.getTypeName())
                    || (owner != null && !owner.equals(field.getDeclaredClassName()))) continue;
            if (result != null && !result.equals(field)) throw new IOException("Ambiguous mix purchase field");
            result = field;
        }
        if (result == null) throw new IOException("Mix purchase field not found");
        return result;
    }

    private static Method method(JSONObject json, String key, ClassLoader loader) throws Exception {
        Method result = new DexMethod(json.getString(key)).getMethodInstance(loader);
        result.setAccessible(true);
        return result;
    }

    private static Targets load(JSONObject json, ClassLoader loader, boolean cacheHit) throws Exception {
        Method check = method(json, "check", loader), license = method(json, "license", loader);
        Method entry = method(json, "entry", loader), licenseCaller = method(json, "licenseCaller", loader);
        Method base = method(json, "base", loader), mixed = method(json, "mixed", loader);
        Method selections = method(json, "selections", loader);
        Field manager = new DexField(json.getString("manager")).getFieldInstance(loader);
        Field requestPath = new DexField(json.getString("requestPath")).getFieldInstance(loader);
        Class<?>[] parameters = license.getParameterTypes();
        Class<?>[] entryParameters = entry.getParameterTypes();
        if (Modifier.isStatic(check.getModifiers()) || check.getReturnType() != boolean.class
                || check.getParameterCount() != 1 || Modifier.isStatic(license.getModifiers())
                || !LICENSE_MANAGER.equals(license.getDeclaringClass().getName())
                || license.getReturnType() != boolean.class || parameters.length != 3
                || parameters[1] != byte[].class || parameters[2] != boolean.class
                || entry.getReturnType() != int.class || entryParameters.length != 3
                || Modifier.isStatic(entry.getModifiers())
                || entry.getDeclaringClass() != check.getDeclaringClass()
                || entryParameters[0] != check.getParameterTypes()[0] || entryParameters[2] != boolean.class
                || licenseCaller.getReturnType() != boolean.class || licenseCaller.getParameterCount() != 1
                || Modifier.isStatic(licenseCaller.getModifiers())
                || licenseCaller.getDeclaringClass() != license.getDeclaringClass()
                || licenseCaller.getParameterTypes()[0] != parameters[0]
                || Modifier.isStatic(manager.getModifiers()) || manager.getDeclaringClass() != check.getDeclaringClass()
                || !license.getDeclaringClass().isAssignableFrom(manager.getType())
                || Modifier.isStatic(requestPath.getModifiers()) || requestPath.getType() != String.class
                || requestPath.getDeclaringClass() != parameters[0]) {
            throw new IOException("Unexpected mix purchase target signatures");
        }
        for (Method getter : new Method[]{base, mixed, selections}) {
            if (getter.getDeclaringClass() != check.getParameterTypes()[0]
                    || Modifier.isStatic(getter.getModifiers()) || getter.getParameterCount() != 0) {
                throw new IOException("Unexpected native mix getter");
            }
        }
        if (!THEME_DATA.equals(base.getReturnType().getName()) || mixed.getReturnType() != List.class
                || selections.getReturnType() != Map.class) throw new IOException("Unexpected native mix types");
        Method path = base.getReturnType().getDeclaredMethod("getPath");
        if (path.getReturnType() != String.class || Modifier.isStatic(path.getModifiers())) {
            throw new IOException("Unexpected ThemeData path accessor");
        }
        path.setAccessible(true);
        manager.setAccessible(true);
        requestPath.setAccessible(true);
        return new Targets(check, license, entry, licenseCaller, base, mixed, selections, path,
                manager, requestPath, cacheHit);
    }

    static final class Targets {
        final Method check, license, entry, licenseCaller, base, mixed, selections, path;
        final Field manager, requestPath;
        final boolean cacheHit;

        Targets(Method check, Method license, Method entry, Method licenseCaller, Method base,
                Method mixed, Method selections, Method path, Field manager, Field requestPath,
                boolean cacheHit) {
            this.check = check;
            this.license = license;
            this.entry = entry;
            this.licenseCaller = licenseCaller;
            this.base = base;
            this.mixed = mixed;
            this.selections = selections;
            this.path = path;
            this.manager = manager;
            this.requestPath = requestPath;
            this.cacheHit = cacheHit;
        }
    }
}
