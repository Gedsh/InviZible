/*
 * Copyright (C) 2016 JRummy Apps Inc.
 * Copyright (C) 2012-2015 Jorrit "Chainfire" Jongma
 *
 * Modified for InviZible: app-used constructor, guaranteed reader cleanup and EOF callback.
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

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;

/**
 * Thread utility class continuously reading from an InputStream
 */
public class StreamGobbler extends Thread {

  // Leave room for a completion marker appended to a full-sized output line.
  private static final int MAX_LINE_CHARS = Shell.MAX_OUTPUT_CHARS + 64;

  /**
   * Line callback interface
   */
  public interface OnLineListener {

    /**
     * <p>Line callback</p>
     *
     * <p>This callback should process the line as quickly as possible. Delays in this callback may pause the
     * native process or even result in a deadlock</p>
     *
     * @param line
     *     String that was gobbled
     */
    void onLine(String line);
  }

  private final InputStreamReader reader;
  private final OnLineListener listener;
  private final Runnable onEnd;
  private final Runnable onOverflow;

  /**
   * <p>StreamGobbler constructor</p>
   *
   * <p>We use this class because shell STDOUT and STDERR should be read as quickly as possible to prevent a
   * deadlock from occurring, or Process.waitFor() never returning (as the buffer is full, pausing the native
   * process)</p>
   *
   * @param inputStream
   *     InputStream to read from
   * @param onLineListener
   *     OnLineListener callback
   */
  StreamGobbler(InputStream inputStream, OnLineListener onLineListener, Runnable onEnd,
                Runnable onOverflow) {
    reader = new InputStreamReader(inputStream);
    listener = onLineListener;
    this.onEnd = onEnd;
    this.onOverflow = onOverflow;
  }

  @Override public void run() {
    // keep reading the InputStream until it ends (or an error occurs)
    try {
      char[] chunk = new char[4096];
      StringBuilder line = new StringBuilder();
      boolean skipLf = false;
      int count;
      while ((count = reader.read(chunk)) != -1) {
        int start = 0;
        for (int i = 0; i < count; i++) {
          char value = chunk[i];
          if (skipLf) {
            skipLf = false;
            if (value == '\n') {
              start = i + 1;
              continue;
            }
          }
          if (value == '\n' || value == '\r') {
            if (line.length() == 0) {
              if (listener != null) {
                listener.onLine(new String(chunk, start, i - start));
              }
            } else {
              if (!append(line, chunk, start, i - start)) {
                return;
              }
              if (listener != null) {
                listener.onLine(line.toString());
              }
            }
            if (line.capacity() > chunk.length) {
              line = new StringBuilder();
            } else {
              line.setLength(0);
            }
            skipLf = value == '\r';
            start = i + 1;
          }
        }
        if (!append(line, chunk, start, count - start)) {
          return;
        }
      }
      if (line.length() > 0 && listener != null) {
        listener.onLine(line.toString());
      }
    } catch (IOException e) {
      // Closed pipe, including forced shell shutdown.
    } finally {
      try {
        reader.close();
      } catch (IOException ignored) {
      }
      onEnd.run();
    }
  }

  private boolean append(StringBuilder line, char[] chunk, int start, int length) {
    if (length > MAX_LINE_CHARS - line.length()) {
      onOverflow.run();
      return false;
    }
    line.append(chunk, start, length);
    return true;
  }

}
