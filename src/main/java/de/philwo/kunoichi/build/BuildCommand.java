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
import de.philwo.kunoichi.datamodel.ActionGraph;
import de.philwo.kunoichi.datamodel.Rule;
import de.philwo.kunoichi.ninja.NinjaFile;
import de.philwo.kunoichi.utils.Preconditions;
import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

@Command(name = "build", description = "Build target(s)")
public class BuildCommand implements Callable<Integer> {

  private final FileSystem fs;
  private final LocalSpawnStrategy spawnStrategy;

  @Parameters(paramLabel = "<target>", description = "target(s) to build")
  private List<Path> targetsToBuild;

  @Option(
      names = {"-j", "--jobs"},
      description = "number of parallel jobs")
  private int jobs = Runtime.getRuntime().availableProcessors();

  @Option(
      names = {"-C"},
      description = "change to DIR before doing anything else")
  private Path workDir;

  @Option(
      names = {"-f"},
      description = "specify input build file [default: build.ninja]")
  private Path buildFile = Path.of("build.ninja");

  @Option(
      names = {"-v", "--verbose"},
      description = "show all command lines while building")
  private boolean verbose = false;

  @Option(
      names = {"-d"},
      description = "enable debugging (use '-d list' to list modes)")
  private List<String> debugModes;

  @Option(
      names = {"-k"},
      description = "keep going until N jobs fail (0 means infinity) [default: 1]")
  private int keepGoing = 1;

  @Option(
      names = {"--quiet"},
      description = "don't show progress status")
  private boolean quiet = false;

  @Option(
      names = {"--version"},
      description = "print ninja version")
  private boolean printVersion = false;

  @Option(
      names = {"-h"},
      description = "show this help message")
  private boolean showHelp = false;

  @Option(
      names = {"-n", "--nobuild"},
      description = "skip execution phase")
  private boolean noBuild = false;

  public BuildCommand() {
    fs = FileSystems.getDefault();
    spawnStrategy = new LocalSpawnStrategy();
  }

  @Override
  public Integer call() throws Exception {
    if (printVersion) {
      System.out.println(NINJA_COMPAT_VERSION);
      return 0;
    }
    if (showHelp) {
      System.err.println("usage: ninja [options] [targets...]");
      System.err.println();
      System.err.println("options:");
      System.err.println("  --version      print ninja version");
      System.err.println("  -v, --verbose  show all command lines while building");
      System.err.println("  --quiet        don't show progress status");
      System.err.println("  -C DIR         change to DIR before doing anything else");
      System.err.println("  -f FILE        specify input build file [default=build.ninja]");
      System.err.println("  -j N           run N jobs in parallel [default derived from CPUs]");
      System.err.println("  -k N           keep going until N jobs fail (0 means infinity)");
      System.err.println("  -n             dry run (don't run commands)");
      System.err.println("  -d MODE        enable debugging (keepdepfile, keeprsp)");
      System.err.println("  -h             show this help message");
      return 1;
    }
    spawnStrategy.setVerbose(verbose);
    spawnStrategy.setQuiet(quiet);
    Set<String> debugFlags = debugModes != null ? new HashSet<>(debugModes) : Set.of();
    if (debugFlags.contains("keeprsp")) {
      spawnStrategy.setKeepRsp(true);
    }
    if (debugFlags.contains("keepdepfile")) {
      spawnStrategy.setKeepDepfile(true);
    }
    Path resolvedWorkDir = workDir != null ? workDir.toAbsolutePath() : null;
    if (resolvedWorkDir != null) {
      System.err.println("ninja: Entering directory `" + workDir + "'");
      spawnStrategy.setWorkDir(resolvedWorkDir);
    }
    Path resolvedBuildFile =
        resolvedWorkDir != null ? resolvedWorkDir.resolve(buildFile) : buildFile;
    NinjaFile ninjaFile = load(resolvedBuildFile);
    checkRequiredVersion(ninjaFile);
    if (targetsToBuild == null || targetsToBuild.isEmpty()) {
      targetsToBuild = ninjaFile.defaultTargets().items();
    }
    ActionGraph actionGraph = analyze(ninjaFile, resolvedWorkDir);
    if (targetsToBuild.isEmpty()) {
      targetsToBuild = actionGraph.getImplicitDefaultOutputs();
    }
    if (targetsToBuild.isEmpty()) {
      System.out.println("ninja: no work to do.");
      return 0;
    }
    // Load build state for incremental builds.
    Path logDir = resolvedWorkDir != null ? resolvedWorkDir : Path.of("");
    Path buildLogFile = logDir.resolve(".ninja_log");
    Path depsLogFile = logDir.resolve(".ninja_deps");
    BuildLog buildLog = BuildLog.load(buildLogFile);
    DepsLog depsLog = DepsLog.load(depsLogFile);
    // Pre-scan: determine which actions need re-execution.
    DirtyChecker dirtyChecker = new DirtyChecker(buildLog, depsLog, resolvedWorkDir);
    Set<Action> dirtyActions = markDirtyActions(actionGraph, dirtyChecker);
    if (dirtyActions.isEmpty()) {
      System.out.println("ninja: no work to do.");
      return 0;
    }
    if (!noBuild) {
      spawnStrategy.setDepsLog(depsLog);
      spawnStrategy.setTotalActions(dirtyActions.size());
      boolean success = execute(actionGraph, dirtyActions, buildLog, resolvedWorkDir);
      buildLog.save(buildLogFile);
      if (!depsLog.isEmpty()) {
        depsLog.save(depsLogFile);
      }
      if (!success) {
        return 1;
      }
    }
    return 0;
  }

