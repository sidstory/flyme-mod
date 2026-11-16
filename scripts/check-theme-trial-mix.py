"""Check trial mix filtering and scope isolation without a phone or Android runtime."""

import base64
from pathlib import Path
import sqlite3
import subprocess
import tempfile


root = Path(__file__).resolve().parents[1]
source = root / "app/src/main/java/com/smice/theme/ThemeTrialMixPolicy.java"
harness = r'''
package com.smice.theme;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;

final class ThemeTrialMixCheck {
    private static final String ROOT = "/storage/emulated/0/Customize/TrialThemes";
    private static final String TAIL =
            " AND ((PATH LIKE ? AND MZOS = ?) OR PATH LIKE ? OR PATH LIKE ?)";

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static String encode(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String selection(int count) {
        String[] clauses = new String[count];
        Arrays.fill(clauses, "ITEMS LIKE ?");
        return "(" + String.join(" OR ", clauses) + ")" + TAIL;
    }

    private static String[] arguments(String[] components) {
        String[] args = new String[components.length + 4];
        for (int i = 0; i < components.length; i++) args[i] = "%" + components[i] + ";%";
        args[components.length] = "/storage/emulated/0/Customize/Themes%";
        args[components.length + 1] = "12";
        args[components.length + 2] = "/custom/meizu/theme/mtpks/%";
        args[components.length + 3] = "/system/customizecenter/theme/mtpks%";
        return args;
    }

    public static void main(String[] ignored) throws Exception {
        String[][] groups = {
            {"com.android.systemui", "vlifelockscreen", "zklockscreen"},
            {"wallpaper"}, {"icons"}, {"com.android.mms"}, {"com.android.dialer"},
            {"com.meizu.flyme.weather", "com.meizu.media.music", "com.meizu.media.reader",
                    "com.meizu.notepaper", "com.android.calendar"}
        };
        for (String[] components : groups) {
            String sql = selection(components.length);
            String[] args = arguments(components), before = args.clone();
            ThemeTrialMixPolicy.Query query = ThemeTrialMixPolicy.expand(sql, args, ROOT,
                    components.length);
            check(query != null, "expand native component query");
            check(Arrays.equals(args, before), "do not modify caller's arguments");
            check(query.arguments.length == args.length + 1, "add exactly one path argument");
            check(query.arguments[components.length + 1].equals(ROOT + "/%"), "directory boundary");
            check(query.arguments[components.length + 2].equals("12"), "keep MZOS binding");
            System.out.println("CASE\t" + encode(sql) + "\t" + encode(String.join("\0", args))
                    + "\t" + encode(query.selection) + "\t"
                    + encode(String.join("\0", query.arguments)) + "\t"
                    + encode(String.join("\0", components)));
        }
        String sql = selection(1);
        String[] args = arguments(new String[]{"icons"});
        check(ThemeTrialMixPolicy.expand(sql, args, ROOT + "/", 1) != null, "trailing slash");
        check(ThemeTrialMixPolicy.expand(null, args, ROOT, 1) == null, "null selection");
        check(ThemeTrialMixPolicy.expand(sql, null, ROOT, 1) == null, "null args");
        check(ThemeTrialMixPolicy.expand(sql, args, null, 1) == null, "null directory");
        check(ThemeTrialMixPolicy.expand(sql, args, ROOT, 0) == null, "unscoped query");
        check(ThemeTrialMixPolicy.expand(sql, args, ROOT, 2) == null, "wrong argument count");
        check(ThemeTrialMixPolicy.expand(sql + " OR 1=1", args, ROOT, 1) == null, "unknown SQL");
        check(ThemeTrialMixPolicy.expand(sql.replace("MZOS", "SDK"), args, ROOT, 1) == null,
                "unknown schema must retain native behavior");
        check(ThemeTrialMixPolicy.expand(sql, args, "/other/TrialThemes", 1) == null,
                "trial directory must be the native sibling");
        check(ThemeTrialMixPolicy.expand(sql, args, ROOT + "-copy", 1) == null, "lookalike root");
        String[] bad = args.clone();
        bad[3] = "/arbitrary/%";
        check(ThemeTrialMixPolicy.expand(sql, bad, ROOT, 1) == null, "preserve official guards");
        bad = args.clone();
        bad[0] = "icons";
        check(ThemeTrialMixPolicy.expand(sql, bad, ROOT, 1) == null, "preserve component guards");
        check(ThemeTrialMixPolicy.isTrialPath(ROOT + "/theme.mtpk", ROOT), "trial wallpaper mode");
        for (String path : new String[]{ROOT, ROOT + "/", ROOT + "-copy/theme.mtpk",
                ROOT + "/../Themes/theme.mtpk", ROOT + "/./theme.mtpk", ROOT + "//theme.mtpk",
                ROOT + "/.download/theme.mtpk", "/storage/emulated/0/Customize/Themes/theme.mtpk",
                "/system/customizecenter/theme/mtpks/theme.mtpk"}) {
            check(!ThemeTrialMixPolicy.isTrialPath(path, ROOT), "not a complete trial path: " + path);
        }
        check(!ThemeTrialMixPolicy.isTrialPath(null, ROOT), "null wallpaper path");
        ThemeTrialMixPolicy.Scope scope = new ThemeTrialMixPolicy.Scope();
        check(scope.current() == 0, "initial scope");
        Integer outer = scope.enter(3);
        check(scope.current() == 3, "outer scope");
        Integer inner = scope.enter(1);
        check(scope.current() == 1, "nested scope");
        scope.restore(inner);
        check(scope.current() == 3, "restore nested scope");
        Thread other = new Thread(() -> {
            check(scope.current() == 0, "another thread must not inherit mix query permission");
            Integer previous = scope.enter(5);
            check(scope.current() == 5, "independent worker scope");
            scope.restore(previous);
            check(scope.current() == 0, "worker scope cleanup");
        });
        final Throwable[] failure = new Throwable[1];
        other.setUncaughtExceptionHandler((thread, error) -> failure[0] = error);
        other.start();
        other.join();
        if (failure[0] != null) throw new AssertionError("worker scope", failure[0]);
        check(scope.current() == 3, "worker must not affect parent scope");
        scope.restore(outer);
        try {
            Integer previous = scope.enter(2);
            try {
                throw new IllegalStateException("native query failed");
            } finally {
                scope.restore(previous);
            }
        } catch (IllegalStateException expected) {}
        check(scope.current() == 0, "exception must not leak query permission");
        System.out.println("PASS: native-query guards, wallpaper trial paths and thread scope isolation");
    }
}
'''

