package com.smice.theme;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import io.github.libxposed.api.XposedInterface;

final class ThemeTrialMixHooks {
    static final int HOOK_COUNT = 3;
    private final XposedInterface module;
    private final Consumer<String> info;
    private final BiConsumer<String, Throwable> error;
    private final ThemeTrialMixPolicy.Scope scope = new ThemeTrialMixPolicy.Scope();
    private final AtomicBoolean active = new AtomicBoolean();
    private final AtomicBoolean queryLogged = new AtomicBoolean();
    private final AtomicBoolean wallpaperLogged = new AtomicBoolean();
    private final AtomicBoolean queryErrorLogged = new AtomicBoolean();
    private final AtomicBoolean wallpaperErrorLogged = new AtomicBoolean();

    ThemeTrialMixHooks(XposedInterface module, Consumer<String> info,
                       BiConsumer<String, Throwable> error) {
        this.module = module;
        this.info = info;
        this.error = error;
    }

    boolean install(Context context, ClassLoader loader) throws Exception {
        ThemeTrialMixResolver.Targets targets = ThemeTrialMixResolver.resolve(context, loader);
        Method query = ContentResolver.class.getDeclaredMethod("query", Uri.class, String[].class,
                String.class, String[].class, String.class);
        // The five-argument framework wrapper may otherwise be inlined into the DAO method.
        if (!module.deoptimize(targets.query)) {
            throw new IllegalStateException("Could not deoptimize the theme component query");
        }
        List<XposedInterface.HookHandle> installed = new ArrayList<>();
        try {
            installed.add(module.hook(query).intercept(chain -> {
                if (!active.get()) return chain.proceed();
                int count = scope.current();
                Uri uri = (Uri) chain.getArg(0);
                if (count == 0 || uri == null || !ThemeTrialMixPolicy.THEME_URI.equals(uri.toString())) {
                    return chain.proceed();
                }
                ThemeTrialMixPolicy.Query expanded = null;
                try {
                    expanded = ThemeTrialMixPolicy.expand((String) chain.getArg(2),
                            (String[]) chain.getArg(3), (String) targets.directory.get(null), count);
                    if (expanded == null && queryErrorLogged.compareAndSet(false, true)) {
                        info.accept("Unknown mix query shape; preserving native query");
                    }
                } catch (Throwable throwable) {
                    if (queryErrorLogged.compareAndSet(false, true)) {
                        error.accept("Could not extend mix query; preserving native query", throwable);
                    }
                }
                if (expanded == null) return chain.proceed();
                Object[] arguments = chain.getArgs().toArray();
                arguments[2] = expanded.selection;
                arguments[3] = expanded.arguments;
                if (queryLogged.compareAndSet(false, true)) {
                    info.accept("Included downloaded trial themes in the component mix query");
                }
                return chain.proceed(arguments);
            }));
            installed.add(module.hook(targets.wallpaper).intercept(chain -> {
                if (!active.get()) return chain.proceed();
                Object theme = chain.getArg(1);
                try {
                    if (theme != null && !Boolean.TRUE.equals(targets.isTrial.invoke(theme))
                            && ThemeTrialMixPolicy.isTrialPath((String) targets.path.invoke(theme),
                                    (String) targets.directory.get(null))) {
                        // Native base-theme application sets this flag; mixed components omit it.
                        // This only selects wallpaper mode 8. It is not a purchase/license flag.
                        targets.setTrial.invoke(theme, true);
                        if (wallpaperLogged.compareAndSet(false, true)) {
                            info.accept("Preserved native trial wallpaper mode for a mixed component");
                        }
                    }
                } catch (Throwable throwable) {
                    if (wallpaperErrorLogged.compareAndSet(false, true)) {
                        error.accept("Could not set mix trial mode; preserving native application", throwable);
                    }
                }
                return chain.proceed();
            }));
            installed.add(module.hook(targets.query).intercept(chain -> {
                if (!active.get()) return chain.proceed();
                String[] components = (String[]) chain.getArg(0);
                Integer previous = scope.enter(components == null ? 0 : components.length);
                try {
                    return chain.proceed();
                } finally {
                    scope.restore(previous);
                }
            }));
            info.accept("mix_query -> " + targets.query);
            info.accept("mix_wallpaper -> " + targets.wallpaper);
            info.accept("mix_trial_directory -> " + targets.directory);
            // Publish as one group. Failed/unhookable partial installations remain inert.
            active.set(true);
        } catch (Throwable throwable) {
            for (int i = installed.size() - 1; i >= 0; i--) {
                try {
                    installed.get(i).unhook();
                } catch (Throwable cleanup) {
                    throwable.addSuppressed(cleanup);
                }
            }
            throw new IllegalStateException("Could not install mix hooks", throwable);
        }
        return targets.cacheHit;
    }
}