  private static final String NINJA_COMPAT_VERSION = "1.12";

  private void checkRequiredVersion(NinjaFile ninjaFile) {
    String required = ninjaFile.env().get("ninja_required_version");
    if (required.isEmpty()) {
      return;
    }
    if (compareVersions(required, NINJA_COMPAT_VERSION) > 0) {
      throw new IllegalArgumentException(
          "ninja version (" + NINJA_COMPAT_VERSION + ") incompatible with " + required);
    }
  }

  private static int compareVersions(String a, String b) {
    String[] aParts = a.split("\\.");
    String[] bParts = b.split("\\.");
    int len = Math.max(aParts.length, bParts.length);
    for (int i = 0; i < len; i++) {
      int aVal = i < aParts.length ? Integer.parseInt(aParts[i]) : 0;
      int bVal = i < bParts.length ? Integer.parseInt(bParts[i]) : 0;
      if (aVal != bVal) {
        return Integer.compare(aVal, bVal);
      }
    }
    return 0;
  }

  private NinjaFile load(Path resolvedBuildFile) throws IOException {
    Instant start = Instant.now();
    System.err.println("Loading...");
    try {
      return NinjaFile.parse(resolvedBuildFile);
    } finally {
      long timeElapsed = Duration.between(start, Instant.now()).toMillis();
      System.err.println("Parsing took " + timeElapsed + "ms.");
    }
  }

  private ActionGraph analyze(NinjaFile ninjaFile, Path resolvedWorkDir) {
    System.err.println("Analyzing...");
    Instant start = Instant.now();
    try {
      ActionGraph actionGraph = new ActionGraph(ninjaFile.actions().size());
      ninjaFile.actions().stream().forEach(action -> actionGraph.addAction(action));
      ninjaFile.actions().stream()
          .forEach(
              action ->
                  action
                      .inputs()
                      .forEach(
                          input -> {
                            Action generatingAction = actionGraph.getGeneratingAction(input);
                            if (generatingAction != null) {
                              actionGraph.putEdge(action, generatingAction);
                            } else {
                              Path resolved =
                                  resolvedWorkDir != null ? resolvedWorkDir.resolve(input) : input;
                              if (!Files.exists(resolved)) {
                                throw new IllegalArgumentException(
                                    "Build target for '" + input + "' not found.");
                              }
                            }
                          }));
      return actionGraph;
    } finally {
      long timeElapsed = Duration.between(start, Instant.now()).toMillis();
      System.err.println("Building the graph took " + timeElapsed + "ms.");
    }
  }

  /**
   * Pre-scan: walk the reachable action graph in post-order and mark actions as dirty. An action is
   * dirty if any non-order-only dependency is dirty (transitive dirtiness), or if the action's own
   * state has changed (detected by {@link DirtyChecker}).
   */
  private Set<Action> markDirtyActions(ActionGraph graph, DirtyChecker dirtyChecker) {
    Set<Action> dirty = new HashSet<>();
    Set<Action> visited = new HashSet<>();
    for (Path target : targetsToBuild) {
      Action action = graph.getGeneratingAction(target);
      if (action != null) {
        markDirty(action, graph, dirtyChecker, dirty, visited);
      }
    }
    return dirty;
  }

