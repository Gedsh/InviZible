package pan.alexander.tordnscrypt.utils.root;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.jrummyapps.android.shell.CommandResult;
import com.jrummyapps.android.shell.Shell;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Exercises the vendored shell with real non-root processes and no network access. */
@RunWith(AndroidJUnit4.class)
public final class ShellRuntimeTest {
    @Test public void oneShotShellReturnsOutputAndExitCode() {
        CommandResult result = Shell.SH.run("echo shell-ok");
        assertEquals(0, result.exitCode);
        assertEquals(Collections.singletonList("shell-ok"), result.stdout);
    }

    @Test public void consoleSurvivesNonzeroExitAndCapturesStderr() throws Exception {
        try (Shell.Console console = new Shell.Console.Builder().useSH()
                .setWantStderr(true).setWatchdogTimeout(5).build()) {
            CommandResult failure = console.run("(echo shell-error >&2; exit 7)");
            assertEquals(7, failure.exitCode);
            assertEquals(Collections.singletonList("shell-error"), failure.stderr);

            CommandResult success = console.run("echo recovered");
            assertEquals(0, success.exitCode);
            assertEquals(Collections.singletonList("recovered"), success.stdout);
        }
    }

    @Test public void interactiveShellDeliversCommandCallback() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicInteger commandCode = new AtomicInteger(-1);
        AtomicInteger exitCode = new AtomicInteger(-1);
        AtomicReference<List<String>> output = new AtomicReference<>();
        Shell.Interactive shell = new Shell.Builder().useSH().setAutoHandler(false)
                .setWatchdogTimeout(5).open();
        try {
            shell.addCommand("echo callback-ok", 42, (code, exit, lines) -> {
                commandCode.set(code);
                exitCode.set(exit);
                output.set(lines);
                done.countDown();
            });
            assertTrue("Command callback timed out", done.await(10, TimeUnit.SECONDS));
            assertEquals(42, commandCode.get());
            assertEquals(0, exitCode.get());
            assertEquals(Collections.singletonList("callback-ok"), output.get());
        } finally {
            shell.close();
        }
    }

    @Test public void consolesCanCloseAndReopen() throws Exception {
        for (int i = 0; i < 3; i++) {
            Shell.Console console = new Shell.Console.Builder().useSH().setWatchdogTimeout(5).build();
            try {
                assertEquals(0, console.run("true").exitCode);
            } finally {
                console.close();
            }
            assertTrue(console.isClosed());
        }
    }
}
