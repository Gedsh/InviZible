package com.jrummyapps.android.shell;

/** Test-only failure injection without retaining an unused production close-listener API. */
public final class ShellTestFixtures {
    private ShellTestFixtures() {}

    public static Shell.Console failingCloseConsole(Runnable onClose) throws ShellNotFoundException {
        return new Shell.Console(new Shell.Console.Builder().setWatchdogTimeout(1)) {
            @Override public synchronized void close() {
                super.close();
                onClose.run();
            }
        };
    }
    public static Shell.Console consoleWithShell(String executable) throws ShellNotFoundException {
        Shell.Console.Builder builder = new Shell.Console.Builder().setWatchdogTimeout(1);
        builder.shell = executable;
        return builder.build();
    }
}
