/*
 * Copyright (C) 2016 JRummy Apps Inc.
 * Copyright (C) 2012-2015 Jorrit "Chainfire" Jongma
 *
 * Modified for InviZible: AndroidX annotations, app-used API subset,
 * command completion and resource lifecycle fixes.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.jrummyapps.android.shell;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.WorkerThread;

import java.io.Closeable;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Class providing functionality to execute commands in a (root) shell
 */
public class Shell {

  static final int MAX_OUTPUT_CHARS = 1024 * 1024;
  static final int MAX_OUTPUT_LINES = 8192;

  static final String[] AVAILABLE_TEST_COMMANDS = new String[]{"echo -BOC-", "id"};

  /**
   * See if the shell is alive, and if so, check the UID
   *
   * @param stdout
   *     Standard output from running AVAILABLE_TEST_COMMANDS
   * @param checkForRoot
   *     true if we are expecting this shell to be running as root
   * @return true on success, false on error
   */
  static boolean parseAvailableResult(List<String> stdout, boolean checkForRoot) {
    if (stdout == null) {
      return false;
    }

    // this is only one of many ways this can be done
    boolean echoSeen = false;

    for (String line : stdout) {
      if (line.contains("uid=")) {
        // id command is working, let's see if we are actually root
        return !checkForRoot || line.contains("uid=0");
      } else if (line.contains("-BOC-")) {
        // if we end up here, at least the su command starts some kind of shell, let's hope it has root privileges -
        // no way to know without additional native binaries
        echoSeen = true;
      }
    }

    return echoSeen;
  }

  /**
   * Shared persistent root console used by root commands, module startup, ARP and NFLOG management.
   */
  public static class SU {

    private static volatile Console console;

    /**
     * <p>The {@link Console} is used to keep the shell open for long periods of time so a new shell does not need to
     * be created each time you run a command. Because this shell remains open, any commands sent to execute on it may
     * need to wait for previous commands to finish. If you need to execute long running commands consider building
     * your own interactive shell using {@link Builder} or {@link Console.Builder}.</p>
     *
     * @return The {@link Console} instance for running commands in a root shell.
     * @throws ShellNotFoundException
     */
    @WorkerThread
    public static Console getConsole() throws ShellNotFoundException {
      if (console == null || console.isClosed()) {
        synchronized (SU.class) {
          if (console == null || console.isClosed()) {
            console = new Console.Builder().useSU().setWatchdogTimeout(30).build();
          }
        }
      }
      return console;
    }

    /** Runs commands using the shared persistent root console. */
    @WorkerThread
    public static CommandResult run(@NonNull String... commands) {
      try {
        Console console = SU.getConsole();
        return console.run(commands);
      } catch (ShellNotFoundException e) {
        return new CommandResult(
            Collections.<String>emptyList(), Collections.<String>emptyList(), ShellExitCode.SHELL_NOT_FOUND);
      }
    }

    /**
     * Attempts to deduce if the shell command refers to a su shell
     *
     * @param shell
     *     Shell command to run
     * @return Shell command appears to be su
     */
    private static boolean isSU(@NonNull String shell) {
      // Strip parameters
      int pos = shell.indexOf(' ');
      if (pos >= 0) {
        shell = shell.substring(0, pos);
      }

      // Strip path
      pos = shell.lastIndexOf('/');
      if (pos >= 0) {
        shell = shell.substring(pos + 1);
      }

      return shell.equals("su");
    }

  }

  /**
   * Command result callback, notifies the recipient of the completion of a command block, including the (last) exit
   * code, and the full output
   */
  public interface OnCommandResultListener extends ShellExitCode {

    /**
     * <p>Command result callback</p>
     *
     * <p>Depending on how and on which thread the shell was created, this callback may be executed on one of the
     * gobbler threads. In that case, it is important the callback returns as quickly as possible, as delays in this
     * callback may pause the native process or even result in a deadlock</p>
     *
     * <p>See {@link Shell.Interactive} for threading details</p>
     *
     * @param commandCode
     *     Value previously supplied to addCommand
     * @param exitCode
     *     Exit code of the last command in the block
     * @param output
     *     All output generated by the command block
     */
    void onCommandResult(int commandCode, int exitCode, List<String> output);
  }

