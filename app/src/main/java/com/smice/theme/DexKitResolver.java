package com.smice.theme;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.SystemClock;

import org.json.JSONObject;
import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

final class DexKitResolver {
    static final String TARGET_PACKAGE = "com.meizu.customizecenter";
    static final String[] ROLES = {
            "schedule", "wake", "expire", "startup", "is_trial", "restore",
            "restore_dispatch", "trial_service", "restore_service",
            "font_schedule", "font_wake", "font_expire", "font_startup", "font_is_trial",
            "font_restore", "font_restore_dispatch", "font_trial_service", "font_restore_service"
    };

    private static final String PREFS_NAME = "theme_unlimited_dexkit";
    private static final int RULE_VERSION = 2;

    private DexKitResolver() {}

    static Result resolve(Context context, boolean force) throws Exception {
        Context storage = context.createDeviceProtectedStorageContext();
        SharedPreferences preferences = storage.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        PackageInfo info = context.getPackageManager().getPackageInfo(TARGET_PACKAGE, 0);
        long versionCode = Build.VERSION.SDK_INT >= 28
                ? info.getLongVersionCode() : info.versionCode;
        String cachedJson = preferences.getString("targets", "");
        boolean cacheHit = !force
                && versionCode == preferences.getLong("target_version_code", -1)
                && RULE_VERSION == preferences.getInt("rule_version", -1)
                && !cachedJson.isEmpty();

        LinkedHashMap<String, String> targets = null;
        if (cacheHit) {
            try {
                targets = fromJson(cachedJson);
                validate(targets);
            } catch (Exception ignored) {
                cacheHit = false;
            }
        }

        long scanMs = preferences.getLong("scan_ms", 0);
        long resolvedAt = preferences.getLong("resolved_at", 0);
        if (!cacheHit) {
            long started = SystemClock.elapsedRealtime();
            targets = scan(info.applicationInfo.sourceDir);
            scanMs = SystemClock.elapsedRealtime() - started;
            resolvedAt = System.currentTimeMillis();
            String json = toJson(targets).toString();
            if (!preferences.edit()
                    .putLong("target_version_code", versionCode)
                    .putString("target_version_name", info.versionName)
                    .putInt("rule_version", RULE_VERSION)
                    .putString("targets", json)
                    .putLong("scan_ms", scanMs)
                    .putLong("resolved_at", resolvedAt)
                    .commit()) {
                throw new IOException("Could not save DexKit target cache");
            }
        }
        return new Result(targets, cacheHit, versionCode, info.versionName, scanMs, resolvedAt);
    }