  private boolean markDirty(
      Action action,
      ActionGraph graph,
      DirtyChecker dirtyChecker,
      Set<Action> dirty,
      Set<Action> visited) {
    if (!visited.add(action)) {
      return dirty.contains(action);
    }
    // Process dependencies first (post-order).
    boolean anyNonOrderOnlyDepDirty = false;
    Set<Path> orderOnlyInputs = new HashSet<>(action.orderOnlyInputs());
    for (Action dep : graph.getDependencies(action)) {
      if (markDirty(dep, graph, dirtyChecker, dirty, visited)) {
        // Only propagate dirtiness from non-order-only dependencies.
        boolean isOrderOnly = dep.outputs().anyMatch(orderOnlyInputs::contains);
        if (!isOrderOnly) {
          anyNonOrderOnlyDepDirty = true;
        }
      }
    }
    if (anyNonOrderOnlyDepDirty || dirtyChecker.check(action).isPresent()) {
      dirty.add(action);
      return true;
    }
    return false;
  }

  private boolean execute(
      ActionGraph buildGraph, Set<Action> dirtyActions, BuildLog buildLog, Path resolvedWorkDir)
      throws InterruptedException {
    Instant start = Instant.now();
    System.err.println("Executing...");
    java.util.concurrent.atomic.AtomicInteger failureCount =
        new java.util.concurrent.atomic.AtomicInteger();
    ExecutorService executor = Executors.newFixedThreadPool(jobs);
    try {
      HashMap<Action, CompletableFuture<Void>> futures = new HashMap<>();
      HashSet<Action> temporaryMarks = new HashSet<>();
      CompletableFuture<Void> result =
          CompletableFuture.allOf(
              targetsToBuild.stream()
                  .map(buildGraph::getGeneratingAction)
                  .peek(Preconditions::checkNotNull)
                  .map(
                      target ->
                          visitAsync(
                              target,
                              buildGraph,
                              dirtyActions,
                              buildLog,
                              resolvedWorkDir,
                              futures,
                              temporaryMarks,
                              executor,
                              failureCount))
                  .toArray(CompletableFuture[]::new));
      try {
        result.get();
      } catch (ExecutionException e) {
        // Failures are counted; don't propagate.
      }
    } finally {
      executor.shutdown();
      long timeElapsed = Duration.between(start, Instant.now()).toMillis();
      System.err.println("Execution took " + timeElapsed + "ms.");
    }
    return failureCount.get() == 0;
  }

  private CompletableFuture<Void> visitAsync(
      Action action,
      ActionGraph actionGraph,
      Set<Action> dirtyActions,
      BuildLog buildLog,
      Path resolvedWorkDir,
      HashMap<Action, CompletableFuture<Void>> futures,
      HashSet<Action> temporaryMarks,
      ExecutorService executor,
      java.util.concurrent.atomic.AtomicInteger failureCount) {
    CompletableFuture<Void> future = futures.get(action);
    if (future != null) {
      return future;
    }
    if (!temporaryMarks.add(action)) {
      throw new IllegalArgumentException("dependency cycle");
    }
    future =
        CompletableFuture.allOf(
                actionGraph.getDependencies(action).stream()
                    .map(
                        predecessor ->
                            visitAsync(
                                predecessor,
                                actionGraph,
                                dirtyActions,
                                buildLog,
                                resolvedWorkDir,
                                futures,
                                temporaryMarks,
                                executor,
                                failureCount))
                    .toArray(CompletableFuture[]::new))
            .thenRunAsync(
                () -> {
                  if (!dirtyActions.contains(action)) {
                    return;
                  }
                  if (keepGoing > 0 && failureCount.get() >= keepGoing) {
                    throw new RuntimeException("Build cancelled due to prior failures");
                  }
                  try {
                    long startTime = System.currentTimeMillis();
                    spawnStrategy.spawn(action);
                    recordBuildLogEntries(action, buildLog, resolvedWorkDir, startTime);
                  } catch (RuntimeException e) {
                    failureCount.incrementAndGet();
                    throw e;
                  }
                },
                executor);
    temporaryMarks.remove(action);
    futures.put(action, future);
    return future;
  }

  private static void recordBuildLogEntries(
      Action action, BuildLog buildLog, Path resolvedWorkDir, long startTime) {
    if (action.rule() == Rule.PHONY_RULE) {
      return;
    }
    long endTime = System.currentTimeMillis();
    long cmdHash = BuildLog.hashCommand(action.command());
    for (Path output : action.outputs().toList()) {
      Path resolved = resolvedWorkDir != null ? resolvedWorkDir.resolve(output) : output;
      try {
        long mtime = Files.getLastModifiedTime(resolved).toMillis();
        buildLog.record(new BuildLog.Entry(startTime, endTime, mtime, output, cmdHash));
      } catch (IOException _) {
        // Output should exist (ensureFilesExist checks), but be defensive.
      }
    }
  }
}