  /**
   * Internal class to store command block properties
   */
  private static class Command {

    private static final int ACTIVE = 0;
    private static final int FINISHED = 1;
    private static final int TIMED_OUT = 2;

    private final AtomicInteger completion = new AtomicInteger(ACTIVE);
    private final String[] commands;
    private final int code;
    private final OnCommandResultListener onCommandResultListener;
    private final String marker;

    public Command(String[] commands, int code, OnCommandResultListener onCommandResultListener) {
      this.commands = commands;
      this.code = code;
      this.onCommandResultListener = onCommandResultListener;
      this.marker = UUID.randomUUID().toString();
    }
  }

  /**
   * Builder class for {@link Shell.Interactive}
   */
  public static class Builder {

    private List<Command> commands = new LinkedList<>();
    private StreamGobbler.OnLineListener onStdoutLineListener;
    private StreamGobbler.OnLineListener onStderrLineListener;
    private Handler handler;
    private String shell = "sh";
    private int watchdogTimeout;

    /**
     * <p>Set a custom handler that will be used to post all callbacks to</p>
     *
     * <p>See {@link Shell.Interactive} for further details on threading and handlers</p>
     *
     * @param handler
     *     Handler to use
     * @return This Builder object for method chaining
     */
    private Builder setHandler(Handler handler) {
      this.handler = handler;
      return this;
    }

    /**
     * Set shell binary to use. Usually "sh" or "su", do not use a full path unless you have a good
     * reason to
     *
     * @param shell
     *     Shell to use
     * @return This Builder object for method chaining
     */
    private Builder setShell(String shell) {
      this.shell = shell;
      return this;
    }

    /**
     * Convenience function to set "su" as used shell
     *
     * @return This Builder object for method chaining
     */
    public Builder useSU() {
      return setShell("su");
    }

    /**
     * Add a command to execute
     *
     * @param command
     *     Command to execute
     * @return This Builder object for method chaining
     */
    public Builder addCommand(String command) {
      return addCommand(command, 0, null);
    }

    /**
     * <p>Add a command to execute, with a callback to be called on completion</p>
     *
     * <p>The thread on which the callback executes is dependent on various factors, see {@link Shell.Interactive}
     * for further details</p>
     *
     * @param command
     *     Command to execute
     * @param code
     *     User-defined value passed back to the callback
     * @param onCommandResultListener
     *     Callback to be called on completion
     * @return This Builder object for method chaining
     */
    private Builder addCommand(String command, int code, OnCommandResultListener onCommandResultListener) {
      commands.add(new Command(new String[]{command}, code, onCommandResultListener));
      return this;
    }

    /**
     * <p>Set a callback called for every line output to stdout by the shell</p>
     *
     * <p>The thread on which the callback executes is dependent on various factors, see {@link Shell.Interactive}
     * for further details</p>
     *
     * @param onLineListener
     *     Callback to be called for each line
     * @return This Builder object for method chaining
     */
    public Builder setOnStdoutLineListener(StreamGobbler.OnLineListener onLineListener) {
      this.onStdoutLineListener = onLineListener;
      return this;
    }

    /**
     * <p>Set a callback called for every line output to stderr by the shell</p>
     *
     * <p>The thread on which the callback executes is dependent on various factors, see {@link Shell.Interactive}
     * for further details</p>
     *
     * @param onLineListener
     *     Callback to be called for each line
     * @return This Builder object for method chaining
     */
    private Builder setOnStderrLineListener(StreamGobbler.OnLineListener onLineListener) {
      this.onStderrLineListener = onLineListener;
      return this;
    }

