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

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.philwo.kunoichi.build.DirtyChecker.DirtyReason;
import de.philwo.kunoichi.datamodel.Action;
import de.philwo.kunoichi.datamodel.Environment;
import de.philwo.kunoichi.datamodel.FormatString;
import de.philwo.kunoichi.datamodel.Rule;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DirtyCheckerTest {

  @TempDir Path tempDir;

  private Action makeAction(Rule rule, List<Path> outputs, List<Path> explicitInputs) {
    Environment env = new Environment(null);
    return new Action(
        rule, env, outputs, List.of(), explicitInputs, List.of(), List.of(), List.of());
  }

  private Rule makeRule(String command) {
    return Rule.builder().name("test").command(FormatString.fromPlainText(command)).build();
  }

  @Test
  void phonyNoInputsAlwaysDirty() {
    Action action = makeAction(Rule.PHONY_RULE, List.of(Path.of("alias")), List.of());
    var checker = new DirtyChecker(new BuildLog(), new DepsLog(), tempDir);
    var reason = checker.check(action);
    assertTrue(reason.isPresent());
    assertInstanceOf(DirtyReason.PhonyAlwaysDirty.class, reason.get());
  }

  @Test
  void phonyWithInputsIsClean() {
    Action action =
        makeAction(Rule.PHONY_RULE, List.of(Path.of("alias")), List.of(Path.of("real.txt")));
    var checker = new DirtyChecker(new BuildLog(), new DepsLog(), tempDir);
    assertTrue(checker.check(action).isEmpty());
  }

  @Test
  void outputMissingIsDirty() {
    Rule rule = makeRule("echo hello");
    Action action = makeAction(rule, List.of(Path.of("missing.o")), List.of());
    var checker = new DirtyChecker(new BuildLog(), new DepsLog(), tempDir);
    var reason = checker.check(action);
    assertTrue(reason.isPresent());
    assertInstanceOf(DirtyReason.OutputMissing.class, reason.get());
  }

  @Test
  void noPreviousBuildIsDirty() throws Exception {
    Path output = tempDir.resolve("out.o");
    Files.writeString(output, "data");
    Rule rule = makeRule("echo hello");
    // Use relative path so it resolves against tempDir
    Action action = makeAction(rule, List.of(Path.of("out.o")), List.of());
    var checker = new DirtyChecker(new BuildLog(), new DepsLog(), tempDir);
    var reason = checker.check(action);
    assertTrue(reason.isPresent());
    assertInstanceOf(DirtyReason.NoPreviousBuild.class, reason.get());
  }

  @Test
  void upToDateIsClean() throws Exception {
    Path output = tempDir.resolve("out.o");
    Files.writeString(output, "data");
    long mtime = Files.getLastModifiedTime(output).toMillis();
    String command = "echo hello";
    long cmdHash = BuildLog.hashCommand(command);

    var buildLog = new BuildLog();
    buildLog.record(new BuildLog.Entry(0, 1, mtime, Path.of("out.o"), cmdHash));

    Rule rule = makeRule(command);
    Action action = makeAction(rule, List.of(Path.of("out.o")), List.of());
    var checker = new DirtyChecker(buildLog, new DepsLog(), tempDir);
    assertTrue(checker.check(action).isEmpty());
  }

  @Test
  void commandChangedIsDirty() throws Exception {
    Path output = tempDir.resolve("out.o");
    Files.writeString(output, "data");
    long mtime = Files.getLastModifiedTime(output).toMillis();

    var buildLog = new BuildLog();
    buildLog.record(
        new BuildLog.Entry(0, 1, mtime, Path.of("out.o"), BuildLog.hashCommand("old command")));

    Rule rule = makeRule("new command");
    Action action = makeAction(rule, List.of(Path.of("out.o")), List.of());
    var checker = new DirtyChecker(buildLog, new DepsLog(), tempDir);
    var reason = checker.check(action);
    assertTrue(reason.isPresent());
    assertInstanceOf(DirtyReason.CommandChanged.class, reason.get());
  }

  @Test
  void inputNewerIsDirty() throws Exception {
    Path output = tempDir.resolve("out.o");
    Path input = tempDir.resolve("in.c");
    Files.writeString(output, "old");
    long outputMtime = Files.getLastModifiedTime(output).toMillis();

    // Make input newer than output.
    Thread.sleep(50);
    Files.writeString(input, "new");

    String command = "cc in.c -o out.o";
    var buildLog = new BuildLog();
    buildLog.record(
        new BuildLog.Entry(0, 1, outputMtime, Path.of("out.o"), BuildLog.hashCommand(command)));

    Rule rule = makeRule(command);
    Action action = makeAction(rule, List.of(Path.of("out.o")), List.of(Path.of("in.c")));
    var checker = new DirtyChecker(buildLog, new DepsLog(), tempDir);
    var reason = checker.check(action);
    assertTrue(reason.isPresent());
    assertInstanceOf(DirtyReason.InputNewer.class, reason.get());
  }

  @Test
  void discoveredDepMissingIsDirty() throws Exception {
    Path output = tempDir.resolve("out.o");
    Files.writeString(output, "data");
    long mtime = Files.getLastModifiedTime(output).toMillis();
    String command = "cc";
    long cmdHash = BuildLog.hashCommand(command);

    var buildLog = new BuildLog();
    buildLog.record(new BuildLog.Entry(0, 1, mtime, Path.of("out.o"), cmdHash));

    var depsLog = new DepsLog();
    depsLog.record(Path.of("out.o"), List.of(Path.of("missing_header.h")));

    Rule rule = makeRule(command);
    Action action = makeAction(rule, List.of(Path.of("out.o")), List.of());
    var checker = new DirtyChecker(buildLog, depsLog, tempDir);
    var reason = checker.check(action);
    assertTrue(reason.isPresent());
    assertInstanceOf(DirtyReason.DiscoveredDepMissing.class, reason.get());
  }
}