with tempfile.TemporaryDirectory(prefix="theme-trial-mix-", dir="/tmp/opencode") as directory:
    test = Path(directory) / "ThemeTrialMixCheck.java"
    test.write_text(harness)
    subprocess.run(["javac", "-d", directory, str(source), str(test)], check=True)
    output = subprocess.run(["java", "-cp", directory, "com.smice.theme.ThemeTrialMixCheck"],
                            check=True, text=True, capture_output=True).stdout

db = sqlite3.connect(":memory:")
db.execute("CREATE TABLE THEME (PKG TEXT, PATH TEXT, MZOS INTEGER, ITEMS TEXT)")
parent = "/storage/emulated/0/Customize"
all_items = ";".join([
    "icons", "wallpaper", "com.android.systemui", "com.android.mms", "com.android.dialer",
    "com.meizu.flyme.weather", "com.meizu.media.music", "com.meizu.media.reader",
    "com.meizu.notepaper", "com.android.calendar",
]) + ";"
rows = [
    ("paid", parent + "/Themes/paid.mtpk", 12, all_items),
    ("paid-incompatible", parent + "/Themes/old.mtpk", 11, all_items),
    ("builtin", "/system/customizecenter/theme/mtpks/builtin.mtpk", 0, all_items),
    ("custom", "/custom/meizu/theme/mtpks/custom.mtpk", 0, all_items),
    ("trial", parent + "/TrialThemes/trial.mtpk", 12, all_items),
    ("trial-incompatible", parent + "/TrialThemes/old.mtpk", 11, all_items),
    ("trial-sibling", parent + "/TrialThemes-copy/trial.mtpk", 12, all_items),
    ("unrelated-directory", parent + "/Other/trial.mtpk", 12, all_items),
    ("trial-without-components", parent + "/TrialThemes/empty.mtpk", 12, "fonts;"),
    ("trial-partial", parent + "/TrialThemes/partial.mtpk", 12, "icons;com.android.mms;"),
    ("trial-lock-alternate", parent + "/TrialThemes/lock.mtpk", 12, "zklockscreen;"),
]
db.executemany("INSERT INTO THEME VALUES (?, ?, ?, ?)", rows)
cases = 0
for line in output.splitlines():
    if not line.startswith("CASE\t"):
        print(line)
        continue
    sql, args, expanded_sql, expanded_args, components = [
        base64.b64decode(value).decode() for value in line.split("\t")[1:]
    ]
    components = components.split("\0")
    before = {row[0] for row in db.execute("SELECT PKG FROM THEME WHERE " + sql, args.split("\0"))}
    after = {row[0] for row in db.execute("SELECT PKG FROM THEME WHERE " + expanded_sql,
                                         expanded_args.split("\0"))}
    trials = {
        pkg for pkg, path, mzos, items in rows
        if path.startswith(parent + "/TrialThemes/") and mzos == 12
        and any(component + ";" in items for component in components)
    }
    assert after == before | trials, (components, before, after, trials)
    assert before == {"paid", "builtin", "custom"}, (components, before)
    cases += 1
