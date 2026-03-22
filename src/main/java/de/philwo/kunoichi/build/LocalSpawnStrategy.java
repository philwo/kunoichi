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
import de.philwo.kunoichi.ninja.DepfileParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Stream;

public class LocalSpawnStrategy {

  private final Set<Path> createdDirectories = Collections.synchronizedSet(new HashSet<>());
  private final java.util.concurrent.atomic.AtomicInteger actionCounter =
      new java.util.concurrent.atomic.AtomicInteger();
  private int totalActions;
  private boolean verbose;
  private boolean quiet;
  private boolean keepRsp;
  private boolean keepDepfile;
  private DepsLog depsLog;
  private Path workDir;

  public void setVerbose(boolean verbose) {
    this.verbose = verbose;
  }

  public void setQuiet(boolean quiet) {
    this.quiet = quiet;
  }

  public void setTotalActions(int totalActions) {
    this.totalActions = totalActions;
  }

  public void setKeepRsp(boolean keepRsp) {
    this.keepRsp = keepRsp;
  }

  public void setKeepDepfile(boolean keepDepfile) {
    this.keepDepfile = keepDepfile;
  }

  public void setDepsLog(DepsLog depsLog) {
    this.depsLog = depsLog;
  }

  public void setWorkDir(Path workDir) {
    this.workDir = workDir;
  }

  private Path resolve(Path path) {
    return workDir != null ? workDir.resolve(path) : path;
  }

  public void spawn(Action action) {
    String command = action.command();
    String description = action.description();
    if (!quiet) {
      int current = actionCounter.incrementAndGet();
      String label = (verbose || description.isEmpty()) ? command : description;
      System.out.println("[" + current + "/" + totalActions + "] " + label);
    }
    if (action.rule() == Rule.PHONY_RULE) {
      return;
    }
    ensureOutputDirectoriesExist(action);
    try {
      if (action.hasRspFile()) {
        Files.writeString(resolve(action.rspFile()), action.rspFileContent());
      }
      runCommand(command);
      if (action.hasRspFile() && !keepRsp) {
        Files.delete(resolve(action.rspFile()));
      }
      processDepfile(action);
    } catch (IOException e) {
      throw new CommandFailedException("I/O error during command execution: " + e.getMessage(), e);
    }
    ensureFilesExist(action.outputs(), "Command did not produce expected output");
  }

  /**
   * After a successful build, if the rule declares a depfile, parse it and record discovered
   * dependencies. With {@code deps = gcc}, the depfile is consumed (deleted) unless {@code -d
   * keepdepfile} is set. Without {@code deps}, the depfile is left on disk.
   */
  private void processDepfile(Action action) throws IOException {
    if (!action.hasDepFile()) {
      return;
    }
    Path depfilePath = resolve(action.depFile());
    if (Files.notExists(depfilePath)) {
      System.err.println("ninja: warning: depfile '%s' not found".formatted(action.depFile()));
      return;
    }
    String content = Files.readString(depfilePath);
    DepfileParser.Depfile depfile = DepfileParser.parse(content);
    if (depsLog != null) {
      Path output = action.outputs().findFirst().orElse(null);
      if (output != null) {
        depsLog.record(output, depfile.deps());
      }
    }
    if (action.deps() == Rule.Deps.GCC && !keepDepfile) {
      Files.delete(depfilePath);
    }
  }

  private void runCommand(String command) throws IOException {
    ProcessBuilder pb = new ProcessBuilder();
    pb.inheritIO();
    if (workDir != null) {
      pb.directory(workDir.toFile());
    }
    pb.command("/bin/sh", "-c", command);
    int exitCode;
    try {
      exitCode = pb.start().waitFor();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new CommandFailedException("Interrupted during command execution", e);
    }
    if (exitCode != 0) {
      throw new CommandFailedException("Command failed with exit code " + exitCode);
    }
  }

  private void ensureFilesExist(Stream<Path> target, String errorMsg) {
    target
        .filter(path -> Files.notExists(resolve(path)))
        .findAny()
        .ifPresent(
            path -> {
              throw new CommandFailedException("%s: %s".formatted(errorMsg, path));
            });
  }

  private void ensureOutputDirectoriesExist(Action target) {
    target
        .outputs()
        .map(Path::getParent)
        .filter(path -> path != null)
        .filter(path -> createdDirectories.add(path))
        .forEach(
            path -> {
              try {
                Files.createDirectories(resolve(path));
              } catch (IOException e) {
                throw new CommandFailedException("Failed to create directory: " + path, e);
              }
            });
  }

  private static class CommandFailedException extends RuntimeException {
    public CommandFailedException(String message) {
      super(message);
    }

    public CommandFailedException(String message, Throwable cause) {
      super(message, cause);
    }
  }
}
