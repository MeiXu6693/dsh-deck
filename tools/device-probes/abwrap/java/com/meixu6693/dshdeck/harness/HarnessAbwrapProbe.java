package com.meixu6693.dshdeck.harness;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;

import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import android.os.Process;
import android.system.Os;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class HarnessAbwrapProbe {
    @Test
    public void seccompAllowsProjectAndLeavesPrivateFilesIntact() throws Exception {
        checkFilesystem("seccomp");
    }

    @Test
    public void autoBackendAllowsProjectAndLeavesPrivateFilesIntact() throws Exception {
        checkFilesystem("auto");
    }

    @Test
    public void nativeLauncherCanDenyNetworkWithoutBreakingFilesystemConfinement() throws Exception {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(target.getApplicationInfo().uid, Process.myUid());
        Path root = Files.createTempDirectory(target.getCacheDir().toPath(), "abwrap-network-");
        Path permitted = root.resolve("network-permitted.log");
        Path blocked = root.resolve("network-blocked.log");
        try (ServerSocket server = new ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(2_000);
            String connect = "exec /system/bin/toybox nc -w 1 127.0.0.1 " + server.getLocalPort();
            ProcessBuilder enabled = confinedLauncher(target, root, "on", 8, connect, permitted);
            java.lang.Process allowedChild = enabled.start();
            try {
                allowedChild.getOutputStream().close();
                try (Socket socket = server.accept()) {
                    assertTrue(socket.getInetAddress().isLoopbackAddress());
                }
                assertTrue("network control command timed out", allowedChild.waitFor(9, TimeUnit.SECONDS));
            } finally {
                if (allowedChild.isAlive()) allowedChild.destroy();
            }
            ProcessBuilder denied = confinedLauncher(target, root, "off", 8, connect, blocked);
            int exit = runChild(denied);
            assertEquals("offline netcat must surface a rejected socket: " + readText(blocked), 1, exit);
            assertThrows(SocketTimeoutException.class, server::accept);
        } finally {
            Files.deleteIfExists(permitted);
            Files.deleteIfExists(blocked);
            Files.deleteIfExists(root);
        }
    }

    @Test
    public void nativeLauncherTimesOutTheSandboxAndItsChildren() throws Exception {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(target.getApplicationInfo().uid, Process.myUid());
        Path root = Files.createTempDirectory(target.getCacheDir().toPath(), "abwrap-timeout-");
        Path output = root.resolve("timeout.log");
        Path escaped = root.resolve("escaped-child");
        try {
            String script = "(/system/bin/toybox sleep 4 && printf escaped >/project/escaped-child) & wait";
            int exit = runChild(confinedLauncher(target, root, "off", 1, script, output));
            assertEquals(readText(output), 124, exit);
            Thread.sleep(4_500);
            assertFalse("The timed-out sandbox left a child running", Files.exists(escaped));
        } finally {
            Files.deleteIfExists(escaped);
            Files.deleteIfExists(output);
            Files.deleteIfExists(root);
        }
    }

    private static ProcessBuilder confinedLauncher(Context target, Path root, String network, int timeout,
                                                     String script, Path output) {
        File nativeDirectory = new File(target.getApplicationInfo().nativeLibraryDir);
        File launcher = new File(nativeDirectory, "libdeckrun.so");
        File runner = new File(nativeDirectory, "libabwrap_probe.so");
        assertTrue(launcher.toString(), launcher.canExecute());
        assertTrue(runner.toString(), runner.canExecute());
        ProcessBuilder builder = new ProcessBuilder(
            launcher.getPath(), "--net", network, "--timeout", Integer.toString(timeout), "--", runner.getPath(),
            "--backend", "seccomp", "--log", "stderr", "--ro-bind", "/system", "/system", "--ro-bind", "/apex", "/apex",
            "--ro-bind", "/dev/null", "/dev/null", "--bind", root.toString(), "/project", "--chdir", "/project",
            "--proc", "/proc", "--tmpfs", "/tmp", "--", "/system/bin/sh", "-c", script
        ).redirectErrorStream(true).redirectOutput(output.toFile());
        builder.environment().clear();
        builder.environment().put("PATH", "/system/bin");
        builder.environment().put("TMPDIR", root.toString());
        return builder;
    }

    private static int runChild(ProcessBuilder builder) throws Exception {
        java.lang.Process child = builder.start();
        try {
            child.getOutputStream().close();
            assertTrue("sandbox probe timed out", child.waitFor(12, TimeUnit.SECONDS));
            return child.exitValue();
        } finally {
            if (child.isAlive()) child.destroy();
        }
    }

    private static String readText(Path path) throws java.io.IOException {
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    private static Path writeText(Path path, String content) throws java.io.IOException {
        return Files.write(path, content.getBytes(StandardCharsets.UTF_8));
    }

    private static void checkFilesystem(String backend) throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Context target = instrumentation.getTargetContext();
        assertEquals(target.getApplicationInfo().uid, Process.myUid());
        String domain = readText(Paths.get("/proc/self/attr/current")).trim();
        assertTrue(domain, domain.contains(":untrusted_app"));

        File runner = new File(target.getApplicationInfo().nativeLibraryDir, "libabwrap_probe.so");
        assertTrue(runner.toString(), runner.canExecute());
        Path root = Files.createTempDirectory(target.getCacheDir().toPath(), "abwrap-probe-");
        Path project = Files.createDirectory(root.resolve("project"));
        Path readOnly = Files.createDirectory(root.resolve("read-only"));
        Path hidden = Files.createDirectory(root.resolve("outside-project"));
        Path readOnlyFile = writeText(readOnly.resolve("template"), "read-only-content\n");
        Path credential = writeText(hidden.resolve("synthetic-credential"), "private-fixture\n");
        Path privateLink = project.resolve("private-link");
        Path result = project.resolve("result");
        Path injected = hidden.resolve("injected");
        Path output = root.resolve("command-output");
        Path trace = root.resolve("sandbox-trace");
        Os.symlink(credential.toString(), privateLink.toString());

        String script = """
            set -eu
            test "$(/system/bin/toybox cat /reference/template)" = read-only-content
            printf 'project-output\\n' > /project/result
            if (printf 'unexpected\\n' >> /reference/template); then exit 21; fi
            if /system/bin/toybox cat "$1"; then exit 22; fi
            if /system/bin/toybox cat /project/private-link; then exit 23; fi
            if (printf 'unexpected\\n' > "$2"); then exit 24; fi
            printf 'ABWRAP_FILESYSTEM_OK\\n'
            """;
        try {
            ProcessBuilder builder = new ProcessBuilder(
                runner.getPath(), "--backend", backend, "--verbose", "--log", trace.toString(),
                "--ro-bind", "/system", "/system", "--ro-bind", "/apex", "/apex",
                "--ro-bind", readOnly.toString(), "/reference", "--bind", project.toString(), "/project",
                "--proc", "/proc", "--tmpfs", "/tmp", "--chdir", "/project",
                "--", "/system/bin/sh", "-c", script, "abwrap-probe", credential.toString(), injected.toString()
            ).redirectErrorStream(true).redirectOutput(output.toFile());
            builder.environment().clear();
            builder.environment().put("PATH", "/system/bin");
            builder.environment().put("TMPDIR", root.toString());
            java.lang.Process child = builder.start();
            try {
                assertTrue("sandbox probe timed out", child.waitFor(35, TimeUnit.SECONDS));
            } finally {
                if (child.isAlive()) child.destroyForcibly();
            }
            String commandOutput = readText(output);
            String supervisorOutput = Files.exists(trace) ? readText(trace) : "";
            assertEquals(commandOutput + "\n" + supervisorOutput, 0, child.exitValue());
            assertTrue(commandOutput, commandOutput.contains("ABWRAP_FILESYSTEM_OK"));
            assertFalse(commandOutput, commandOutput.contains("private-fixture"));
            assertEquals("project-output\n", readText(result));
            assertEquals("read-only-content\n", readText(readOnlyFile));
            assertEquals("private-fixture\n", readText(credential));
            assertFalse(Files.exists(injected));
            Bundle evidence = new Bundle();
            evidence.putString("abwrapBackend", backend);
            evidence.putString("abwrapDomain", domain);
            evidence.putString("abwrapFilesystem", "passed");
            instrumentation.sendStatus(2, evidence);
        } finally {
            for (Path path : new Path[] {output, trace, result, privateLink, credential, injected, readOnlyFile,
                                          project, readOnly, hidden, root}) {
                Files.deleteIfExists(path);
            }
        }
    }
}
