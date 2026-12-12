package pan.alexander.tordnscrypt.utils.root;

import android.os.Handler;
import android.os.HandlerThread;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.jrummyapps.android.shell.CommandResult;
import com.jrummyapps.android.shell.Shell;
import com.jrummyapps.android.shell.ShellExitCode;
import com.jrummyapps.android.shell.ShellNotFoundException;
import com.jrummyapps.android.shell.ShellTestFixtures;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.DataOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** Real processes, bounded waits, no root or network access. */
@RunWith(AndroidJUnit4.class)
public final class ShellLifecycleTest {
    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void assertReleased(Shell.Interactive shell) throws Exception {
        assertFalse(shell.isRunning());
        Process process = (Process) field(shell, "process");
        process.waitFor();
        for (String name : new String[]{"stdout", "stderr"}) {
            Thread reader = (Thread) field(shell, name);
            reader.join(3000);
            assertFalse(name + " reader leaked", reader.isAlive());
        }
        assertNull("Watchdog executor retained", field(shell, "watchdog"));
    }

    @Test(timeout = 15000) public void shellDeathCompletesCurrentAndQueuedCommandsWithoutWatchdog() throws Exception {
        Shell.Interactive shell = new Shell.Builder().open();
        CountDownLatch done = new CountDownLatch(2);
        AtomicInteger callbacks = new AtomicInteger();
        AtomicInteger failures = new AtomicInteger();
        Shell.OnCommandResultListener listener = (code, exit, output) -> {
            if (exit == ShellExitCode.SHELL_DIED && output != null) failures.incrementAndGet();
            callbacks.incrementAndGet();
            done.countDown();
        };
        try {
            shell.addCommand(new String[]{"exit"}, 1, listener);
            shell.addCommand(new String[]{"echo must-not-run"}, 2, listener);
            assertTrue(done.await(5, TimeUnit.SECONDS));
            assertTrue(shell.waitForIdle());
            assertEquals(2, failures.get());
        } finally {
            shell.close();
        }
        assertEquals("Duplicate terminal callbacks", 2, callbacks.get());
        assertReleased(shell);
    }

    @Test(timeout = 15000) public void watchdogCompletesWithoutHandlerAndReleasesResources() throws Exception {
        Shell.Interactive shell = new Shell.Builder().setWatchdogTimeout(1).open();
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger exit = new AtomicInteger();
        try {
            shell.addCommand(new String[]{"exec sleep 60"}, 1, (code, status, output) -> {
                exit.set(status);
                done.countDown();
            });
            assertTrue(done.await(5, TimeUnit.SECONDS));
            assertEquals(ShellExitCode.WATCHDOG_EXIT, exit.get());
        } finally {
            shell.close();
        }
        assertReleased(shell);
    }

    @Test(timeout = 15000) public void watchdogDoesNotWaitForChildHoldingOutputPipes() throws Exception {
        AtomicInteger childPid = new AtomicInteger();
        CountDownLatch started = new CountDownLatch(1);
        Shell.Interactive shell = new Shell.Builder().setWatchdogTimeout(1)
                .setOnStdoutLineListener(line -> {
                    childPid.set(Integer.parseInt(line));
                    started.countDown();
                }).open();
        CountDownLatch done = new CountDownLatch(1);
        try {
            shell.addCommand(new String[]{"sleep 60 & echo $!; wait"}, 1,
                    (code, status, output) -> done.countDown());
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertTrue("Timeout blocked by inherited output pipes", done.await(5, TimeUnit.SECONDS));
            shell.close();
            assertReleased(shell);
        } finally {
            if (childPid.get() > 0) android.os.Process.sendSignal(childPid.get(), 9);
            shell.close();
        }
    }

    @Test(timeout = 15000) public void watchdogUnblocksFullInputPipe() throws Exception {
        Shell.Interactive shell = new Shell.Builder().setWatchdogTimeout(1).open();
        Process process = (Process) field(shell, "process");
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger callbacks = new AtomicInteger();
        AtomicInteger exit = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        char[] padding = new char[256 * 1024];
        Arrays.fill(padding, 'x');
        Thread writer = new Thread(() -> {
            try {
                shell.addCommand(new String[]{"exec sleep 60", "echo " + new String(padding)},
                        1, (code, status, output) -> {
                            exit.set(status);
                            callbacks.incrementAndGet();
                            done.countDown();
                        });
            } catch (Throwable error) {
                failure.set(error);
            }
        }, "Blocked shell writer fixture");
        try {
            writer.start();
            assertTrue("Watchdog blocked behind stdin write", done.await(5, TimeUnit.SECONDS));
            writer.join(3000);
            assertFalse("Writer leaked", writer.isAlive());
            assertNull(failure.get());
            assertEquals(ShellExitCode.WATCHDOG_EXIT, exit.get());
        } finally {
            // Bypass the shell monitor so a failing regression can still release the pipe.
            process.destroy();
            writer.join(3000);
            shell.close();
        }
        assertEquals("Duplicate terminal callbacks", 1, callbacks.get());
        assertReleased(shell);
    }