    private static LinkedHashMap<String, String> scan(String apkPath) throws Exception {
        LinkedHashMap<String, String> targets = new LinkedHashMap<>();
        try (DexKitBridge bridge = DexKitBridge.create(apkPath)) {
            bridge.setThreadNum(2);

            MethodData scheduleHelper = findOne(bridge, "schedule helper",
                    new MethodMatcher()
                            .returnType("void")
                            .paramTypes("long", "java.lang.String")
                            .usingEqStrings(
                                    "android.content.res.flymetheme.FlymeThemeManager",
                                    "startWakeUpTrialService"));
            String managerClass = scheduleHelper.getDeclaredClassName();

            MethodData schedule = findOne(bridge, "schedule",
                    managerMethod(managerClass, "void", "java.lang.String")
                            .usingEqStrings("package_name", "start_trial_time",
                                    "stop_trial_now", "show_pay_notification_after_stop_trial")
                            .addInvoke(scheduleHelper.getDescriptor()));
            MethodData wake = findOne(bridge, "wake",
                    managerMethod(managerClass, "void", "android.content.Context",
                            "java.lang.String", "long")
                            .usingEqStrings("checkTrialTheme_interval restoreSystemTheme",
                                    "checkTrialTheme_interval: isInAutoRestoreLastInterval"));
            MethodData expire = findOne(bridge, "expire",
                    managerMethod(managerClass, "void")
                            .usingEqStrings("operateThemeTrialFinish"));
            MethodData startup = findOne(bridge, "startup",
                    managerMethod(managerClass, "void")
                            .usingEqStrings("checkTrialThemeWhenAppStart_interval:"));
            MethodData restoreDispatch = findOne(bridge, "restore dispatch",
                    managerMethod(managerClass, "void", "boolean", "boolean")
                            .usingEqStrings("startThemeRestoreService",
                                    "is_go_to_pay_theme", "is_restore_last_key"));

            MethodData isTrial = singleInvoked(expire, "trial predicate", candidate ->
                    managerClass.equals(candidate.getDeclaredClassName())
                            && "boolean".equals(candidate.getReturnTypeName())
                            && candidate.getParamCount() == 0
                            && !Modifier.isStatic(candidate.getModifiers()));

            Set<String> startupInvokes = new HashSet<>();
            for (MethodData method : startup.getInvokes()) {
                startupInvokes.add(method.getDescriptor());
            }
            MethodData restore = singleInvoked(expire, "direct restore", candidate ->
                    managerClass.equals(candidate.getDeclaredClassName())
                            && "void".equals(candidate.getReturnTypeName())
                            && candidate.getParamCount() == 0
                            && startupInvokes.contains(candidate.getDescriptor()));

            MethodData trialSetup = findOne(bridge, "trial service",
                    serviceSetupMatcher("package_name", "start_trial_time",
                            "stop_trial_now", "show_pay_notification_after_stop_trial"));
            MethodData restoreSetup = findOne(bridge, "restore service",
                    serviceSetupMatcher("is_go_to_pay_theme", "is_restore_last_key"));
            MethodData trialService = findServiceEntry(bridge, trialSetup.getDeclaredClassName());
            MethodData restoreService = findServiceEntry(bridge, restoreSetup.getDeclaredClassName());

            targets.put("schedule", schedule.getDescriptor());
            targets.put("wake", wake.getDescriptor());
            targets.put("expire", expire.getDescriptor());
            targets.put("startup", startup.getDescriptor());
            targets.put("is_trial", isTrial.getDescriptor());
            targets.put("restore", restore.getDescriptor());
            targets.put("restore_dispatch", restoreDispatch.getDescriptor());
            targets.put("trial_service", trialService.getDescriptor());
            targets.put("restore_service", restoreService.getDescriptor());

            MethodData fontHelper = findOne(bridge, "font watchdog helper",
                    new MethodMatcher().returnType("void").paramTypes("long", "java.lang.String")
                            .usingEqStrings("android.content.res.flymetheme.FlymeThemeManager",
                                    "startFontWakeUpTrialService"));
            String fontManager = fontHelper.getDeclaredClassName();
            MethodData fontSchedule = findOne(bridge, "font schedule",
                    managerMethod(fontManager, "void", "java.lang.String")
                            .usingEqStrings("start_trial_time", "stop_trial_now",
                                    "show_pay_notification_after_stop_trial")
                            .addInvoke(fontHelper.getDescriptor()));
            MethodData fontWake = findOne(bridge, "font wake",
                    managerMethod(fontManager, "void", "android.content.Context", "java.lang.String", "long")
                            .usingEqStrings("checkTrialFont:!isUsingTrialFont()"));
            MethodData fontStartup = findOne(bridge, "font startup",
                    managerMethod(fontManager, "void")
                            .usingStrings("checkTrialFontWhenAppStart_interval:"));
            MethodData fontIsTrial = singleInvoked(fontWake, "font trial predicate", candidate ->
                    fontManager.equals(candidate.getDeclaredClassName())
                            && "boolean".equals(candidate.getReturnTypeName())
                            && candidate.getParamCount() == 0
                            && !Modifier.isStatic(candidate.getModifiers()));
            MethodData fontRestore = singleInvoked(fontStartup, "font direct restore", candidate ->
                    fontManager.equals(candidate.getDeclaredClassName())
                            && "void".equals(candidate.getReturnTypeName())
                            && candidate.getParamCount() == 0);
            MethodData fontRestoreDispatch = findOne(bridge, "font restore dispatch",
                    managerMethod(fontManager, "void", "boolean", "boolean")
                            .usingEqStrings("startFontRestoreService", "is_go_to_pay_font", "is_restore_last_key"));
            // The font identity key is a mutable static field, not a const-string in DEX.
            // Match the shared setup keys, excluding the already resolved theme service.
            MethodDataList trialSetups = bridge.findMethod(new FindMethod().matcher(
                    serviceSetupMatcher("start_trial_time", "stop_trial_now",
                            "show_pay_notification_after_stop_trial")));
            MethodData fontTrialSetup = null;
            for (MethodData candidate : trialSetups) {
                if (candidate.getDeclaredClassName().equals(trialSetup.getDeclaredClassName())) continue;
                if (fontTrialSetup != null) throw new IOException("Ambiguous font trial service setup");
                fontTrialSetup = candidate;
            }
            if (fontTrialSetup == null) throw new IOException("Font trial service setup not found");
            MethodData fontTrialService = findServiceEntry(bridge, fontTrialSetup.getDeclaredClassName());
            MethodData fontExpire = singleInvoked(fontWake, "font expiration", candidate ->
                    fontManager.equals(candidate.getDeclaredClassName())
                            && "void".equals(candidate.getReturnTypeName())
                            && candidate.getParamCount() == 0
                            && candidate.getInvokes().stream().anyMatch(invoked ->
                                    fontIsTrial.getDescriptor().equals(invoked.getDescriptor())));
            MethodData fontRestoreSetup = findOne(bridge, "font restore service setup",
                    serviceSetupMatcher("is_go_to_pay_font", "is_restore_last_key"));
            targets.put("font_schedule", fontSchedule.getDescriptor());
            targets.put("font_wake", fontWake.getDescriptor());
            targets.put("font_expire", fontExpire.getDescriptor());
            targets.put("font_startup", fontStartup.getDescriptor());
            targets.put("font_is_trial", fontIsTrial.getDescriptor());
            targets.put("font_restore", fontRestore.getDescriptor());
            targets.put("font_restore_dispatch", fontRestoreDispatch.getDescriptor());
            targets.put("font_trial_service", fontTrialService.getDescriptor());
            targets.put("font_restore_service", findServiceEntry(bridge,
                    fontRestoreSetup.getDeclaredClassName()).getDescriptor());
        }
        validate(targets);
        return targets;
    }

