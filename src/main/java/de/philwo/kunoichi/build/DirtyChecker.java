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

import de.philwo.kunoichi.datamodel.Action;
import de.philwo.kunoichi.datamodel.Rule;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Determines whether a single action needs re-execution by comparing the current filesystem state
 * against the recorded build log and discovered dependencies.
 *
 * <p>This checker handles only the action's <em>own</em> state — it does not consider whether the
 * action's dependencies are dirty. Transitive dirtiness (if a dependency is dirty, this action is
 * also dirty) is handled by the caller during graph traversal.
 */
public final class DirtyChecker {

  /** The reason an action needs to be re-executed. */
  public sealed interface DirtyReason {
    record NoPreviousBuild(Path output) implements DirtyReason {}

    record OutputMissing(Path output) implements DirtyReason {}

    record OutputModified(Path output) implements DirtyReason {}

    record CommandChanged(Path output) implements DirtyReason {}

    record InputNewer(Path input, Path output) implements DirtyReason {}

    record DiscoveredDepNewer(Path dep, Path output) implements DirtyReason {}

    record DiscoveredDepMissing(Path dep) implements DirtyReason {}

    record PhonyAlwaysDirty() implements DirtyReason {}

    record DependencyDirty(Action dependency) implements DirtyReason {}
  }

  private final BuildLog buildLog;
  private final DepsLog depsLog;
  private final Path workDir;

  public DirtyChecker(BuildLog buildLog, DepsLog depsLog, Path workDir) {
    this.buildLog = buildLog;
    this.depsLog = depsLog;
    this.workDir = workDir;
  }

  /**
   * Checks whether the given action needs re-execution based on its own state.
   *
   * @return the reason the action is dirty, or empty if it is up-to-date
   */
  public Optional<DirtyReason> check(Action action) {
    if (action.rule() == Rule.PHONY_RULE) {
      return checkPhony(action);
    }
    return checkRegular(action);
  }

  private Optional<DirtyReason> checkPhony(Action action) {
    // Phony with no inputs is always dirty (acts as a "force rebuild" trigger).
    if (action.explicitInputs().isEmpty() && action.implicitInputs().isEmpty()) {
      return Optional.of(new DirtyReason.PhonyAlwaysDirty());
    }
    // Phony with inputs is essentially an alias — it produces no output file.
    // Its dirtiness is determined by graph propagation, not by its own state.
    return Optional.empty();
  }

  private Optional<DirtyReason> checkRegular(Action action) {
    // 1. Check all outputs: must exist, must be in the log, mtime must match.
    long loggedOutputMtime = -1;
    long commandHash = BuildLog.hashCommand(action.command());
    for (Path output : action.outputs().toList()) {
      Path resolved = resolve(output);
      if (Files.notExists(resolved)) {
        return Optional.of(new DirtyReason.OutputMissing(output));
      }
      Optional<BuildLog.Entry> entry = buildLog.get(output);
      if (entry.isEmpty()) {
        return Optional.of(new DirtyReason.NoPreviousBuild(output));
      }
      long currentMtime = getMtimeMs(resolved);
      if (currentMtime != entry.get().mtimeMs()) {
        return Optional.of(new DirtyReason.OutputModified(output));
      }
      if (commandHash != entry.get().commandHash()) {
        return Optional.of(new DirtyReason.CommandChanged(output));
      }
      loggedOutputMtime = entry.get().mtimeMs();
    }

    // 2. Check explicit and implicit inputs (NOT order-only) for newer mtime.
    Optional<DirtyReason> inputCheck = checkInputs(action.explicitInputs(), loggedOutputMtime);
    if (inputCheck.isPresent()) {
      return inputCheck;
    }
    inputCheck = checkInputs(action.implicitInputs(), loggedOutputMtime);
    if (inputCheck.isPresent()) {
      return inputCheck;
    }

    // 3. Check discovered dependencies from .ninja_deps.
    Path firstOutput = action.outputs().findFirst().orElse(null);
    if (firstOutput != null) {
      List<Path> discoveredDeps = depsLog.get(firstOutput);
      for (Path dep : discoveredDeps) {
        Path resolved = resolve(dep);
        if (Files.notExists(resolved)) {
          return Optional.of(new DirtyReason.DiscoveredDepMissing(dep));
        }
        long depMtime = getMtimeMs(resolved);
        if (depMtime > loggedOutputMtime) {
          return Optional.of(new DirtyReason.DiscoveredDepNewer(dep, firstOutput));
        }
      }
    }

    return Optional.empty();
  }

  private Optional<DirtyReason> checkInputs(List<Path> inputs, long loggedOutputMtime) {
    for (Path input : inputs) {
      Path resolved = resolve(input);
      // Inputs that don't exist on disk are generated by other actions.
      // Their freshness is handled by graph traversal, not here.
      if (Files.notExists(resolved)) {
        continue;
      }
      long inputMtime = getMtimeMs(resolved);
      if (inputMtime > loggedOutputMtime) {
        Path output = Path.of("<output>");
        return Optional.of(new DirtyReason.InputNewer(input, output));
      }
    }
    return Optional.empty();
  }

  private Path resolve(Path path) {
    return workDir != null ? workDir.resolve(path) : path;
  }

  private static long getMtimeMs(Path path) {
    try {
      return Files.getLastModifiedTime(path).toMillis();
    } catch (IOException e) {
      // If we can't read the mtime, treat as dirty by returning a value that won't match.
      return -1;
    }
  }
}
