package com.smice.theme;

import android.content.Context;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import io.github.libxposed.api.XposedInterface;

final class ThemeMixPurchaseHooks {
    static final int HOOK_COUNT = 2;
    private final XposedInterface module;
    private final Consumer<String> info;
    private final BiConsumer<String, Throwable> error;
    private final ThreadLocal<Scope> scope = new ThreadLocal<>();
    private final AtomicBoolean active = new AtomicBoolean();
    private final AtomicBoolean changedLogged = new AtomicBoolean();
    private final AtomicBoolean errorLogged = new AtomicBoolean();

    ThemeMixPurchaseHooks(XposedInterface module, Consumer<String> info,
                          BiConsumer<String, Throwable> error) {
        this.module = module;
        this.info = info;
        this.error = error;
    }

    boolean install(Context context, ClassLoader loader) throws Exception {
        ThemeMixPurchaseResolver.Targets targets = ThemeMixPurchaseResolver.resolve(context, loader);
        // These direct callers may inline the two narrow hook targets.
        if (!module.deoptimize(targets.entry) || !module.deoptimize(targets.licenseCaller)) {
            throw new IllegalStateException("Could not deoptimize the mix purchase check callers");
        }
        List<XposedInterface.HookHandle> installed = new ArrayList<>();
        try {
            installed.add(module.hook(targets.license).intercept(chain -> {
                if (!active.get()) return chain.proceed();
                Scope current = scope.get();
                if (current == null || current.manager != chain.getThisObject()
                        || !Boolean.FALSE.equals(chain.getArg(2))) return chain.proceed();
                boolean selected = false;
                try {
                    Object request = chain.getArg(0);
                    selected = request != null && current.paths.contains(targets.requestPath.get(request));
                } catch (Throwable throwable) {
                    reportError("Could not scope the mixed-theme purchase condition", throwable);
                }
                if (!selected) return chain.proceed();
                Object[] arguments = chain.getArgs().toArray();
                // In this native method the third argument affects ONLY error 1005:
                // !isTrialPath(request) && !hasTestLicense && license[3] == 0.
                // Keep the same request/bytes and native format, expiry, digest and signature checks.
                arguments[2] = true;
                if (changedLogged.compareAndSet(false, true)) {
                    try {
                        info.accept("Relaxed the purchased-only condition for selected mixed components; "
                                + "preserved native license integrity checks");
                    } catch (Throwable ignored) {
                        // Diagnostics must not change the native validation result.
                    }
                }
                return chain.proceed(arguments);
            }));
            installed.add(module.hook(targets.check).intercept(chain -> {
                if (!active.get()) return chain.proceed();
                Scope previous = scope.get();
                Scope current = null;
                try {
                    current = selected(targets, chain.getThisObject(), chain.getArg(0));
                } catch (Throwable throwable) {
                    reportError("Could not read native mixed selections; preserving the purchase check", throwable);
                }
                if (current == null) scope.remove(); else scope.set(current);
                try {
                    // Do not bypass this check or force theme application to report success.
                    return chain.proceed();
                } finally {
                    if (previous == null) scope.remove(); else scope.set(previous);
                }
            }));
            info.accept("mix_purchase_scope -> " + targets.check);
            info.accept("mix_purchase_condition -> " + targets.license);
            active.set(true);
        } catch (Throwable throwable) {
            for (int index = installed.size() - 1; index >= 0; index--) {
                try {
                    installed.get(index).unhook();
                } catch (Throwable cleanup) {
                    throwable.addSuppressed(cleanup);
                }
            }
            throw new IllegalStateException("Could not install mix purchase hooks", throwable);
        }
        return targets.cacheHit;
    }

    private static Scope selected(ThemeMixPurchaseResolver.Targets targets, Object owner, Object applyInfo)
            throws Exception {
        if (owner == null || applyInfo == null) return null;
        Map<?, ?> selections = (Map<?, ?>) targets.selections.invoke(applyInfo);
        List<?> mixed = (List<?>) targets.mixed.invoke(applyInfo);
        if (selections == null || selections.isEmpty() || mixed == null || mixed.isEmpty()) return null;
        Object base = targets.base.invoke(applyInfo);
        String basePath = base == null ? null : (String) targets.path.invoke(base);
        if (base != null && (basePath == null || basePath.isEmpty())) return null;
        Set<String> mapped = new HashSet<>();
        for (Object theme : selections.values()) {
            if (theme != null) mapped.add((String) targets.path.invoke(theme));
        }
        Set<String> paths = new HashSet<>();
        for (Object theme : mixed) {
            if (theme == null) continue;
            String path = (String) targets.path.invoke(theme);
            // Preserve base-theme validation even when the same theme is also a mixed component.
            if (path != null && !path.isEmpty() && !path.equals(basePath) && mapped.contains(path)) paths.add(path);
        }
        Object manager = targets.manager.get(owner);
        return paths.isEmpty() || manager == null ? null : new Scope(manager, paths);
    }

    private void reportError(String message, Throwable throwable) {
        if (errorLogged.compareAndSet(false, true)) {
            try {
                error.accept(message, throwable);
            } catch (Throwable ignored) {
                // Keep the native check available even if diagnostic logging fails.
            }
        }
    }

    private static final class Scope {
        final Object manager;
        final Set<String> paths;
        Scope(Object manager, Set<String> paths) {
            this.manager = manager;
            this.paths = paths;
        }
    }
}