    /**
     * <p>Enable command timeout callback</p>
     *
     * <p>This will invoke the onCommandResult() callback with exitCode WATCHDOG_EXIT if a command takes longer than
     * watchdogTimeout seconds to complete.</p>
     *
     * <p>If a watchdog timeout occurs, it generally means that the Interactive session is out of sync with the shell
     * process. The caller should close the current session and open a new one.</p>
     *
     * @param watchdogTimeout
     *     Timeout, in seconds; 0 to disable
     * @return This Builder object for method chaining
     */
    public Builder setWatchdogTimeout(int watchdogTimeout) {
      this.watchdogTimeout = watchdogTimeout;
      return this;
    }

    /**
     * Construct a {@link Shell.Interactive} instance, and start the shell
     */
    @WorkerThread
    public Interactive open() {
      return new Interactive(this, null);
    }

    /**
     * Construct a {@link Shell.Interactive} instance, try to start the shell, and call onCommandResultListener to
     * report success or failure
     *
     * @param onCommandResultListener
     *     Callback to return shell open status
     */
    @WorkerThread
    private Interactive open(OnCommandResultListener onCommandResultListener) {
      return new Interactive(this, onCommandResultListener);
    }
  }

  /**
   * <p>An interactive shell - initially created with {@link Shell.Builder} - that executes blocks of commands you
   * supply in the background, optionally calling callbacks as each block completes.</p>
   *
   * <p>Though this function uses background threads to gobble stdout and stderr so a deadlock does not occur if the
   * shell produces massive output, the output is still stored in a List, and as such doing something like <em>'ls
   * -lR /'</em> will probably have you run out of memory when using a {@link Shell.OnCommandResultListener}. A
   * work-around is to not supply this callback, but using (only)
   * {@link Shell.Builder#setOnStdoutLineListener(StreamGobbler.OnLineListener)}. This way, an internal buffer will
   * not be created and wasting your memory.</p>
   *
   * <p>Consoles use a private Handler thread. NFLOG streams lines directly on the output reader;
   * callbacks must return promptly so they do not block the shell's output.</p>
   */
  public static class Interactive {

    private final Handler handler;
    final String shell;
    private final List<Command> commands;
    final StreamGobbler.OnLineListener onStdoutLineListener;
    final StreamGobbler.OnLineListener onStderrLineListener;
    private final Object idleSync = new Object();
    private final Object callbackSync = new Object();

    volatile String lastMarkerStdout;
    volatile String lastMarkerStderr;
    volatile Command command;
    private volatile List<String> buffer;
    private int outputChars;
    private int outputLines;
    private volatile boolean idle = true; // read/write only synchronized
    private volatile boolean closed = true;
    private volatile int callbacks;
    volatile int lastExitCode;

    private Process process;
    private DataOutputStream stdin;
    private StreamGobbler stdout;
    private StreamGobbler stderr;
    private ScheduledThreadPoolExecutor watchdog;
    private ScheduledFuture<?> watchdogTask;
    private int endedStreams;
    int watchdogTimeout;

    /**
     * The only way to create an instance: Shell.Builder::open()
     *
     * @param builder
     *     Builder class to take values from
     */
    Interactive(final Builder builder, final OnCommandResultListener onCommandResultListener) {
      shell = builder.shell;
      commands = builder.commands;
      onStdoutLineListener = builder.onStdoutLineListener;
      onStderrLineListener = builder.onStderrLineListener;
      watchdogTimeout = builder.watchdogTimeout;

      handler = builder.handler;

      if (onCommandResultListener != null) {
        // Allow up to 60 seconds for SuperSU/Superuser dialog, then enable the user-specified timeout for all
        // subsequent operations
        watchdogTimeout = 60;
        commands.add(0, new Command(Shell.AVAILABLE_TEST_COMMANDS, 0, new OnCommandResultListener() {

          @Override public void onCommandResult(int commandCode, int exitCode, List<String> output) {
            if ((exitCode == ShellExitCode.SUCCESS) &&
                !Shell.parseAvailableResult(output, Shell.SU.isSU(shell))) {
              // shell is up, but it's brain-damaged
              exitCode = ShellExitCode.SHELL_EXEC_FAILED;
            }
            watchdogTimeout = builder.watchdogTimeout;
            onCommandResultListener.onCommandResult(0, exitCode, output);
          }
        }));
      }

      open();
    }

