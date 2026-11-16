package com.smice.theme;

import android.app.Application;
import android.app.Service;
import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Handler;
import android.util.Log;

import org.luckypray.dexkit.wrap.DexMethod;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

public final class CustomizeCenterThemeUnlimited extends XposedModule {
    private static final String TAG = "CCThemeUnlimited";

    private final AtomicBoolean hooksInstalled = new AtomicBoolean();
    private final Set<String> loggedBlocks = ConcurrentHashMap.newKeySet();
    private Method isTrialMethod;

    @Override
    @SuppressLint({"BlockedPrivateApi", "DiscouragedPrivateApi"})
    public void onPackageLoaded(XposedModuleInterface.PackageLoadedParam param) {
        if (!DexKitResolver.TARGET_PACKAGE.equals(param.getPackageName())
                || !hooksInstalled.compareAndSet(false, true)) {
            return;
        }
        try {
            Method attach = Application.class.getDeclaredMethod("attach", Context.class);
            attach.setAccessible(true);
            hook(attach).intercept(chain -> {
                Context context = (Context) chain.getArg(0);
                if (DexKitResolver.TARGET_PACKAGE.equals(context.getPackageName())) {
                    try {
                        install(context, context.getClassLoader());
                    } catch (Throwable throwable) {
                        error("Unable to resolve/install DexKit targets", throwable);
                        DexKitResolver.reportHooks(context, 0, throwable.toString());
                    }
                }
                return chain.proceed();
            });
        } catch (Throwable throwable) {
            error("Unable to initialize hooks", throwable);
        }
    }

    private void install(Context context, ClassLoader classLoader) throws Exception {
        DexKitLoader.ensureLoaded(getModuleApplicationInfo());
        DexKitResolver.Result result = DexKitResolver.resolve(context, false);
        Map<String, Method> methods;
        try {
            methods = loadMethods(result.targets, classLoader);
        } catch (ReflectiveOperationException exception) {
            result = DexKitResolver.resolve(context, true);
            methods = loadMethods(result.targets, classLoader);
        }

        isTrialMethod = methods.get("is_trial");
        suppressAlways(methods.get("schedule"));
        suppressAlways(methods.get("wake"));
        suppressAlways(methods.get("expire"));
        suppressAlways(methods.get("startup"));
        suppressWhenTrial(methods.get("restore"), isTrialMethod);
        suppressWhenTrial(methods.get("restore_dispatch"), isTrialMethod);
        suppressServiceStart(methods.get("trial_service"), null);
        suppressServiceStart(methods.get("restore_service"), isTrialMethod);

        Method fontIsTrial = methods.get("font_is_trial");
        suppressAlways(methods.get("font_schedule"));
        suppressAlways(methods.get("font_wake"));
        suppressAlways(methods.get("font_expire"));
        // Unlike theme startup, font startup also checks ordinary fonts: guard it.
        suppressWhenTrial(methods.get("font_startup"), fontIsTrial);
        suppressWhenTrial(methods.get("font_restore"), fontIsTrial);
        suppressWhenTrial(methods.get("font_restore_dispatch"), fontIsTrial);
        suppressServiceStart(methods.get("font_trial_service"), null);
        suppressServiceStart(methods.get("font_restore_service"), fontIsTrial);

        int mixHooks = 0;
        String mixStatus;
        try {
            boolean mixCacheHit = new ThemeTrialMixHooks(this, this::info, this::error)
                    .install(context, classLoader);
            mixHooks = ThemeTrialMixHooks.HOOK_COUNT;
            mixStatus = "mix DexKit cache=" + mixCacheHit;
        } catch (Throwable throwable) {
            error("Mix hooks unavailable; keeping theme/font trial hooks", throwable);
            mixStatus = "mix unavailable: " + throwable.getClass().getSimpleName();
        }
        int purchaseHooks = 0;
        String purchaseStatus;
        try {
            boolean purchaseCacheHit = new ThemeMixPurchaseHooks(this, this::info, this::error)
                    .install(context, classLoader);
            purchaseHooks = ThemeMixPurchaseHooks.HOOK_COUNT;
            purchaseStatus = "mix purchase DexKit cache=" + purchaseCacheHit;
        } catch (Throwable throwable) {
            error("Mix purchase hooks unavailable; keeping all previously installed hooks", throwable);
            purchaseStatus = "mix purchase unavailable: " + throwable.getClass().getSimpleName();
        }
        int hookCount = 16 + mixHooks + purchaseHooks;
        String status = "Installed " + hookCount + " hooks (theme=8, font=8, mix=" + mixHooks
                + ", mixPurchase=" + purchaseHooks + "); DexKit cache=" + result.cacheHit + "; " + mixStatus
                + "; " + purchaseStatus
                + "; target versionCode=" + result.versionCode;
        info(status);
        for (Map.Entry<String, Method> entry : methods.entrySet()) {
            info(entry.getKey() + " -> " + entry.getValue());
        }
        DexKitResolver.reportHooks(context, hookCount, status);
    }

    private Map<String, Method> loadMethods(Map<String, String> targets,
                                            ClassLoader classLoader)
            throws ReflectiveOperationException {
        LinkedHashMap<String, Method> methods = new LinkedHashMap<>();
        for (String role : DexKitResolver.ROLES) {
            Method method = new DexMethod(targets.get(role)).getMethodInstance(classLoader);
            method.setAccessible(true);
            methods.put(role, method);
        }
        return methods;
    }

    private void suppressAlways(Method method) {
        hook(method).intercept(chain -> {
            logBlocked(method);
            return null;
        });
    }

    private void suppressWhenTrial(Method method, Method trialPredicate) {
        hook(method).intercept(chain -> {
            if (isCurrentTrial(chain.getThisObject(), trialPredicate)) {
                logBlocked(method);
                return null;
            }
            return chain.proceed();
        });
    }

    private void suppressServiceStart(Method method, Method trialPredicate) {
        hook(method).intercept(chain -> {
            Service service = (Service) chain.getThisObject();
            if (trialPredicate != null
                    && !isCurrentTrial(findManager(service, method, trialPredicate), trialPredicate)) {
                return chain.proceed();
            }
            for (Field field : method.getDeclaringClass().getDeclaredFields()) {
                if (Handler.class.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    Handler handler = (Handler) field.get(service);
                    if (handler != null) {
                        handler.removeCallbacksAndMessages(null);
                    }
                }
            }
            service.stopForeground(Service.STOP_FOREGROUND_REMOVE);
            service.stopSelf((Integer) chain.getArg(2));
            logBlocked(method);
            return Service.START_NOT_STICKY;
        });
    }

    private Object findManager(Service service, Method serviceMethod, Method trialPredicate) throws IllegalAccessException {
        for (Field field : serviceMethod.getDeclaringClass().getDeclaredFields()) {
            if (field.getType() == trialPredicate.getDeclaringClass()) {
                field.setAccessible(true);
                return field.get(service);
            }
        }
        return null;
    }

    private boolean isCurrentTrial(Object manager, Method trialPredicate) {
        if (manager == null || trialPredicate == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(trialPredicate.invoke(manager));
        } catch (Throwable throwable) {
            error("Could not query trial state; preserving original behavior", throwable);
            return false;
        }
    }

    private void logBlocked(Method method) {
        if (loggedBlocks.add(method.toString())) {
            info("Suppressed " + method);
        }
    }

    private void info(String message) {
        log(Log.INFO, TAG, message);
        Log.i(TAG, message);
    }

    private void error(String message, Throwable throwable) {
        log(Log.ERROR, TAG, message, throwable);
        Log.e(TAG, message, throwable);
    }
}