    @Test(timeout = 15000) public void completedCommandDeadlineCannotKillNextCommand() throws Exception {
        Shell.Interactive shell = new Shell.Builder().setWatchdogTimeout(30).open();
        AtomicReference<Runnable> firstDeadline = new AtomicReference<>();
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1) {
            @Override public ScheduledFuture<?> schedule(Runnable task, long delay, TimeUnit unit) {
                firstDeadline.compareAndSet(null, task);
                return super.schedule(task, delay, unit);
            }
        };
        Field watchdog = Shell.Interactive.class.getDeclaredField("watchdog");
        watchdog.setAccessible(true);
        watchdog.set(shell, executor);
        CountDownLatch firstDone = new CountDownLatch(1);
        AtomicInteger secondCallbacks = new AtomicInteger();
        AtomicInteger secondExit = new AtomicInteger();
        try {
            shell.addCommand(new String[]{"true"}, 1, (code, status, output) -> firstDone.countDown());
            assertTrue(firstDone.await(5, TimeUnit.SECONDS));
            shell.addCommand(new String[]{"exec sleep 60"}, 2, (code, status, output) -> {
                secondExit.set(status);
                secondCallbacks.incrementAndGet();
            });
            // Execute even though cancellation succeeded, simulating an already dispatched deadline.
            assertNotNull(firstDeadline.get());
            firstDeadline.get().run();
            assertTrue("Stale deadline killed the next command", shell.isRunning());
            assertEquals(0, secondCallbacks.get());
        } finally {
            shell.kill();
            shell.close();
            executor.shutdownNow();
        }
        assertEquals(1, secondCallbacks.get());
        assertEquals(ShellExitCode.SHELL_DIED, secondExit.get());
        assertTrue("Watchdog thread leaked", executor.awaitTermination(3, TimeUnit.SECONDS));
        assertReleased(shell);
    }

    @Test(timeout = 20000) public void childRetainingInputCannotBlockSubmissionOrTimeout() throws Exception {
        File pidFile = File.createTempFile("shell-child-", ".pid",
                InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir());
        Shell.Interactive shell = new Shell.Builder().setWatchdogTimeout(1).open();
        Process process = (Process) field(shell, "process");
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger callbacks = new AtomicInteger();
        AtomicInteger exit = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        char[] padding = new char[256 * 1024];
        Arrays.fill(padding, 'x');
        Thread writer = new Thread(() -> {
            try {
                shell.addCommand(new String[]{
                        "sh -c 'echo $$ > \"" + pidFile.getAbsolutePath() + "\"; exec sleep 60'",
                        "echo " + new String(padding)}, 1, (code, status, output) -> {
                            exit.set(status);
                            callbacks.incrementAndGet();
                            done.countDown();
                        });
            } catch (Throwable error) {
                failure.set(error);
            }
        }, "Child shell writer fixture");
        try {
            writer.start();
            assertTrue("Child retaining stdin blocked timeout", done.await(5, TimeUnit.SECONDS));
            writer.join(3000);
            assertFalse("Writer leaked", writer.isAlive());
            assertNull(failure.get());
            assertEquals(ShellExitCode.WATCHDOG_EXIT, exit.get());
            shell.close();
            assertEquals("Duplicate terminal callbacks", 1, callbacks.get());
            assertNull("Watchdog retained after timeout", field(shell, "watchdog"));
        } finally {
            if (pidFile.length() > 0) {
                try (BufferedReader reader = new BufferedReader(new FileReader(pidFile))) {
                    android.os.Process.sendSignal(Integer.parseInt(reader.readLine()), 9);
                }
            }
            process.destroy();
            writer.join(3000);
            shell.close();
            assertTrue("Child PID fixture retained", pidFile.delete());
        }
        assertReleased(shell);
    }

    @Test(timeout = 15000) public void failedWriteCompletesWithoutWaitingForWatchdog() throws Exception {
        Shell.Interactive shell = new Shell.Builder().open();
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger exit = new AtomicInteger();
        try {
            ((DataOutputStream) field(shell, "stdin")).close();
            shell.addCommand(new String[]{"echo must-not-run"}, 1, (code, status, output) -> {
                exit.set(status);
                done.countDown();
            });
            assertTrue(done.await(5, TimeUnit.SECONDS));
            assertEquals(ShellExitCode.SHELL_DIED, exit.get());
        } finally {
            shell.close();
        }
        assertReleased(shell);
    }

    @Test(timeout = 15000) public void stoppedHandlerCannotLoseCompletionOrLeakCallbackCount() throws Exception {
        HandlerThread thread = new HandlerThread("Stopped shell callback fixture");
        thread.start();
        Handler handler = new Handler(thread.getLooper());
        thread.quit();
        thread.join(3000);
        assertFalse(thread.isAlive());
        Shell.Builder builder = new Shell.Builder();
        Field handlerField = Shell.Builder.class.getDeclaredField("handler");
        handlerField.setAccessible(true);
        handlerField.set(builder, handler);
        Shell.Interactive shell = builder.open();
        CountDownLatch done = new CountDownLatch(1);
        try {
            shell.addCommand(new String[]{"true"}, 1, (code, exit, output) -> done.countDown());
            assertTrue(done.await(5, TimeUnit.SECONDS));
            assertTrue(shell.waitForIdle());
            assertEquals(0, field(shell, "callbacks"));
        } finally {
            shell.close();
        }
        assertReleased(shell);
    }

    @Test(timeout = 15000) public void cancellingConsoleCommandPreservesInterruptionAndClosesShell() throws Exception {
        Shell.Console console = new Shell.Console.Builder().setWatchdogTimeout(30).build();
        Shell.Interactive shell = (Shell.Interactive) field(console, "shell");
        AtomicBoolean interrupted = new AtomicBoolean();
        AtomicReference<CommandResult> result = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            result.set(console.run("exec sleep 60"));
            interrupted.set(Thread.currentThread().isInterrupted());
        });
        try {
            worker.start();
            for (int i = 0; i < 100 && field(shell, "command") == null; i++) Thread.sleep(10);
            assertNotNull(field(shell, "command"));
            worker.interrupt();
            worker.join(5000);
            assertFalse("Cancelled command still waiting", worker.isAlive());
            assertTrue(interrupted.get());
            assertEquals(ShellExitCode.WATCHDOG_EXIT, result.get().exitCode);
            assertTrue(console.isClosed());
        } finally {
            worker.interrupt();
            shell.kill();
            worker.join(3000);
            console.close();
        }
        assertReleased(shell);
        Thread callback = (Thread) field(console, "callbackThread");
        callback.join(3000);
        assertFalse("Console callback thread leaked", callback.isAlive());
    }

    @Test(timeout = 15000) public void cancellationCannotPublishStderrWhileCallbackStillAppends() throws Exception {
        Shell.Console console = new Shell.Console.Builder().setWatchdogTimeout(30).build();
        Shell.Interactive shell = (Shell.Interactive) field(console, "shell");
        Thread callbackThread = (Thread) field(console, "callbackThread");
        CountDownLatch appending = new CountDownLatch(1);
        CountDownLatch releaseAppend = new CountDownLatch(1);
        CountDownLatch published = new CountDownLatch(1);
        AtomicReference<CommandResult> result = new AtomicReference<>();
        AtomicReference<List<String>> publishedStderr = new AtomicReference<>();
        AtomicBoolean interrupted = new AtomicBoolean();
        List<String> blockingStderr = new ArrayList<String>() {
            @Override public boolean add(String line) {
                appending.countDown();
                try {
                    if (!releaseAppend.await(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("Stderr fixture was not released");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
                return super.add(line);
            }
        };
        Thread worker = new Thread(() -> {
            CommandResult commandResult = console.run("echo late-stderr >&2; exec sleep 60");
            result.set(commandResult);
            publishedStderr.set(new ArrayList<>(commandResult.stderr));
            interrupted.set(Thread.currentThread().isInterrupted());
            published.countDown();
        });
        try {
            Field stderr = Shell.Console.class.getDeclaredField("stderr");
            stderr.setAccessible(true);
            // Hold submission until run() has installed its buffer, then inject the controlled append.
            synchronized (shell) {
                worker.start();
                boolean installed = false;
                for (int i = 0; i < 100; i++) {
                    synchronized (callbackThread) {
                        if (stderr.get(console) != null) {
                            stderr.set(console, blockingStderr);
                            installed = true;
                            break;
                        }
                    }
                    Thread.sleep(10);
                }
                assertTrue("Command buffer was not initialized", installed);
            }
            assertTrue("Stderr callback did not start", appending.await(5, TimeUnit.SECONDS));
            worker.interrupt();
            assertFalse("Result published while stderr callback was still appending",
                    published.await(1500, TimeUnit.MILLISECONDS));
            releaseAppend.countDown();
            assertTrue(published.await(5, TimeUnit.SECONDS));
            worker.join(3000);
            callbackThread.join(3000);
            assertFalse(worker.isAlive());
            assertFalse(callbackThread.isAlive());
            assertTrue(interrupted.get());
            assertEquals(ShellExitCode.WATCHDOG_EXIT, result.get().exitCode);
            assertEquals(publishedStderr.get(), result.get().stderr);
            assertEquals(java.util.Collections.singletonList("late-stderr"), result.get().stderr);
            assertNull(field(console, "stderr"));
            assertReleased(shell);
        } finally {
            releaseAppend.countDown();
            worker.interrupt();
            shell.kill();
            worker.join(3000);
            console.close();
        }
    }

    @Test(timeout = 15000) public void consoleDeathReturnsFailureAndClosedConsoleRejectsFurtherCommands() throws Exception {
        try (Shell.Console console = new Shell.Console.Builder().setWatchdogTimeout(5).build()) {
            assertEquals(ShellExitCode.SHELL_DIED, console.run("exit").exitCode);
            assertTrue(console.isClosed());
            assertEquals(ShellExitCode.SHELL_DIED, console.run("echo must-not-run").exitCode);
        }
    }

    @Test(timeout = 15000) public void watchdogExecutorIsReusedAndHasNoIdleTimeoutTasks() throws Exception {
        try (Shell.Console console = new Shell.Console.Builder().setWatchdogTimeout(5).build()) {
            Shell.Interactive shell = (Shell.Interactive) field(console, "shell");
            ScheduledThreadPoolExecutor executor = (ScheduledThreadPoolExecutor) field(shell, "watchdog");
            for (int i = 0; i < 10; i++) {
                assertEquals(0, console.run("true").exitCode);
                assertSame(executor, field(shell, "watchdog"));
                synchronized (shell) {
                    assertTrue("Idle shell still schedules callbacks", executor.getQueue().isEmpty());
                }
            }
        }
    }

    @Test(timeout = 15000) public void gracefulCloseDeadlineTerminatesBlockedExitTrap() throws Exception {
        File marker = File.createTempFile("shell-exit-trap-", ".txt",
                InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir());
        Shell.Interactive shell = new Shell.Builder().setWatchdogTimeout(5).open();
        try {
            shell.addCommand(new String[]{"trap 'echo closing > \"" + marker.getAbsolutePath()
                    + "\"; read exit_signal' EXIT"}, 1, null);
            assertTrue(shell.waitForIdle());
            assertTrue(shell.isIdle());
            long start = System.nanoTime();
            shell.close();
            assertTrue("Graceful close exceeded its deadline",
                    System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5));
            assertTrue("Exit trap did not run", marker.length() > 0);
        } finally {
            shell.kill();
            shell.close();
            assertTrue(marker.delete());
        }
        assertReleased(shell);
    }

    @Test(timeout = 15000) public void streamingShellDeliversLinesWithoutResultBufferOrWatchdog() throws Exception {
        CountDownLatch lines = new CountDownLatch(2);
        AtomicInteger received = new AtomicInteger();
        AtomicReference<Thread> listenerThread = new AtomicReference<>();
        Shell.Interactive shell = new Shell.Builder().setOnStdoutLineListener(line -> {
            listenerThread.set(Thread.currentThread());
            if (line.equals("first") || line.equals("second")) received.incrementAndGet();
            lines.countDown();
        }).addCommand("echo first; echo second").open();
        try {
            assertTrue(lines.await(5, TimeUnit.SECONDS));
            assertTrue(shell.waitForIdle());
            assertEquals(2, received.get());
            assertSame(field(shell, "stdout"), listenerThread.get());
            assertEquals(0, field(shell, "callbacks"));
            assertNull(field(shell, "buffer"));
            assertNull(field(shell, "watchdog"));
        } finally {
            shell.close();
        }
        assertReleased(shell);
    }

    @Test(timeout = 15000) public void failedOpenDoesNotLeaveCallbackThreads() throws Exception {
        int before = callbackThreads();
        for (int i = 0; i < 3; i++) {
            try {
                ShellTestFixtures.consoleWithShell("/this-shell-does-not-exist");
                fail("Opening missing executable succeeded");
            } catch (ShellNotFoundException expected) {
                // Failed initialization must release its private callback thread too.
            }
        }
        for (int i = 0; i < 100 && callbackThreads() > before; i++) Thread.sleep(10);
        assertTrue("Failed-open callback threads leaked", callbackThreads() <= before);
    }

    private static int callbackThreads() {
        int count = 0;
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (thread.isAlive() && thread.getName().equals("Shell Callback")) count++;
        }
        return count;
    }
}