    /**
     * <p>Add commands to execute, with a callback to be called on completion (of all commands)</p>
     *
     * <p>The thread on which the callback executes is dependent on various factors, see {@link Shell.Interactive}
     * for further details</p>
     *
     * @param commands
     *     Commands to execute
     * @param code
     *     User-defined value passed back to the callback
     * @param resultListener
     *     Callback to be called on completion (of all commands)
     */
    public synchronized void addCommand(@NonNull String[] commands, int code,
                                        @Nullable OnCommandResultListener resultListener) {
      this.commands.add(new Command(commands, code, resultListener));
      runNextCommand();
    }

    /**
     * Run the next command if any and if ready, signals idle state if no commands left
     */
    private void runNextCommand() {
      runNextCommand(true);
    }

    /** One deadline per command; the executor is reused until this shell closes. */
    private void startWatchdog() {
      if (watchdogTimeout == 0) {
        return;
      }
      if (watchdog == null) {
        watchdog = new ScheduledThreadPoolExecutor(1);
        watchdog.setRemoveOnCancelPolicy(true);
      }
      final Command timedCommand = command;
      final Process timedProcess = process;
      watchdogTask = watchdog.schedule(() -> {
        if (timedCommand.completion.compareAndSet(Command.ACTIVE, Command.TIMED_OUT)) {
          // Release a blocked stdin write before acquiring the shell monitor it holds.
          timedProcess.destroy();
          synchronized (Interactive.this) {
            if (command == timedCommand) {
              terminate(ShellExitCode.WATCHDOG_EXIT);
            }
          }
        }
      }, watchdogTimeout, TimeUnit.SECONDS);
    }

    private void stopWatchdog() {
      if (watchdogTask != null) {
        watchdogTask.cancel(false);
        watchdogTask = null;
      }
    }

    /** Called after both output readers have drained, including the final command markers. */
    private synchronized void streamEnded() {
      if (++endedStreams == 2) {
        terminate(ShellExitCode.SHELL_DIED);
      }
    }

    /** Must be called with this shell's monitor held. Complete state before notifying callers. */
    private void terminate(int exitCode) {
      if (command != null) {
        command.completion.compareAndSet(Command.ACTIVE, Command.FINISHED);
        if (command.completion.get() == Command.TIMED_OUT) {
          exitCode = ShellExitCode.WATCHDOG_EXIT;
        }
      }
      closed = true;
      stopWatchdog();
      if (watchdog != null) {
        watchdog.shutdown();
        watchdog = null;
      }
      if (process != null) {
        process.destroy();
      }
      Command failed = command;
      List<String> output = exitCode == ShellExitCode.OUTPUT_LIMIT_EXCEEDED
          ? Collections.emptyList() : buffer;
      List<Command> pending = new ArrayList<>(commands);
      command = null;
      buffer = null;
      commands.clear();
      idle = true;
      if (failed != null) {
        postCallback(failed, exitCode, output);
      }
      for (Command queued : pending) {
        postCallback(queued, ShellExitCode.SHELL_DIED, Collections.emptyList());
      }
      synchronized (idleSync) {
        idleSync.notifyAll();
      }
    }

