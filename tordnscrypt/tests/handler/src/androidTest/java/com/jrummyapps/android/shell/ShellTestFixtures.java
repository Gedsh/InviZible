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

    public static final class CleanupShell extends Shell.Interactive {
        private final Runnable beforeClose;
        public int closeCalls;
        public int killCalls;

        public CleanupShell(Runnable beforeClose) {
            super(new Shell.Builder(), null);
            this.beforeClose = beforeClose;
        }

        @Override public void close() {
            closeCalls++;
            beforeClose.run();
            super.close();
        }

        @Override public synchronized void kill() {
            killCalls++;
            super.kill();
        }

        public void dispose() {
            super.kill();
            super.close();
        }
    }
}
