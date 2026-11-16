package com.smice.theme;

import android.content.pm.ApplicationInfo;

import java.io.File;

final class DexKitLoader {
    private static boolean loaded;

    private DexKitLoader() {}

    static synchronized void ensureLoaded(ApplicationInfo moduleInfo) {
        if (loaded) {
            return;
        }
        try {
            System.loadLibrary("dexkit");
            loaded = true;
            return;
        } catch (UnsatisfiedLinkError ignored) {
            // In an injected process, loadLibrary searches the target package first.
        }
        File library = new File(moduleInfo.nativeLibraryDir, "libdexkit.so");
        if (!library.isFile()) {
            throw new UnsatisfiedLinkError("Missing module library: " + library);
        }
        System.load(library.getAbsolutePath());
        loaded = true;
    }
}
