package pan.alexander.tordnscrypt.utils.root;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.jrummyapps.android.shell.CommandResult;
import com.jrummyapps.android.shell.Shell;
import com.jrummyapps.android.shell.ShellExitCode;

import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Explicitly requested root tests; only their own shells, children and cache files are modified. */
@RunWith(AndroidJUnit4.class)
public final class ShellRootRuntimeTest {
    @BeforeClass public static void requireExplicitRootRequest() throws Exception {
        assumeTrue("Enable with -e shellRootTests true on a root-authorized device",
                "true".equals(InstrumentationRegistry.getArguments().getString("shellRootTests")));
        Shell.Console console = rootConsole(5);
        console.close();
        assertReleased(console);
    }

    private static Shell.Console rootConsole(int timeout) throws Exception {
        Shell.Console console = new Shell.Console.Builder().useSU().setWatchdogTimeout(timeout).build();
        try {
            CommandResult identity = console.run("id -u");
            assertEquals(0, identity.exitCode);
            assertEquals(Collections.singletonList("0"), identity.stdout);
            return console;
        } catch (Exception | AssertionError failure) {
            console.close();
            throw failure;
        }
    }

    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void assertReleased(Shell.Console console) throws Exception {
        assertTrue(console.isClosed());
        Shell.Interactive shell = (Shell.Interactive) field(console, "shell");
        assertReleased(shell);
        Thread callback = (Thread) field(console, "callbackThread");
        callback.join(3000);
        assertFalse("Root callback thread leaked", callback.isAlive());
    }

    private static void assertReleased(Shell.Interactive shell) throws Exception {
        Process process = (Process) field(shell, "process");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (true) {
            try {
                process.exitValue();
                break;
            } catch (IllegalThreadStateException running) {
                assertTrue("Root client process leaked", System.nanoTime() < deadline);
                Thread.sleep(10);
            }
        }
        for (String name : new String[]{"stdout", "stderr"}) {
            Thread reader = (Thread) field(shell, name);
            reader.join(3000);
            assertFalse("Root " + name + " reader leaked", reader.isAlive());
        }
        assertNull("Root watchdog retained", field(shell, "watchdog"));
    }

    private static int shellPid(Shell.Console console) {
        CommandResult result = console.run("echo $$");
        assertEquals(0, result.exitCode);
        int pid = Integer.parseInt(result.stdout.get(0));
        assertTrue(pid > 0);
        return pid;
    }

    private static File pidFile() throws Exception {
        return File.createTempFile("root-shell-child-", ".pid",
                InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir());
    }

    private static void killTestProcesses(Shell.Console control, int parentPid, File childPidFile)
            throws Exception {
        String command = "kill -9 " + parentPid;
        if (childPidFile.length() > 0) {
            try (BufferedReader reader = new BufferedReader(new FileReader(childPidFile))) {
                int childPid = Integer.parseInt(reader.readLine());
                assertTrue(childPid > 0);
                command += " " + childPid;
            }
        }
        control.run(command + " 2>/dev/null || true");
    }

    @Test(timeout = 30000) public void rootConsolePreservesStateLargeOutputAndExitStatus() throws Exception {
        Shell.Console console = rootConsole(5);
        try {
            CommandResult state = console.run("shell_test_value=root-retained", "cd /",
                    "echo root-error >&2", "(exit 7)");
            assertEquals(7, state.exitCode);
            assertEquals(Collections.singletonList("root-error"), state.stderr);
            assertEquals(Arrays.asList("root-retained", "/"),
                    console.run("echo \"$shell_test_value\"", "pwd").stdout);
            char[] padding = new char[256 * 1024];
            Arrays.fill(padding, 'x');
            CommandResult large = console.run("true", "echo " + new String(padding));
            assertEquals(0, large.exitCode);
            assertEquals(Collections.singletonList(new String(padding)), large.stdout);
            assertEquals(0, console.run("true").exitCode);
        } finally {
            console.close();
        }
        assertReleased(console);
    }

    @Test(timeout = 30000) public void rootTimeoutRecoversWhenChildRetainsInput() throws Exception {
        try (Shell.Console control = rootConsole(5)) {
            Shell.Console console = rootConsole(1);
            int parentPid = shellPid(console);
            File child = pidFile();
            AtomicReference<CommandResult> result = new AtomicReference<>();
            AtomicReference<Throwable> failure = new AtomicReference<>();
            char[] padding = new char[256 * 1024];
            Arrays.fill(padding, 'x');
            Thread worker = new Thread(() -> {
                try {
                    result.set(console.run("sh -c 'echo $$ > \"" + child.getAbsolutePath()
                            + "\"; exec sleep 60'", "echo " + new String(padding)));
                } catch (Throwable error) {
                    failure.set(error);
                }
            }, "Root blocked-write fixture");
            try {
                worker.start();
                worker.join(7000);
                assertFalse("Root timeout waited for the child", worker.isAlive());
                assertNull(failure.get());
                assertNotNull(result.get());
                assertEquals(ShellExitCode.WATCHDOG_EXIT, result.get().exitCode);
                assertTrue(console.isClosed());
            } finally {
                killTestProcesses(control, parentPid, child);
                worker.join(3000);
                console.close();
                assertTrue(child.delete());
            }
            assertReleased(console);
            assertEquals(0, control.run("true").exitCode);
        }
    }

    @Test(timeout = 30000) public void rootCancellationPreservesInterruptionAndReleasesResources() throws Exception {
        try (Shell.Console control = rootConsole(5)) {
            Shell.Console console = rootConsole(30);
            int parentPid = shellPid(console);
            File started = pidFile();
            AtomicReference<CommandResult> result = new AtomicReference<>();
            AtomicBoolean interrupted = new AtomicBoolean();
            Thread worker = new Thread(() -> {
                result.set(console.run("echo $$ > '" + started.getAbsolutePath() + "'; exec sleep 60"));
                interrupted.set(Thread.currentThread().isInterrupted());
            }, "Root cancellation fixture");
            try {
                worker.start();
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (started.length() == 0 && System.nanoTime() < deadline) Thread.sleep(10);
                assertTrue("Root command did not start", started.length() > 0);
                worker.interrupt();
                worker.join(7000);
                assertFalse("Root cancellation stalled", worker.isAlive());
                assertTrue(interrupted.get());
                assertNotNull(result.get());
                assertEquals(ShellExitCode.WATCHDOG_EXIT, result.get().exitCode);
            } finally {
                killTestProcesses(control, parentPid, started);
                worker.join(3000);
                console.close();
                assertTrue(started.delete());
            }
            assertReleased(console);
        }
    }

    @Test(timeout = 30000) public void rootStreamingUsesNoWatchdogAndReleasesReaders() throws Exception {
        List<String> lines = new CopyOnWriteArrayList<>();
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger exit = new AtomicInteger();
        Shell.Interactive shell = new Shell.Builder().useSU().setOnStdoutLineListener(lines::add)
                .addCommand("id -u; echo root-first; echo root-second").open();
        try {
            shell.addCommand(new String[]{"true"}, 1, (code, status, output) -> {
                exit.set(status);
                done.countDown();
            });
            assertTrue(done.await(10, TimeUnit.SECONDS));
            assertEquals(0, exit.get());
            assertEquals(Arrays.asList("0", "root-first", "root-second"), lines);
            assertNull(field(shell, "watchdog"));
        } finally {
            shell.close();
        }
        assertReleased(shell);
    }
}
