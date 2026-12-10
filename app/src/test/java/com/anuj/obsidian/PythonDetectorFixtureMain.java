package com.anuj.obsidian;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Cross-platform Java subprocess fixture used by unit tests to verify the production
 * `buildSrc` [com.anuj.obsidian.build.PythonInterpreterDetector] identically on Linux,
 * Windows, and macOS (including real child-process tree termination on timeout).
 */
public final class PythonDetectorFixtureMain {
    private PythonDetectorFixtureMain() {}

    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            System.exit(2);
            return;
        }
        String mode = args[0];
        switch (mode) {
            case "valid":
                System.out.println("3.11");
                break;
            case "wrong":
                System.out.println("3.13");
                break;
            case "malformed_text":
                System.out.println("Python 3.11.5 (main)");
                break;
            case "malformed_patch":
                System.out.println("3.11.2");
                break;
            case "malformed_multi":
                System.out.println("WARNING: banner");
                System.out.println("3.11");
                break;
            case "error":
                System.err.println("Fatal Python error");
                System.exit(1);
                break;
            case "empty":
                System.out.print("   \n\n");
                break;
            case "sleep_child":
                Thread.sleep(30_000L);
                break;
            case "hang":
                String javaBin = args.length > 1 ? args[1] : "java";
                String classpath = args.length > 2 ? args[2] : System.getProperty("java.class.path");
                File pidFile = args.length > 3 ? new File(args[3]) : null;
                Process child = new ProcessBuilder(
                    javaBin,
                    "-cp",
                    classpath,
                    PythonDetectorFixtureMain.class.getName(),
                    "sleep_child"
                ).start();
                if (pidFile != null) {
                    String pids = currentPid() + "\n" + processPid(child) + "\n";
                    Files.write(pidFile.toPath(), pids.getBytes(StandardCharsets.UTF_8));
                }
                Thread.sleep(30_000L);
                break;
            default:
                System.exit(3);
                break;
        }
    }

    private static long currentPid() throws Exception {
        Class<?> handleClass = Class.forName("java.lang.ProcessHandle");
        Object current = handleClass.getMethod("current").invoke(null);
        return ((Long) handleClass.getMethod("pid").invoke(current)).longValue();
    }

    private static long processPid(Process process) throws Exception {
        return ((Long) Process.class.getMethod("pid").invoke(process)).longValue();
    }
}
