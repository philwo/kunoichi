// Copyright 2023 Google LLC
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//     https://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

package de.philwo.kunoichi.build;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Persistent build log that records the state of each output after a successful build.
 *
 * <p>This is the core data structure for incremental builds. On each build, the dirty checker
 * compares the current state of outputs and inputs against the entries in this log to determine
 * which actions need re-execution.
 *
 * <p>The on-disk format is Ninja's {@code .ninja_log} v5: tab-separated fields per line with a
 * header of {@code # ninja log v5}.
 */
public final class BuildLog {

  private static final String HEADER = "# ninja log v5";

  /**
   * One record per output file, capturing the state after the last successful build of that output.
   *
   * @param startTimeMs wall-clock start time of the action (ms since epoch)
   * @param endTimeMs wall-clock end time of the action (ms since epoch)
   * @param mtimeMs mtime of the output file after the action completed (ms since epoch)
   * @param output the output file path
   * @param commandHash FNV-1a 64-bit hash of the fully expanded command string
   */
  public record Entry(
      long startTimeMs, long endTimeMs, long mtimeMs, Path output, long commandHash) {}

  private final ConcurrentHashMap<Path, Entry> entries = new ConcurrentHashMap<>();

  /** Returns the log entry for the given output path, if one exists. */
  public Optional<Entry> get(Path output) {
    return Optional.ofNullable(entries.get(output));
  }

  /** Records a build log entry, replacing any previous entry for the same output. */
  public void record(Entry entry) {
    entries.put(entry.output(), entry);
  }

  /** Returns true if no entries have been recorded. */
  public boolean isEmpty() {
    return entries.isEmpty();
  }

  /** Writes the build log to disk in Ninja v5 format. */
  public void save(Path file) throws IOException {
    try (BufferedWriter w = Files.newBufferedWriter(file)) {
      w.write(HEADER);
      w.newLine();
      for (Entry entry : entries.values()) {
        w.write(Long.toString(entry.startTimeMs()));
        w.write('\t');
        w.write(Long.toString(entry.endTimeMs()));
        w.write('\t');
        w.write(Long.toString(entry.mtimeMs()));
        w.write('\t');
        w.write(entry.output().toString());
        w.write('\t');
        w.write(Long.toString(entry.commandHash()));
        w.newLine();
      }
    }
  }

  /** Loads a build log from disk. Returns an empty log if the file is missing or corrupt. */
  public static BuildLog load(Path file) {
    var log = new BuildLog();
    if (!Files.exists(file)) {
      return log;
    }
    try {
      List<String> lines = Files.readAllLines(file);
      if (lines.isEmpty() || !lines.getFirst().equals(HEADER)) {
        return log;
      }
      for (int i = 1; i < lines.size(); i++) {
        String line = lines.get(i);
        if (line.startsWith("#") || line.isBlank()) {
          continue;
        }
        String[] parts = line.split("\t", 5);
        if (parts.length < 5) {
          continue;
        }
        try {
          long startTime = Long.parseLong(parts[0]);
          long endTime = Long.parseLong(parts[1]);
          long mtime = Long.parseLong(parts[2]);
          Path output = Path.of(parts[3]);
          long cmdHash = Long.parseLong(parts[4]);
          log.entries.put(output, new Entry(startTime, endTime, mtime, output, cmdHash));
        } catch (NumberFormatException _) {
          // Skip malformed lines.
        }
      }
    } catch (IOException _) {
      // Corrupt or unreadable — start fresh.
    }
    return log;
  }

  /**
   * Computes a deterministic 64-bit hash of a command string using FNV-1a.
   *
   * <p>This must be deterministic across JVM invocations (unlike {@code String.hashCode()} which,
   * while documented, is only 32 bits). The hash is stored in {@code .ninja_log} and compared
   * across builds to detect command changes.
   */
  public static long hashCommand(String command) {
    long hash = 0xcbf29ce484222325L;
    for (int i = 0; i < command.length(); i++) {
      hash ^= command.charAt(i);
      hash *= 0x100000001b3L;
    }
    return hash;
  }
}