assert cases == 6, cases
print("PASS: SQLite queries for all 6 mix groups; native themes, MZOS and item filters preserved")

# Exercise the real hook implementation against small test doubles. Compilation of the
# Android app separately checks the actual libxposed API; these are not runtime hook tests.
stubs = {
    "android/content/Context.java": "package android.content; public class Context {}",
    "android/content/ContentResolver.java": """
package android.content;
public class ContentResolver {
    public Object query(android.net.Uri uri, String[] projection, String selection,
                        String[] arguments, String order) { return null; }
}
""",
    "android/net/Uri.java": """
package android.net;
public class Uri {
    private final String value;
    private Uri(String value) { this.value = value; }
    public static Uri parse(String value) { return new Uri(value); }
    public String toString() { return value; }
}
""",
    "io/github/libxposed/api/XposedInterface.java": """
package io.github.libxposed.api;
import java.lang.reflect.Method;
import java.util.List;
public interface XposedInterface {
    boolean deoptimize(Method method);
    HookBuilder hook(Method method);
    interface HookBuilder { HookHandle intercept(Hooker hooker); }
    interface HookHandle { void unhook(); }
    interface Hooker { Object intercept(Chain chain) throws Throwable; }
    interface Chain {
        Object getArg(int index);
        List<Object> getArgs();
        Object proceed() throws Throwable;
        Object proceed(Object[] arguments) throws Throwable;
    }
}
""",
    "com/smice/theme/ThemeTrialMixResolver.java": """
package com.smice.theme;
import android.content.Context;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
final class ThemeTrialMixResolver {
    static boolean fail;
    static Targets resolve(Context context, ClassLoader loader) throws Exception {
        if (fail) throw new IllegalStateException("resolver failure");
        return new Targets();
    }
    static final class Targets {
        final Method query, wallpaper, path, isTrial, setTrial;
        final Field directory;
        final boolean cacheHit = false;
        Targets() throws Exception {
            query = ThemeTrialMixHooksCheck.NativeDao.class.getDeclaredMethod("query", String[].class);
            wallpaper = ThemeTrialMixHooksCheck.NativeWallpaper.class.getDeclaredMethod("apply",
                    int.class, ThemeTrialMixHooksCheck.Theme.class, Object.class);
            path = ThemeTrialMixHooksCheck.Theme.class.getDeclaredMethod("getPath");
            isTrial = ThemeTrialMixHooksCheck.Theme.class.getDeclaredMethod("isTrialTheme");
            setTrial = ThemeTrialMixHooksCheck.Theme.class.getDeclaredMethod("setIsTrialTheme", boolean.class);
            directory = ThemeTrialMixHooksCheck.NativePaths.class.getDeclaredField("directory");
        }
    }
}
""",
}
hook_harness = r'''
package com.smice.theme;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import io.github.libxposed.api.XposedInterface;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

final class ThemeTrialMixHooksCheck {
    private static final String ROOT = "/storage/emulated/0/Customize/TrialThemes";
    private static final String SQL = "(ITEMS LIKE ?) AND ((PATH LIKE ? AND MZOS = ?)"
            + " OR PATH LIKE ? OR PATH LIKE ?)";
    static final class Startup { static boolean attached, initialized; }
    static final class NativePaths {
        public static String directory = initialize();
        private static String initialize() {
            if (!Startup.attached) throw new AssertionError("early static directory initialization");
            Startup.initialized = true;
            return ROOT;
        }
    }
    static final class NativeDao { public List<Object> query(String[] components) { return null; } }
    static final class NativeWallpaper {
        public boolean apply(int mode, Theme theme, Object callback) { return false; }
    }
    static final class Theme {
        String path;
        boolean trial, badPath;
        int changes;
        Theme(String path) { this.path = path; }
        public String getPath() {
            if (badPath) throw new IllegalStateException("unreadable theme path");
            return path;
        }
        public boolean isTrialTheme() { return trial; }
        public void setIsTrialTheme(boolean value) { trial = value; changes++; }
    }
    interface NativeCall { Object run(Object[] arguments) throws Throwable; }
    static final class Framework implements XposedInterface {
        final Map<Method, Hooker> hooks = new LinkedHashMap<>();
        final List<Method> removals = new ArrayList<>();
        int attempts, failAt;
        boolean deoptimize = true, failUnhook;
        public boolean deoptimize(Method method) { return deoptimize; }
        public HookBuilder hook(Method method) {
            return hooker -> {
                if (++attempts == failAt) throw new IllegalStateException("hook installation failure");
                hooks.put(method, hooker);
                return () -> {
                    removals.add(method);
                    if (failUnhook) throw new IllegalStateException("unhook failure");
                    hooks.remove(method);
                };
            };
        }
        Object invoke(Method method, Object[] arguments, NativeCall nativeCall) throws Throwable {
            Hooker hook = hooks.get(method);
            if (hook == null) return nativeCall.run(arguments);
            return hook.intercept(new Chain() {
                public Object getArg(int index) { return arguments[index]; }
                public List<Object> getArgs() { return Arrays.asList(arguments); }
                public Object proceed() throws Throwable { return nativeCall.run(arguments); }
                public Object proceed(Object[] replacement) throws Throwable { return nativeCall.run(replacement); }
            });
        }
    }
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static Object[] queryArgs(String uri) {
        return new Object[]{uri == null ? null : Uri.parse(uri), null, SQL,
                new String[]{"%icons;%", "/storage/emulated/0/Customize/Themes%", "12",
                        "/custom/meizu/theme/mtpks/%", "/system/customizecenter/theme/mtpks%"}, "date DESC"};
    }
    private static ThemeTrialMixHooks hooks(Framework framework, Consumer<String> info) {
        return new ThemeTrialMixHooks(framework, info, (message, error) -> {});
    }
    private static void expectInstallFailure(Framework framework, Consumer<String> info) throws Exception {
        try {
            hooks(framework, info).install(new Context(), ThemeTrialMixHooksCheck.class.getClassLoader());
            throw new AssertionError("expected installation failure");
        } catch (IllegalStateException expected) {}
    }
    public static void main(String[] ignored) throws Throwable {
        Method dao = NativeDao.class.getDeclaredMethod("query", String[].class);
        Method wallpaper = NativeWallpaper.class.getDeclaredMethod("apply", int.class, Theme.class, Object.class);
        Method query = ContentResolver.class.getDeclaredMethod("query", Uri.class, String[].class,
                String.class, String[].class, String.class);
        Framework framework = new Framework();
        check(!hooks(framework, message -> {}).install(new Context(),
                ThemeTrialMixHooksCheck.class.getClassLoader()), "fresh cache status");
        check(framework.hooks.size() == ThemeTrialMixHooks.HOOK_COUNT, "install complete hook group");
        check(!Startup.initialized, "do not read static directory before Application.attach finishes");
        Startup.attached = true;
        Object sentinel = new Object();
        Object[] arguments = queryArgs(ThemeTrialMixPolicy.THEME_URI);
        framework.invoke(query, arguments, seen -> {
            check(seen == arguments, "unscoped framework query must remain unchanged");
            return sentinel;
        });
        Object result = framework.invoke(dao, new Object[]{new String[]{"icons"}}, ignoredArgs ->
                framework.invoke(query, arguments, seen -> {
                    check(seen != arguments && !seen[2].equals(SQL), "expand only the scoped query");
                    check(((String[]) seen[3]).length == 6, "add trial binding");
                    check(seen[0] == arguments[0] && seen[4] == arguments[4], "keep URI and ordering");
                    check(((String[]) arguments[3]).length == 5, "leave original bindings unchanged");
                    return sentinel;
                }));
        check(result == sentinel && Startup.initialized, "continue native result; lazily initialize directory");
        for (String uri : new String[]{"content://other/theme", null}) {
            Object[] unrelated = queryArgs(uri);
            framework.invoke(dao, new Object[]{new String[]{"icons"}}, ignoredArgs ->
                    framework.invoke(query, unrelated, seen -> {
                        check(seen == unrelated, "unrelated provider must not be modified");
                        return sentinel;
                    }));
        }
        Object[] unknown = queryArgs(ThemeTrialMixPolicy.THEME_URI);
        unknown[2] = SQL + " AND extra = 1";
        framework.invoke(dao, new Object[]{new String[]{"icons"}}, ignoredArgs ->
                framework.invoke(query, unknown, seen -> {
                    check(seen == unknown, "unknown query shape must remain unchanged");
                    return sentinel;
                }));
        try {
            framework.invoke(dao, new Object[]{new String[]{"icons"}}, ignoredArgs -> {
                throw new IllegalArgumentException("native DAO failed");
            });
            throw new AssertionError("must propagate native query exception");
        } catch (IllegalArgumentException expected) {}
        framework.invoke(query, arguments, seen -> {
            check(seen == arguments, "native exception must clean up query scope");
            return sentinel;
        });
        NativePaths.directory = null;
        framework.invoke(dao, new Object[]{new String[]{"icons"}}, ignoredArgs ->
                framework.invoke(query, arguments, seen -> {
                    check(seen == arguments, "unavailable trial directory preserves native query");
                    return sentinel;
                }));
        NativePaths.directory = ROOT;
        Theme trial = new Theme(ROOT + "/trial.mtpk");
        check(Boolean.FALSE.equals(framework.invoke(wallpaper, new Object[]{1, trial, null}, seen -> {
            check(trial.trial, "set missing native wallpaper trial marker");
            return false;
        })), "must not force native wallpaper application success");
        framework.invoke(wallpaper, new Object[]{1, trial, null}, seen -> sentinel);
        check(trial.changes == 1, "existing trial marker must not be reset");
        Theme paid = new Theme("/storage/emulated/0/Customize/Themes/paid.mtpk");
        framework.invoke(wallpaper, new Object[]{1, paid, null}, seen -> sentinel);
        check(!paid.trial && paid.changes == 0, "do not mark purchased themes as trials");
        Theme unreadable = new Theme(ROOT + "/trial.mtpk");
        unreadable.badPath = true;
        check(framework.invoke(wallpaper, new Object[]{1, unreadable, null}, seen -> sentinel) == sentinel,
                "accessor failure must retain native application");
        try {
            framework.invoke(wallpaper, new Object[]{1, paid, null}, seen -> {
                throw new IllegalArgumentException("native wallpaper failed");
            });
            throw new AssertionError("must propagate native wallpaper exception");
        } catch (IllegalArgumentException expected) {}
        for (int failAt = 1; failAt <= 3; failAt++) {
            Framework broken = new Framework();
            broken.failAt = failAt;
            expectInstallFailure(broken, message -> {});
            check(broken.hooks.isEmpty() && broken.removals.size() == failAt - 1,
                    "rollback all installed handles on failure " + failAt);
            if (failAt == 3) check(broken.removals.equals(List.of(wallpaper, query)), "reverse rollback order");
        }
        Framework noDeoptimize = new Framework();
        noDeoptimize.deoptimize = false;
        expectInstallFailure(noDeoptimize, message -> {});
        check(noDeoptimize.hooks.isEmpty(), "do not install without required deoptimization");
        ThemeTrialMixResolver.fail = true;
        Framework unresolved = new Framework();
        expectInstallFailure(unresolved, message -> {});
        check(unresolved.hooks.isEmpty(), "resolver failure must not install partial hooks");
        ThemeTrialMixResolver.fail = false;
        // Even if cleanup fails after all hooks were registered, the group was never activated.
        Framework inert = new Framework();
        inert.failUnhook = true;
        expectInstallFailure(inert, message -> { throw new IllegalStateException("report failure"); });
        check(inert.hooks.size() == 3 && inert.removals.size() == 3, "attempt every rollback handle");
        inert.invoke(dao, new Object[]{new String[]{"icons"}}, ignoredArgs ->
                inert.invoke(query, arguments, seen -> {
                    check(seen == arguments, "failed hook group must stay inert even if unhook fails");
                    return sentinel;
                }));
        Theme unchanged = new Theme(ROOT + "/trial.mtpk");
        inert.invoke(wallpaper, new Object[]{1, unchanged, null}, seen -> sentinel);
        check(!unchanged.trial, "inert wallpaper hook must not modify theme data");
        System.out.println("PASS: hook test doubles: scoped URI/query changes, native results/exceptions, "
                + "lazy static initialization and atomic installation/rollback");
        System.out.println("LIMIT: hook test doubles do not exercise Android, DexKit JNI or libxposed runtime");
    }
}
'''
with tempfile.TemporaryDirectory(prefix="theme-trial-mix-hooks-", dir="/tmp/opencode") as directory:
    files = []
    for name, content in stubs.items():
        path = Path(directory) / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content)
        files.append(str(path))
    test = Path(directory) / "com/smice/theme/ThemeTrialMixHooksCheck.java"
    test.write_text(hook_harness)
    files.append(str(test))
    hook_source = source.with_name("ThemeTrialMixHooks.java")
    subprocess.run(["javac", "-d", directory, str(source), str(hook_source), *files], check=True)
    subprocess.run(["java", "-cp", directory, "com.smice.theme.ThemeTrialMixHooksCheck"], check=True)
