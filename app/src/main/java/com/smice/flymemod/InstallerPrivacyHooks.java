package com.smice.flymemod;

import android.app.Application;
import android.content.Context;
import android.database.Cursor;
import android.os.Bundle;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.function.BiConsumer;

/** Flyme 12.7 installer business checks only; never hooks PackageManager or networking globally. */
final class InstallerPrivacyHooks {
    private static final String ACTIVITY = "com.android.packageinstaller.FlymePackageInstallerActivity";
    private static final String APP = "com.android.packageinstaller.FlymePackageInstallerApplication";
    private static final String STORE = "com.meizu.flyme.openidsdk.com.meizu.mzstore.";
    private static final String EVENTS = "com.meizu.flyme.openidsdk.com.meizu.safe.security.utils.UserEventUploader";
    private final BiConsumer<String, Throwable> log;
    private volatile boolean enabled;
    private boolean initialized;
    private boolean readErrorLogged;

    InstallerPrivacyHooks(BiConsumer<String, Throwable> log) { this.log = log; }

    void install(ClassLoader loader, SignalHooks.Installer installer) throws ReflectiveOperationException {
        Class<?> activity = Class.forName(ACTIVITY, false, loader);
        Class<?> app = Class.forName(APP, false, loader);
        Class<?> info = Class.forName(STORE + "MzStoreAppInfo", false, loader);
        Class<?> events = Class.forName(EVENTS, false, loader);
        Class<?> disposal = Class.forName(STORE + "MzDisposal", false, loader);
        Field storeInfo = field(activity, "mzStoreAppInfo");
        Field listener = field(activity, "queryPackageInfoListener");
        Method queryDone = method(listener.getType(), "onDone", org.json.JSONObject.class);
        Method scanDone = method(activity, "onScanFinish");
        Field scanSafe = field(activity, "mIsVirusCheckResultSafe");
        Field icp = field(info, "icpStatus");
        Field confirm = field(info, "showConfirm");
        Field needConfirm = field(info, "needToConfirm");
        Field querySuccess = field(info, "querySuccess");
        Field isDisposal = field(info, "isDisposalApp");
        Field isBlack = field(info, "isBlackApp");
        Field activityBlack = field(activity, "isBlackApp");

        // Preflight every target before registering anything. An unsupported ROM
        // must not lose the request without receiving its completion callback.
        method(app, "attachBaseContext", Context.class);
        method(activity, "onCreate", Bundle.class);
        method(activity, "getApkInfoFromMzAppCenter", File.class);
        method(activity, "startSafeCheckService", File.class);
        method(activity, "onQueryPkgInfoFinish");
        method(activity, "fetchAppDisposal");
        method(activity, "remoteUpdateAppDisposal");
        method(activity, "reportAppData", int.class);
        method(disposal, "reportAppData", String.class, String.class, String.class, int.class);
        method(events, "init", Application.class);
        method(events, "initBaseParamMap", Context.class, String.class, String.class, String.class, String.class);
        method(events, "onEvent", String.class, String.class, Map.class);
        method(events, "onPageStart", String.class);
        method(events, "onPageStop", String.class);
        method(events, "uploadStartUpEvent", Context.class, String.class, boolean.class);

        installer.hook(APP, "attachBaseContext", chain -> {
            // Read before Application.onCreate or any statistics SDK initialization.
            initialize((Context) chain.getArg(0));
            return chain.proceed();
        }, Context.class);
        installer.hook(ACTIVITY, "onCreate", chain -> {
            // Late-attachment fallback. Keep one process-wide snapshot so a
            // concurrent install cannot change policy halfway through a callback.
            initialize((Context) chain.getThisObject());
            return chain.proceed();
        }, Bundle.class);
        installer.hook(ACTIVITY, "getApkInfoFromMzAppCenter", chain -> {
            if (!enabled) return chain.proceed();
            // Do not start the worker that hashes the APK/collects OAID and sends
            // queryPackageInfoFromMzStoreV2. Use its native no-network callback.
            queryDone.invoke(listener.get(chain.getThisObject()), new Object[]{null});
            return null;
        }, File.class);
        installer.hook(ACTIVITY, "startSafeCheckService", chain -> {
            if (!enabled) return chain.proceed();
            // No DetectingService bind, APK-path IPC, worker or timeout thread.
            // Both this path and the native query callback converge through the
            // original afterScanAction gate, regardless of callback order.
            Object self = chain.getThisObject();
            scanSafe.setBoolean(self, true);
            scanDone.invoke(self);
            return null;
        }, File.class);
        installer.hook(ACTIVITY, "onQueryPkgInfoFinish", chain -> {
            if (enabled) {
                Object self = chain.getThisObject();
                Object state = storeInfo.get(self);
                // Neutral UI state, not a fabricated successful server response.
                // ICP=true here suppresses the otherwise permanent "unknown"
                // filing panel; querySuccess stays false and no store app exists.
                querySuccess.setBoolean(state, false);
                icp.setBoolean(state, true);
                confirm.setBoolean(state, false);
                needConfirm.setBoolean(state, false);
                isDisposal.setBoolean(state, false);
                isBlack.setBoolean(state, false);
                activityBlack.setBoolean(self, false);
            }
            return chain.proceed();
        });
        installer.hook(ACTIVITY, "fetchAppDisposal", chain -> enabled ? 0 : chain.proceed());
        skip(installer, ACTIVITY, "remoteUpdateAppDisposal");
        skip(installer, ACTIVITY, "reportAppData", int.class);
        skip(installer, STORE + "MzDisposal", "reportAppData", String.class, String.class, String.class, int.class);
        // Block before SDK init/identifier collection as well as event submission.
        // The scope is this installer's bundled SDK, never other apps' analytics.
        skip(installer, EVENTS, "init", Application.class);
        skip(installer, EVENTS, "initBaseParamMap", Context.class, String.class, String.class, String.class, String.class);
        skip(installer, EVENTS, "onEvent", String.class, String.class, Map.class);
        skip(installer, EVENTS, "onPageStart", String.class);
        skip(installer, EVENTS, "onPageStop", String.class);
        skip(installer, EVENTS, "uploadStartUpEvent", Context.class, String.class, boolean.class);
    }

    private void skip(SignalHooks.Installer installer, String type, String name, Class<?>... parameters) {
        installer.hook(type, name, chain -> enabled ? null : chain.proceed(), parameters);
    }

    private synchronized void initialize(Context context) {
        if (initialized) return;
        enabled = read(context);
        initialized = true;
    }

    private boolean read(Context context) {
        try (Cursor cursor = context.getContentResolver().query(ModuleSettings.URI, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(ModuleSettings.INSTALLER_DISABLE_APP_CHECK);
                return column >= 0 && cursor.getInt(column) != 0;
            }
        } catch (RuntimeException error) {
            if (!readErrorLogged) {
                readErrorLogged = true;
                log.accept("Cannot read installer app-check preference; preserving native behavior", error);
            }
        }
        return false;
    }

    private static Field field(Class<?> type, String name) throws ReflectiveOperationException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static Method method(Class<?> type, String name, Class<?>... parameters) throws ReflectiveOperationException {
        Method method = type.getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        return method;
    }
}
