package com.smice.flymemod;

import android.content.Context;
import android.database.Cursor;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/** Browser-owned telemetry only: no WebView, sockets, navigation or history database hooks. */
final class BrowserPrivacyHooks {
    private static final String APP = "com.android.browser.Browser";
    private static final String EVENTS = "com.android.browser.util.EventAgentUtils";
    private static final String BRO = "com.android.browser.util.BroEventAgentUtils";
    private static final String STATS = "com.meizu.statsapp.v3.UsageStatsProxy3";
    private final BiConsumer<String, Throwable> log;
    private volatile boolean enabled;
    private boolean initialized;

    BrowserPrivacyHooks(BiConsumer<String, Throwable> log) { this.log = log; }

    void install(ClassLoader loader, SignalHooks.Installer installer) throws ReflectiveOperationException {
        Class<?> app = Class.forName(APP, false, loader);
        app.getDeclaredMethod("attachBaseContext", Context.class);
        app.getDeclaredMethod("onCreate");
        installer.hook(APP, "attachBaseContext", chain -> {
            initialize((Context) chain.getArg(0));
            return chain.proceed();
        }, Context.class);
        installer.hook(APP, "onCreate", chain -> {
            initialize((Context) chain.getThisObject());
            return chain.proceed();
        });

        // Stop both ordinary and realtime events before the SDK queues them.
        skip(loader, installer, EVENTS, "h", String.class, String.class, Map.class);
        skip(loader, installer, EVENTS, "onActionRealtime", String.class, Map.class);
        skip(loader, installer, EVENTS, "onPageStart", String.class);
        skip(loader, installer, EVENTS, "onPageStop", String.class);
        // Independent encrypted channel: suppress new cache entries and old-cache uploads.
        skip(loader, installer, BRO, "report", String.class, List.class);
        skip(loader, installer, BRO, "upload");
        skip(loader, installer, BRO, "c", String.class, String.class);
        skip(loader, installer, "com.android.browser.data.net.UploadArticleViewTimeToCPRequest",
                "setData", String.class, String.class, int.class, String.class);

        for (String method : new String[]{"onEvent", "onEventNeartime", "onEventRealtime"}) {
            skip(loader, installer, STATS, method, String.class, String.class, Map.class);
        }
        skip(loader, installer, STATS, "onPageStart", String.class);
        skip(loader, installer, STATS, "onPageStop", String.class);
        skip(loader, installer, STATS, "onPageStop", String.class, Map.class);

        // Keep the proxy initialized (getInstance otherwise throws). Block concrete
        // emitters instead, including offline handoff to the system data service.
        // No cache deletion: disabling the switch restores native behavior.
        for (String emitter : new String[]{
                "com.meizu.statsapp.v3.lib.plugin.emitter.local.phone.a",
                "com.meizu.statsapp.v3.lib.plugin.emitter.remote.V3OfflineEmitter"}) {
            for (String method : new String[]{"init", "flush"}) skip(loader, installer, emitter, method);
            for (String method : new String[]{"add", "addNeartime", "addRealtime"}) {
                try {
                    Class<?> payload = Class.forName("com.meizu.statsapp.v3.lib.plugin.payload.TrackerPayload", false, loader);
                    skip(loader, installer, emitter, method, payload);
                } catch (ClassNotFoundException | LinkageError error) {
                    log.accept("Cannot resolve browser statistics payload", error);
                }
            }
        }
        // The remote emitter constructor registers a reconnect listener before
        // init(); reconnect can flush cached events independently of flush().
        skip(loader, installer, "com.meizu.statsapp.v3.lib.plugin.emitter.remote.V3OfflineEmitter",
                "a", List.class, List.class);
        skip(loader, installer, "com.meizu.statsapp.v3.lib.plugin.emitter.remote.V3OfflineEmitter",
                "b", boolean.class);
    }

    private void skip(ClassLoader loader, SignalHooks.Installer installer, String type, String method,
                      Class<?>... parameters) {
        try {
            // Independent preflight: one changed SDK method must not disable the
            // other reporting channels. Registration errors are logged by XposedInit.
            Class<?> target = Class.forName(type, false, loader);
            if (target.getDeclaredMethod(method, parameters).getReturnType() != void.class) {
                throw new NoSuchMethodException(type + "#" + method + " is not void");
            }
            installer.hook(type, method, chain -> enabled ? null : chain.proceed(), parameters);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            log.accept("Cannot resolve browser privacy target " + type + "#" + method, error);
        }
    }

    private synchronized void initialize(Context context) {
        if (initialized) return;
        try (Cursor cursor = context.getContentResolver().query(ModuleSettings.URI, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(ModuleSettings.BROWSER_BLOCK_SENSITIVE_UPLOAD);
                enabled = column >= 0 && cursor.getInt(column) != 0;
            }
        } catch (RuntimeException error) {
            log.accept("Cannot read browser privacy preference; preserving native behavior", error);
        }
        initialized = true;
    }
}
