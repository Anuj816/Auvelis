package com.anuj.obsidian.build;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Single production implementation of Chaquopy build Python interpreter detection.
 *
 * Compiled into Gradle's `buildSrc` classpath (used directly by `app/build.gradle.kts`)
 * AND included directly in `:app`'s unit test sourceSet so tests verify the exact same
 * production bytecode with zero duplicated probe logic.
 */
public final class PythonInterpreterDetector {

    public static final long DEFAULT_TIMEOUT_SECONDS = 5L;
    private static final int MAX_OUTPUT_CHARS = 8 * 1024;
    private static final Pattern MAJOR_MINOR_PATTERN = Pattern.compile("^\\d+\\.\\d+$");

    private PythonInterpreterDetector() {}

    /**
     * Probes an executable's Python `major.minor` version with a strict timeout, bounded
     * daemon stream drainage, closed stdin, and forcible process-tree termination on hang.
     *
     * Returns strictly `^\d+\.\d+$` (e.g. `"3.11"`), or `null` if the executable is missing,
     * non-executable, exits non-zero, times out, returns empty output, or returns malformed/multi-line output.
     */
    public static String probeMajorMinor(String executable, long timeoutSeconds) {
        if (executable == null || executable.trim().isEmpty()) {
            return null;
        }
        String trimmedExec = executable.trim();
        File execFile = new File(trimmedExec);
        if (execFile.isAbsolute() && (!execFile.isFile() || !execFile.canExecute())) {
            return null;
        }

        Process proc = null;
        Thread readerThread = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(
                trimmedExec,
                "-c",
                "import sys; print(f'{sys.version_info.major}.{sys.version_info.minor}')"
            );
            pb.redirectErrorStream(true);
            proc = pb.start();

            // Close stdin immediately so interactive or misbehaving binaries cannot hang waiting for input
            try {
                proc.getOutputStream().close();
            } catch (Throwable ignored) {
            }

            final Process startedProc = proc;
            final StringBuilder outputBuffer = new StringBuilder();
            readerThread = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(startedProc.getInputStream(), StandardCharsets.UTF_8)
                )) {
                    char[] chunk = new char[512];
                    int read;
                    while ((read = reader.read(chunk)) > 0) {
                        if (outputBuffer.length() < MAX_OUTPUT_CHARS) {
                            int allowed = Math.min(read, MAX_OUTPUT_CHARS - outputBuffer.length());
                            outputBuffer.append(chunk, 0, allowed);
                        }
                    }
                } catch (Throwable ignored) {
                    // Expected when process exits or streams are closed on timeout termination
                }
            }, "chaquopy-python-probe-reader");
            readerThread.setDaemon(true);
            readerThread.start();

            long effectiveTimeout = Math.max(1L, timeoutSeconds);
            boolean finished = proc.waitFor(effectiveTimeout, TimeUnit.SECONDS);
            if (!finished) {
                terminateProcessTree(proc);
                try {
                    proc.waitFor(1L, TimeUnit.SECONDS);
                } catch (Throwable ignored) {
                }
                closeStreamsQuietly(proc);
                try {
                    readerThread.join(250L);
                } catch (Throwable ignored) {
                }
                return null;
            }

            try {
                readerThread.join(500L);
            } catch (Throwable ignored) {
            }

            if (proc.exitValue() != 0) {
                return null;
            }

            List<String> nonBlankLines = new ArrayList<>();
            String[] rawLines = outputBuffer.toString().split("\\R");
            for (String line : rawLines) {
                String clean = line.trim();
                if (!clean.isEmpty()) {
                    nonBlankLines.add(clean);
                }
            }
            if (nonBlankLines.size() != 1) {
                return null;
            }
            String candidate = nonBlankLines.get(0);
            return MAJOR_MINOR_PATTERN.matcher(candidate).matches() ? candidate : null;
        } catch (Throwable ignored) {
            if (proc != null) {
                terminateProcessTree(proc);
            }
            return null;
        } finally {
            if (proc != null) {
                closeStreamsQuietly(proc);
            }
        }
    }

    public static String probeMajorMinor(String executable) {
        return probeMajorMinor(executable, DEFAULT_TIMEOUT_SECONDS);
    }

    private static void terminateProcessTree(Process proc) {
        try {
            // Terminate any spawned child processes (e.g. shell/Java wrapper spawning child processes).
            // Look up methods on the public java.lang.ProcessHandle interface (NOT handle.getClass(),
            // which is package-private ProcessHandleImpl) so reflection succeeds under JDK 11-21
            // while compiling cleanly against both buildSrc JDK and Android unit-test bootclasspath.
            Class<?> handleInterface = Class.forName("java.lang.ProcessHandle");
            java.lang.reflect.Method descendantsMethod = handleInterface.getMethod("descendants");
            java.lang.reflect.Method destroyForciblyMethod = handleInterface.getMethod("destroyForcibly");
            Object handle = Process.class.getMethod("toHandle").invoke(proc);
            Object streamObj = descendantsMethod.invoke(handle);
            if (streamObj instanceof java.util.stream.Stream<?>) {
                try (java.util.stream.Stream<?> descendants = (java.util.stream.Stream<?>) streamObj) {
                    descendants.forEach(descendant -> {
                        try {
                            destroyForciblyMethod.invoke(descendant);
                        } catch (Throwable ignored) {
                        }
                    });
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            proc.destroyForcibly();
        } catch (Throwable ignored) {
        }
    }

    private static void closeStreamsQuietly(Process proc) {
        try {
            proc.getInputStream().close();
        } catch (Throwable ignored) {
        }
        try {
            proc.getErrorStream().close();
        } catch (Throwable ignored) {
        }
        try {
            proc.getOutputStream().close();
        } catch (Throwable ignored) {
        }
    }

    /**
     * Resolves a build Python executable matching [requiredVersion] (e.g. `"3.11"`).
     * Checks explicit [configuredPath] first; if unset, searches standard install locations and [pathEnv].
     *
     * Throws [IllegalStateException] with an actionable message if no compatible Python is available.
     */
    public static String resolveBuildPython(
        String requiredVersion,
        String configuredPath,
        String pathEnv,
        String userHome,
        boolean isWindows,
        long timeoutSeconds
    ) {
        if (configuredPath != null && !configuredPath.trim().isEmpty()) {
            String cleanConfigured = configuredPath.trim();
            String detected = probeMajorMinor(cleanConfigured, timeoutSeconds);
            if (requiredVersion.equals(detected)) {
                return cleanConfigured;
            }
            throw new IllegalStateException(
                "Configured Chaquopy Python '" + cleanConfigured + "' reported version '" +
                    (detected != null ? detected : "unexecutable/timed-out/malformed") +
                    "', but Auvelis requires Python " + requiredVersion +
                    " to match Chaquopy target version '" + requiredVersion + "'. " +
                    "Install Python " + requiredVersion +
                    " and set -PchaquopyBuildPython=/path/to/python" + requiredVersion +
                    " or CHAQUOPY_BUILD_PYTHON."
            );
        }

        List<String> candidateNames = new ArrayList<>();
        if (isWindows) {
            candidateNames.add("python" + requiredVersion + ".exe");
            candidateNames.add("python3.exe");
            candidateNames.add("python.exe");
        } else {
            candidateNames.add("python" + requiredVersion);
            candidateNames.add("python3");
        }

        Set<String> candidates = new LinkedHashSet<>();
        if (!isWindows) {
            candidates.add("/usr/bin/python" + requiredVersion);
            candidates.add("/usr/local/bin/python" + requiredVersion);
            candidates.add("/opt/homebrew/bin/python" + requiredVersion);
            if (userHome != null && !userHome.trim().isEmpty()) {
                candidates.add(userHome + "/.pyenv/shims/python" + requiredVersion);
                candidates.add(userHome + "/.local/bin/python" + requiredVersion);
            }
        }

        if (pathEnv != null && !pathEnv.trim().isEmpty()) {
            String[] pathEntries = pathEnv.split(Pattern.quote(File.pathSeparator));
            for (String rawDir : pathEntries) {
                String dir = rawDir.trim();
                if (dir.isEmpty()) continue;
                for (String name : candidateNames) {
                    File f = new File(dir, name);
                    if (f.isFile() && f.canExecute()) {
                        candidates.add(f.getAbsolutePath());
                    }
                }
            }
        }

        if (!isWindows) {
            candidates.add("/usr/bin/python3");
            candidates.add("/usr/local/bin/python3");
        }

        List<String> mismatchedFound = new ArrayList<>();
        for (String candidate : candidates) {
            File fileObj = new File(candidate);
            if (!fileObj.isFile() || !fileObj.canExecute()) continue;
            String detected = probeMajorMinor(candidate, timeoutSeconds);
            if (requiredVersion.equals(detected)) {
                return candidate;
            } else if (detected != null) {
                String entry = candidate + " (Python " + detected + ")";
                if (!mismatchedFound.contains(entry)) {
                    mismatchedFound.add(entry);
                }
            }
        }

        String foundSummary = mismatchedFound.isEmpty()
            ? "no executable Python binaries were found on PATH"
            : "found only incompatible versions: " + String.join(", ", mismatchedFound);
        throw new IllegalStateException(
            "Chaquopy requires Python " + requiredVersion +
                " to build Auvelis's embedded yt-dlp runtime, but " + foundSummary + ". " +
                "Install Python " + requiredVersion + " (e.g., python3.11) or pass " +
                "-PchaquopyBuildPython=/path/to/python3.11 or set the CHAQUOPY_BUILD_PYTHON environment variable."
        );
    }

    public static String resolveBuildPythonForCurrentHost(String requiredVersion, String configuredPath) {
        boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        return resolveBuildPython(
            requiredVersion,
            configuredPath,
            System.getenv("PATH"),
            System.getProperty("user.home"),
            isWindows,
            DEFAULT_TIMEOUT_SECONDS
        );
    }
}