    /**
     * Run the next command if any and if ready
     *
     * @param notifyIdle
     *     signals idle state if no commands left ?
     */
    private void runNextCommand(boolean notifyIdle) {
      // must always be called from a synchronized method

      boolean running = !closed && isRunning();
      if (!running) {
        terminate(ShellExitCode.SHELL_DIED);
        return;
      }

      if (idle && !commands.isEmpty()) {
        Command command = commands.get(0);
        commands.remove(0);

        buffer = null;
        outputChars = 0;
        outputLines = 0;
        lastExitCode = 0;
        lastMarkerStdout = null;
        lastMarkerStderr = null;

        if (command.commands.length > 0) {
          try {
            if (command.onCommandResultListener != null) {
              // no reason to store the output if we don't have an OnCommandResultListener.
              // user should catch the output with an OnLineListener in this case.
              buffer = new ArrayList<>();
            }

            idle = false;
            this.command = command;
            startWatchdog();
            // Parse the entire block before a child can inherit stdin and stop draining it.
            // Braces preserve shell state; a subshell would lose assignments and directory changes.
            stdin.write("{\n".getBytes("UTF-8"));
            for (String write : command.commands) {
              stdin.write((write + "\n").getBytes("UTF-8"));
            }
            stdin.write(("echo " + command.marker + " $?\n").getBytes("UTF-8"));
            stdin.write(("echo " + command.marker + " >&2\n").getBytes("UTF-8"));
            stdin.write("}\n".getBytes("UTF-8"));
            stdin.flush();
          } catch (IOException e) {
            terminate(ShellExitCode.SHELL_DIED);
          }
        } else {
          postCallback(command, ShellExitCode.SUCCESS, Collections.emptyList());
          runNextCommand(false);
        }
      }

      if (idle && notifyIdle) {
        synchronized (idleSync) {
          idleSync.notifyAll();
        }
      }
    }

    /**
     * Processes a stdout/stderr line containing an end/exitCode marker
     */
    synchronized void processMarker() {
      if (command != null && command.marker.equals(lastMarkerStdout)
          && (command.marker.equals(lastMarkerStderr))) {
        if (!command.completion.compareAndSet(Command.ACTIVE, Command.FINISHED)) {
          terminate(ShellExitCode.WATCHDOG_EXIT);
          return;
        }
        Command completed = command;
        List<String> output = buffer;
        stopWatchdog();
        command = null;
        buffer = null;
        idle = true;
        postCallback(completed, lastExitCode, output);
        runNextCommand();
      }
    }

    /**
     * Process a normal stdout/stderr line
     *
     * @param line
     *     Line to process
     * @param listener
     *     Callback to call or null
     */
    synchronized void processLine(String line, StreamGobbler.OnLineListener listener) {
      if (listener != null) {
        if (handler == null) {
          listener.onLine(line);
        } else {
          dispatchCallback(() -> listener.onLine(line));
        }
      }
    }

    /**
     * Add line to internal buffer
     *
     * @param line
     *     Line to add
     */
    synchronized void addBuffer(String line) {
      if (buffer != null) {
        buffer.add(line);
      }
    }

    /** Called under the shell monitor before retaining output or queuing line callbacks. */
    private boolean reserveOutput(String line) {
      if (buffer == null) {
        return true;
      }
      if (outputLines == MAX_OUTPUT_LINES || line.length() > MAX_OUTPUT_CHARS - outputChars) {
        outputLimitExceeded();
        return false;
      }
      outputLines++;
      outputChars += line.length();
      return true;
    }

    private synchronized void outputLimitExceeded() {
      terminate(ShellExitCode.OUTPUT_LIMIT_EXCEEDED);
    }

    /**
     * Increase callback counter
     */
    private void startCallback() {
      synchronized (callbackSync) {
        callbacks++;
      }
    }

    /**
     * Schedule a callback to run on the appropriate thread
     */
    private void postCallback(final Command completed, final int exitCode, final List<String> output) {
      if (completed.onCommandResultListener != null) {
        dispatchCallback(() -> completed.onCommandResultListener.onCommandResult(
            completed.code, exitCode, output == null ? Collections.emptyList() : output));
      }
    }

    private void dispatchCallback(Runnable callback) {
      if (handler == null) {
        callback.run();
        return;
      }
      startCallback();
      Runnable counted = () -> {
        try {
          callback.run();
        } finally {
          endCallback();
        }
      };
      if (!handler.post(counted)) {
        counted.run();
      }
    }

    /**
     * Decrease callback counter, signals callback complete state when dropped to 0
     */
    void endCallback() {
      synchronized (callbackSync) {
        callbacks--;
        if (callbacks == 0) {
          callbackSync.notifyAll();
        }
      }
    }

