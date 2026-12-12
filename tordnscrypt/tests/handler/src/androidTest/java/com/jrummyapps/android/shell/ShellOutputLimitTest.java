package com.jrummyapps.android.shell;

import android.os.Handler;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** Real finite shell output, no root or network access. */
@RunWith(AndroidJUnit4.class)
public final class ShellOutputLimitTest {
    private static Object field(Class<?> type, Object target, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static Shell.Interactive shell(Shell.Console console) throws Exception {
        return (Shell.Interactive) field(Shell.Console.class, console, "shell");
    }

    private static void assertReleased(Shell.Interactive shell) throws Exception {
        assertFalse(shell.isRunning());
        Process process = (Process) field(Shell.Interactive.class, shell, "process");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (true) {
            try {
                process.exitValue();
                break;
            } catch (IllegalThreadStateException running) {
                assertTrue("Shell process leaked", System.nanoTime() < deadline);
                Thread.sleep(10);
            }
        }
        for (String name : new String[]{"stdout", "stderr"}) {
            Thread reader = (Thread) field(Shell.Interactive.class, shell, name);
            reader.join(3000);
            assertFalse(name + " reader leaked", reader.isAlive());
        }
        assertNull(field(Shell.Interactive.class, shell, "buffer"));
        assertNull(field(Shell.Interactive.class, shell, "watchdog"));
    }

    private static void assertReleased(Shell.Console console) throws Exception {
        assertTrue(console.isClosed());
        assertReleased(shell(console));
        Thread callback = (Thread) field(Shell.Console.class, console, "callbackThread");
        callback.join(3000);
        assertFalse("Callback thread leaked", callback.isAlive());
    }

    private static void assertOverflow(CommandResult result) {
        assertEquals(ShellExitCode.OUTPUT_LIMIT_EXCEEDED, result.exitCode);
        assertTrue("Partial stdout escaped", result.stdout.isEmpty());
        assertTrue("Partial stderr escaped", result.stderr.isEmpty());
    }

    private static void checkOverflow(String command) throws Exception {
        Shell.Console console = new Shell.Console.Builder().setWatchdogTimeout(10).build();
        try {
            assertOverflow(console.run("echo partial; echo partial-error >&2", command));
            assertTrue(console.isClosed());
            assertEquals(ShellExitCode.SHELL_DIED, console.run("echo must-not-run").exitCode);
        } finally {
            console.close();
        }
        assertReleased(console);
    }

    private static String printChars(int chars, boolean stderr) {
        return "printf '%" + chars + "s\\n' ''" + (stderr ? " >&2" : "");
    }

    private static String printLines(int count, boolean stderr) {
        return "i=0; while [ \"$i\" -lt " + count
                + " ]; do echo" + (stderr ? " >&2" : "") + "; i=$((i+1)); done";
    }

    @Test(timeout = 20000) public void stdoutCharacterOverflowDiscardsAllOutput() throws Exception {
        checkOverflow(printChars(Shell.MAX_OUTPUT_CHARS + 1, false));
    }

    @Test(timeout = 20000) public void stderrCharacterOverflowDiscardsAllOutput() throws Exception {
        checkOverflow(printChars(Shell.MAX_OUTPUT_CHARS + 1, true));
    }

    @Test(timeout = 20000) public void stdoutAndStderrShareCharacterBudget() throws Exception {
        checkOverflow(printChars(600_000, false) + "; " + printChars(600_000, true));
    }

    @Test(timeout = 20000) public void emptyStdoutLinesCannotBypassLimit() throws Exception {
        checkOverflow(printLines(Shell.MAX_OUTPUT_LINES + 1, false));
    }

    @Test(timeout = 20000) public void emptyStderrLinesCannotBypassLimit() throws Exception {
        checkOverflow(printLines(Shell.MAX_OUTPUT_LINES + 1, true));
    }

    @Test(timeout = 20000) public void unterminatedLineCannotGrowWithoutBound() throws Exception {
        checkOverflow("printf '%" + (Shell.MAX_OUTPUT_CHARS + 65) + "s' ''");
    }

    @Test(timeout = 20000) public void exactLimitsAndFollowingCommandsSucceed() throws Exception {
        Shell.Console console = new Shell.Console.Builder().setWatchdogTimeout(10).build();
        try {
            // No newline: the marker shares the final output line.
            CommandResult chars = console.run("printf '%" + Shell.MAX_OUTPUT_CHARS + "s' ''");
            assertEquals(0, chars.exitCode);
            assertEquals(1, chars.stdout.size());
            assertEquals(Shell.MAX_OUTPUT_CHARS, chars.stdout.get(0).length());
            CommandResult lines = console.run(printLines(Shell.MAX_OUTPUT_LINES, false));
            assertEquals(0, lines.exitCode);
            assertEquals(Shell.MAX_OUTPUT_LINES, lines.stdout.size());
            assertTrue(lines.stdout.stream().allMatch(String::isEmpty));
            assertEquals(Collections.singletonList("next"), console.run("echo next").stdout);
        } finally {
            console.close();
        }
        assertReleased(console);
    }

    @Test(timeout = 20000) public void overflowCompletesActiveAndQueuedCommandsOnce() throws Exception {
        Shell.Interactive shell = new Shell.Builder().setWatchdogTimeout(10).open();
        CountDownLatch done = new CountDownLatch(2);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger queued = new AtomicInteger();
        AtomicInteger callbacks = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try {
            synchronized (shell) {
                shell.addCommand(new String[]{printChars(Shell.MAX_OUTPUT_CHARS + 1, false)}, 1,
                        (code, exit, output) -> {
                            try {
                                assertTrue(output.isEmpty());
                                active.set(exit);
                            } catch (Throwable error) {
                                failure.set(error);
                            } finally {
                                callbacks.incrementAndGet();
                                done.countDown();
                            }
                        });
                shell.addCommand(new String[]{"echo must-not-run"}, 2, (code, exit, output) -> {
                    queued.set(exit);
                    callbacks.incrementAndGet();
                    done.countDown();
                });
            }
            assertTrue(done.await(10, TimeUnit.SECONDS));
            assertNull(failure.get());
            assertEquals(ShellExitCode.OUTPUT_LIMIT_EXCEEDED, active.get());
            assertEquals(ShellExitCode.SHELL_DIED, queued.get());
        } finally {
            shell.close();
        }
        assertEquals(2, callbacks.get());
        assertReleased(shell);
    }

    @Test(timeout = 20000) public void stalledHandlerCannotQueueUnlimitedStderr() throws Exception {
        Shell.Console console = new Shell.Console.Builder().setWatchdogTimeout(10).build();
        Thread callback = (Thread) field(Shell.Console.class, console, "callbackThread");
        Handler handler = new Handler(((android.os.HandlerThread) callback).getLooper());
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<CommandResult> result = new AtomicReference<>();
        Thread worker = new Thread(() -> result.set(console.run(
                printLines(Shell.MAX_OUTPUT_LINES + 1, true))));
        try {
            assertTrue(handler.post(() -> {
                blocked.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertTrue(blocked.await(3, TimeUnit.SECONDS));
            worker.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (shell(console).isRunning() && System.nanoTime() < deadline) Thread.sleep(10);
            assertFalse("Output limit waited for queued callbacks", shell(console).isRunning());
            release.countDown();
            worker.join(5000);
            assertFalse(worker.isAlive());
            assertNotNull(result.get());
            assertOverflow(result.get());
        } finally {
            release.countDown();
            worker.interrupt();
            worker.join(3000);
            console.close();
        }
        assertReleased(console);
    }

    @Test(timeout = 20000) public void streamingHasNoAggregateOutputLimit() throws Exception {
        AtomicInteger lines = new AtomicInteger();
        Shell.Interactive shell = new Shell.Builder().setWatchdogTimeout(10)
                .setOnStdoutLineListener(line -> lines.incrementAndGet())
                .addCommand("i=0; while [ \"$i\" -lt 300 ]; do printf '%4096s\\n' ''; i=$((i+1)); done")
                .addCommand(printLines(Shell.MAX_OUTPUT_LINES + 1, false))
                .open();
        try {
            assertTrue(shell.waitForIdle());
            assertTrue(shell.isRunning());
            assertEquals(300 + Shell.MAX_OUTPUT_LINES + 1, lines.get());
            assertNull(field(Shell.Interactive.class, shell, "buffer"));
        } finally {
            shell.close();
        }
        assertReleased(shell);
    }

    @Test(timeout = 20000) public void readerPreservesUnicodeLineEndingsAndFinalPartialLine() throws Exception {
        Shell.Console console = new Shell.Console.Builder().setWatchdogTimeout(10).build();
        try {
            CommandResult result = console.run("printf 'домен\\r\\n東京\\r\\r\\n\\n最後'");
            assertEquals(0, result.exitCode);
            assertEquals(Arrays.asList("домен", "東京", "", "", "最後"), result.stdout);
            assertEquals(Collections.singletonList("next"), console.run("echo next").stdout);
        } finally {
            console.close();
        }
        assertReleased(console);
    }
}
