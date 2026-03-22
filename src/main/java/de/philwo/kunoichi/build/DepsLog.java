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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Stores discovered dependencies from depfile processing across builds.
 *
 * <p>When a rule uses {@code depfile} with {@code deps = gcc}, the compiler produces a {@code .d}
 * file listing headers and other implicit inputs. After parsing that file, the discovered deps are
 * recorded here and persisted to {@code .ninja_deps} so that future incremental builds can detect
 * when a discovered dependency has changed.
 *
 * <p>The in-memory representation is a simple map from output path to its discovered dependency
 * list. This is thread-safe for concurrent recording from parallel build actions.
 */
public final class DepsLog {

  private static final String HEADER = "# kunoichi deps v1";

  private final ConcurrentHashMap<Path, List<Path>> entries = new ConcurrentHashMap<>();

  /** Records discovered dependencies for a build output. */
  public void record(Path output, List<Path> deps) {
    entries.put(output, List.copyOf(deps));
  }

  /** Returns the discovered dependencies for a build output, or an empty list if none. */
  public List<Path> get(Path output) {
    return entries.getOrDefault(output, List.of());
  }

  /** Returns true if any deps have been recorded. */
  public boolean isEmpty() {
    return entries.isEmpty();
  }

  /**
   * Writes the deps log to disk. Each entry is the output path on its own line, followed by
   * indented dependency paths.
   */
  public void save(Path file) throws IOException {
    try (BufferedWriter w = Files.newBufferedWriter(file)) {
      w.write(HEADER);
      w.newLine();
      for (var entry : entries.entrySet()) {
        w.write(entry.getKey().toString());
        w.newLine();
        for (Path dep : entry.getValue()) {
          w.write("  ");
          w.write(dep.toString());
          w.newLine();
        }
      }
    }
  }

  /**
   * Loads a deps log from disk. Returns an empty log if the file does not exist or cannot be
   * parsed.
   */
  public static DepsLog load(Path file) {
    var log = new DepsLog();
    if (!Files.exists(file)) {
      return log;
    }
    try {
      List<String> lines = Files.readAllLines(file);
      if (lines.isEmpty() || !lines.getFirst().equals(HEADER)) {
        return log;
      }
      Path currentOutput = null;
      var currentDeps = new ArrayList<Path>();
      for (int i = 1; i < lines.size(); i++) {
        String line = lines.get(i);
        if (line.startsWith("  ")) {
          // Indented: dependency of the current output.
          if (currentOutput != null) {
            currentDeps.add(Path.of(line.strip()));
          }
        } else if (!line.isBlank()) {
          // Non-indented: a new output entry.
          if (currentOutput != null) {
            log.entries.put(currentOutput, List.copyOf(currentDeps));
          }
          currentOutput = Path.of(line.strip());
          currentDeps = new ArrayList<>();
        }
      }
      if (currentOutput != null) {
        log.entries.put(currentOutput, List.copyOf(currentDeps));
      }
    } catch (IOException _) {
      // Corrupt or unreadable — start fresh.
    }
    return log;
  }
}