    /**
     * Internal call that launches the shell, starts gobbling, and starts executing commands. See
     * {@link Shell.Interactive}
     *
     * @return Opened successfully ?
     */
    private synchronized boolean open() {
      try {
        // setup our process, retrieve stdin stream, and stdout/stderr gobblers
        process = Runtime.getRuntime().exec(shell);
        stdin = new DataOutputStream(process.getOutputStream());
        stdout = new StreamGobbler(process.getInputStream(), new StreamGobbler.OnLineListener() {

          @Override public void onLine(String line) {
            synchronized (Interactive.this) {
              if (command == null) {
                return;
              }

              String contentPart = line;
              String markerPart = null;

              int markerIndex = line.indexOf(command.marker);
              if (markerIndex == 0) {
                contentPart = null;
                markerPart = line;
              } else if (markerIndex > 0) {
                contentPart = line.substring(0, markerIndex);
                markerPart = line.substring(markerIndex);
              }

              if (contentPart != null) {
                if (!reserveOutput(contentPart)) {
                  return;
                }
                addBuffer(contentPart);
                processLine(contentPart, onStdoutLineListener);
              }

              if (markerPart != null) {
                try {
                  lastExitCode = Integer.valueOf(markerPart.substring(command.marker.length() + 1), 10);
                } catch (Exception e) {
                  // this really shouldn't happen
                  e.printStackTrace();
                }
                lastMarkerStdout = command.marker;
                processMarker();
              }
            }
          }
        }, this::streamEnded, this::outputLimitExceeded);
        stderr = new StreamGobbler(process.getErrorStream(), new StreamGobbler.OnLineListener() {

          @Override public void onLine(String line) {
            synchronized (Interactive.this) {
              if (command == null) {
                return;
              }

              String contentPart = line;

              int markerIndex = line.indexOf(command.marker);
              if (markerIndex == 0) {
                contentPart = null;
              } else if (markerIndex > 0) {
                contentPart = line.substring(0, markerIndex);
              }

              if (contentPart != null) {
                if (onStderrLineListener != null && !reserveOutput(contentPart)) {
                  return;
                }
                processLine(contentPart, onStderrLineListener);
              }

              if (markerIndex >= 0) {
                lastMarkerStderr = command.marker;
                processMarker();
              }
            }
          }
        }, this::streamEnded, this::outputLimitExceeded);

        // start gobbling and write our commands to the shell
        stdout.start();
        stderr.start();

        closed = false;

        runNextCommand();

        return true;
      } catch (IOException e) {
        terminate(ShellExitCode.SHELL_WRONG_UID);
        return false;
      }
    }

    /** Finish queued commands unless interrupted, then release the shell and its streams. */
    public void close() {
      boolean completed = waitForIdle();
      boolean interrupted = Thread.interrupted();
      try {
        if (completed && isRunning()) {
          try {
            stdin.write("exit\n".getBytes("UTF-8"));
            stdin.flush();
            for (int attempt = 0; attempt < 100 && isRunning(); attempt++) {
              Thread.sleep(10);
            }
          } catch (InterruptedException e) {
            interrupted = true;
          } catch (IOException ignored) {
            // A failed graceful exit must still release the process and readers.
          }
        }
      } finally {
        kill();
        interrupted |= joinReader(stdout);
        interrupted |= joinReader(stderr);
        if (interrupted) {
          Thread.currentThread().interrupt();
        }
      }
    }

    private boolean joinReader(Thread reader) {
      if (reader == null || reader == Thread.currentThread()) {
        return false;
      }
      try {
        reader.join(1000);
      } catch (InterruptedException e) {
        return true;
      }
      return false;
    }

    /** Abort current and queued commands; also used after cancellation and failed writes. */
    public synchronized void kill() {
      terminate(ShellExitCode.SHELL_DIED);
      if (stdin != null) {
        try {
          stdin.close();
        } catch (IOException ignored) {
        }
      }
    }

