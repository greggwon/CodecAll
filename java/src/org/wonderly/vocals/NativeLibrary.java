package org.wonderly.vocals;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Locale;

/**
 * Loads a JNI library, from java.library.path when it is there (Android's
 * APK, a -Djava.library.path override), otherwise from a copy carried in
 * the jar: org/wonderly/vocals/native/PLATFORM/NAME, where PLATFORM is
 * "os-arch" (linux-x86_64, linux-aarch64, windows-x86_64, windows-aarch64)
 * or just "os" (macos, for a universal library), and NAME is
 * System.mapLibraryName (libvocals_jni.so, vocals_jni.dll,
 * libvocals_jni.dylib).
 *
 * JNI loads only from a file, so the copy is written to a directory of
 * its own, created for this run in java.io.tmpdir, readable by its owner
 * only, and removed at exit (Windows keeps a loaded DLL open, so there the
 * directory may stay behind). A fresh directory, rather than a fixed name
 * in the shared temp directory, means no other user can plant or swap the
 * library before it is loaded.
 */
final class NativeLibrary {
    private NativeLibrary() {}

    static void load(String name) {
        UnsatisfiedLinkError notOnPath;
        try {
            System.loadLibrary(name);
            return;
        } catch (UnsatisfiedLinkError e) {
            notOnPath = e;
        }
        String file = System.mapLibraryName(name);
        String os = os(), arch = arch();
        for (String platform : new String[] { os + "-" + arch, os }) {
            InputStream in = NativeLibrary.class.getResourceAsStream("native/" + platform + "/" + file);
            if (in == null) {
                continue;
            }
            try {
                System.load(extract(in, file).getAbsolutePath());
                return;
            } catch (IOException e) {
                UnsatisfiedLinkError err = new UnsatisfiedLinkError("could not unpack " + file + ": " + e.getMessage());
                err.initCause(e);
                throw err;
            }
        }
        UnsatisfiedLinkError err = new UnsatisfiedLinkError(file + " is not on java.library.path and this jar has no copy for "
                + os + "-" + arch);
        err.initCause(notOnPath);
        throw err;
    }

    private static File extract(InputStream in, String file) throws IOException {
        Path dir;
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            dir = Files.createTempDirectory("vocals-jni",
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        } else {
            // Windows: java.io.tmpdir is the user's own %TEMP%.
            dir = Files.createTempDirectory("vocals-jni");
        }
        File lib = dir.resolve(file).toFile();
        // deleteOnExit runs in reverse order: the library, then its directory.
        dir.toFile().deleteOnExit();
        lib.deleteOnExit();
        try (InputStream src = in; OutputStream out = Files.newOutputStream(lib.toPath())) {
            byte[] buf = new byte[65536];
            for (int n; (n = src.read(buf)) > 0; ) {
                out.write(buf, 0, n);
            }
        }
        return lib;
    }

    static String os() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.startsWith("mac") || os.startsWith("darwin")) return "macos";
        if (os.startsWith("windows")) return "windows";
        if (os.startsWith("linux")) return "linux";
        return os.replaceAll("[^a-z0-9]", "");
    }

    static String arch() {
        String a = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if (a.equals("amd64") || a.equals("x86_64") || a.equals("x64")) return "x86_64";
        if (a.equals("aarch64") || a.equals("arm64")) return "aarch64";
        if (a.equals("x86") || a.equals("i386") || a.equals("i686")) return "x86";
        return a.replaceAll("[^a-z0-9_]", "");
    }
}