    private static MethodMatcher managerMethod(String managerClass, String returnType,
                                               String... parameterTypes) {
        return new MethodMatcher()
                .declaredClass(managerClass)
                .returnType(returnType)
                .paramTypes(parameterTypes);
    }

    private static MethodMatcher serviceSetupMatcher(String... strings) {
        return new MethodMatcher()
                .declaredClass(new ClassMatcher().superClass("android.app.Service"))
                .returnType("void")
                .paramTypes("android.content.Intent")
                .usingEqStrings(strings);
    }

    private static MethodData findServiceEntry(DexKitBridge bridge, String serviceClass)
            throws Exception {
        return findOne(bridge, serviceClass + " entry",
                new MethodMatcher()
                        .declaredClass(serviceClass)
                        .name("onStartCommand")
                        .returnType("int")
                        .paramTypes("android.content.Intent", "int", "int"));
    }

    private static MethodData findOne(DexKitBridge bridge, String role, MethodMatcher matcher)
            throws Exception {
        MethodDataList result = bridge.findMethod(new FindMethod().matcher(matcher));
        if (result.size() != 1) {
            throw new IOException("DexKit " + role + " matched " + result.size() + " methods");
        }
        return result.get(0);
    }

    private interface MethodPredicate {
        boolean test(MethodData method);
    }

    private static MethodData singleInvoked(MethodData caller, String role,
                                            MethodPredicate predicate) throws Exception {
        MethodData match = null;
        for (MethodData candidate : caller.getInvokes()) {
            if (!predicate.test(candidate)) {
                continue;
            }
            if (match != null && !match.equals(candidate)) {
                throw new IOException("DexKit " + role + " is ambiguous");
            }
            match = candidate;
        }
        if (match == null) {
            throw new IOException("DexKit " + role + " was not found");
        }
        return match;
    }

    private static void validate(Map<String, String> targets) throws Exception {
        Set<String> expected = new HashSet<>(Arrays.asList(ROLES));
        Set<String> descriptors = new HashSet<>();
        if (!targets.keySet().equals(expected)) {
            throw new IOException("Incomplete DexKit target set: " + targets.keySet());
        }
        for (String role : ROLES) {
            String descriptor = targets.get(role);
            if (descriptor == null || !descriptor.startsWith("L")
                    || !descriptor.contains(";->") || !descriptor.contains("(")
                    || !descriptors.add(descriptor)) {
                throw new IOException("Invalid DexKit descriptor for " + role);
            }
        }
    }

    private static JSONObject toJson(Map<String, String> targets) throws Exception {
        JSONObject object = new JSONObject();
        for (String role : ROLES) {
            object.put(role, targets.get(role));
        }
        return object;
    }

    private static LinkedHashMap<String, String> fromJson(String json) throws Exception {
        JSONObject object = new JSONObject(json);
        LinkedHashMap<String, String> targets = new LinkedHashMap<>();
        for (String role : ROLES) {
            targets.put(role, object.getString(role));
        }
        return targets;
    }

    static void reportHooks(Context context, int count, String status) {
        context.createDeviceProtectedStorageContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt("hooks_installed", count)
                .putInt("hooked_pid", android.os.Process.myPid())
                .putString("hook_status", status)
                .apply();
    }

    static final class Result {
        final LinkedHashMap<String, String> targets;
        final boolean cacheHit;
        final long versionCode;
        final String versionName;
        final long scanMs;
        final long resolvedAt;

        Result(LinkedHashMap<String, String> targets, boolean cacheHit, long versionCode,
               String versionName, long scanMs, long resolvedAt) {
            this.targets = targets;
            this.cacheHit = cacheHit;
            this.versionCode = versionCode;
            this.versionName = versionName == null ? "" : versionName;
            this.scanMs = scanMs;
            this.resolvedAt = resolvedAt;
        }

        String targetsJson() throws Exception {
            return toJson(targets).toString(2);
        }
    }
}