    /**
     * Is our shell still running ?
     *
     * @return Shell running ?
     */
    public boolean isRunning() {
      if (closed || process == null) {
        return false;
      }
      try {
        process.exitValue();
        return false;
      } catch (IllegalThreadStateException e) {
        // if this is thrown, we're still running
      }
      return true;
    }

    /**
     * Have all commands completed executing ?
     *
     * @return Shell idle ?
     */
    public synchronized boolean isIdle() {
      if (!isRunning()) {
        terminate(ShellExitCode.SHELL_DIED);
      }
      return idle;
    }

    /**
     * <p>Wait for idle state. As this is a blocking call, you should not call it from the main UI thread. If you do
     * so and debug mode is enabled, this method will intentionally crash your app.</p>
     *
     * <p>If not interrupted, this method will not return until all commands have finished executing. Note that this
     * does not necessarily mean that all the callbacks have fired yet.</p>
     *
     * <p>If no Handler is used, all callbacks will have been executed when this method returns. If a Handler is
     * used, and this method is called from a different thread than associated with the Handler's Looper, all
     * callbacks will have been executed when this method returns as well. If however a Handler is used but this
     * method is called from the same thread as associated with the Handler's Looper, there is no way to know.</p>
     *
     * <p>In practice this means that in most simple cases all callbacks will have completed when this method
     * returns, but if you actually depend on this behavior, you should make certain this is indeed the case.</p>
     *
     * <p>See {@link Shell.Interactive} for further details on threading and handlers</p>
     *
     * @return True if wait complete, false if wait interrupted
     */
    public boolean waitForIdle() {
      if (isRunning()) {
        synchronized (idleSync) {
          while (!idle) {
            try {
              idleSync.wait();
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
              return false;
            }
          }
        }

        if ((handler != null) &&
            (handler.getLooper() != null) &&
            (handler.getLooper() != Looper.myLooper())) {
          // If the callbacks are posted to a different thread than this one, we can wait until all callbacks have
          // called before returning. If we don't use a Handler at all, the callbacks are already called before we
          // get here. If we do use a Handler but we use the same Looper, waiting here would actually block the
          // callbacks from being called

          synchronized (callbackSync) {
            while (callbacks > 0) {
              try {
                callbackSync.wait();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
              }
            }
          }
        }
      }

      return true;
    }

  }

  /**
   * Class that creates an {@link Interactive} shell and handles the callbacks and threads for you.
   */
  public static class Console implements Closeable {

    private Shell.Interactive shell;
    final HandlerThread callbackThread;
    List<String> stdout;
    List<String> stderr;
    int exitCode;
    boolean isCommandRunning;
    private volatile boolean closed;

    private final Shell.OnCommandResultListener commandResultListener = new Shell.OnCommandResultListener() {

      @Override public void onCommandResult(int commandCode, int exitCode, List<String> stdout) {
        synchronized (callbackThread) {
          if (!isCommandRunning) {
            return;
          }
          Console.this.exitCode = exitCode;
          Console.this.stdout = stdout;
          isCommandRunning = false;
          callbackThread.notifyAll();
        }
      }
    };

    Console(Builder builder) throws ShellNotFoundException {
      callbackThread = new HandlerThread("Shell Callback");
      callbackThread.start();
      try {
        isCommandRunning = true;

        Shell.Builder shellBuilder = new Shell.Builder();
        shellBuilder.setShell(builder.shell);
        shellBuilder.setHandler(new Handler(callbackThread.getLooper()));
        shellBuilder.setWatchdogTimeout(builder.watchdogTimeout);

        shellBuilder.setOnStderrLineListener(new StreamGobbler.OnLineListener() {
          @Override public void onLine(String line) {
            synchronized (callbackThread) {
              if (isCommandRunning && stderr != null) {
                stderr.add(line);
              }
            }
          }
        });

        shell = shellBuilder.open(commandResultListener);

        waitForCommandFinished();
        if (exitCode != ShellExitCode.SUCCESS) {
          close();
          throw new ShellNotFoundException("Access was denied or this is not a shell");
        }
      } catch (Exception e) {
        close();
        throw new ShellNotFoundException("Error opening shell '" + builder.shell + "'", e);
      }
    }

    /**
     * Executes the commands in the shell and wait for its termination and return the result.
     *
     * @param commands
     *     The commands to execute.
     * @return The {@link CommandResult}.
     */
    @WorkerThread
    public synchronized CommandResult run(String... commands) {
      if (closed) {
        return new CommandResult(Collections.emptyList(), Collections.emptyList(), ShellExitCode.SHELL_DIED);
      }
      synchronized (callbackThread) {
        isCommandRunning = true;
        stderr = new ArrayList<>();
      }
      shell.addCommand(commands, 0, commandResultListener);
      waitForCommandFinished();
      synchronized (callbackThread) {
        if (exitCode == ShellExitCode.OUTPUT_LIMIT_EXCEEDED) {
          stdout = Collections.emptyList();
          stderr = Collections.emptyList();
        }
        CommandResult result = new CommandResult(stdout, stderr, exitCode);
        stderr = null;
        stdout = null;
        return result;
      }
    }

    /**
     * Closes all resources related to the shell.
     */
    @Override public synchronized void close() {
      if (closed) {
        return;
      }
      closed = true;
      try {
        if (shell != null) {
          shell.close();
        }
      } finally {
        callbackThread.quitSafely();
      }
    }

    /**
     * Check if the shell and callback thread have been closed.
     *
     * @return {@code true} if the {@link Interactive} shell has been closed.
     */
    public boolean isClosed() {
      return closed;
    }

    private void waitForCommandFinished() {
      synchronized (callbackThread) {
        while (isCommandRunning) {
          try {
            callbackThread.wait();
          } catch (InterruptedException e) {
            // Cancel the command instead of ignoring coroutine/thread cancellation.
            isCommandRunning = false;
            exitCode = ShellExitCode.WATCHDOG_EXIT;
            stdout = Collections.emptyList();
            Thread.currentThread().interrupt();
            break;
          }
        }
      }
      if (exitCode == ShellExitCode.WATCHDOG_EXIT || exitCode == ShellExitCode.SHELL_DIED
          || exitCode == ShellExitCode.OUTPUT_LIMIT_EXCEEDED) {
        close();
      }
    }

    /**
     * Create a {@link Console} for running commands in an {@link Interactive} shell.
     */
    public static class Builder {

      String shell = "sh";
      int watchdogTimeout;

      /**
       * Set shell binary to use. Usually "sh" or "su", do not use a full path unless you have a good
       * reason to
       *
       * @param shell
       *     Shell to use
       * @return This Builder object for method chaining
       */
      private Builder setShell(String shell) {
        this.shell = shell;
        return this;
      }

      /**
       * Convenience function to set "su" as used shell
       *
       * @return This Builder object for method chaining
       */
      public Builder useSU() {
        return setShell("su");
      }

      /**
       * <p>Enable command timeout callback</p>
       *
       * <p>This will invoke the onCommandResult() callback with exitCode WATCHDOG_EXIT if a command takes longer than
       * watchdogTimeout seconds to complete.</p>
       *
       * <p>If a watchdog timeout occurs, it generally means that the Interactive session is out of sync with the shell
       * process. The caller should close the current session and open a new one.</p>
       *
       * @param watchdogTimeout
       *     Timeout, in seconds; 0 to disable
       * @return This Builder object for method chaining
       */
      public Builder setWatchdogTimeout(int watchdogTimeout) {
        this.watchdogTimeout = watchdogTimeout;
        return this;
      }

      /**
       * Opens the console
       *
       * @return The {@link Console} with the opened interactive shell
       * @throws ShellNotFoundException
       *     If the shell is not an executable or could not be opened.
       */
      public Console build() throws ShellNotFoundException {
        return new Console(this);
      }

    }

  }

}
