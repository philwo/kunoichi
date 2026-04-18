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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BuildLogTest {

  @TempDir Path tempDir;

  @Test
  void emptyLogLoadFromMissingFile() {
    BuildLog log = BuildLog.load(tempDir.resolve("nonexistent"));
    assertTrue(log.isEmpty());
    assertTrue(log.get(Path.of("foo.o")).isEmpty());
  }

  @Test
  void roundTrip() throws Exception {
    var log = new BuildLog();
    var entry1 = new BuildLog.Entry(100, 200, 300, Path.of("out.o"), 12345L);
    var entry2 = new BuildLog.Entry(400, 500, 600, Path.of("sub/lib.a"), -99L);
    log.record(entry1);
    log.record(entry2);

    Path file = tempDir.resolve(".ninja_log");
    log.save(file);

    BuildLog loaded = BuildLog.load(file);
    if (loaded.get(Path.of("out.o")).orElseThrow() instanceof BuildLog.Entry e) {
      assertEquals(100, e.startTimeMs());
      assertEquals(200, e.endTimeMs());
      assertEquals(300, e.mtimeMs());
      assertEquals(Path.of("out.o"), e.output());
      assertEquals(12345L, e.commandHash());
    }
    if (loaded.get(Path.of("sub/lib.a")).orElseThrow() instanceof BuildLog.Entry e) {
      assertEquals(400, e.startTimeMs());
      assertEquals(500, e.endTimeMs());
      assertEquals(600, e.mtimeMs());
      assertEquals(-99L, e.commandHash());
    }
    assertTrue(loaded.get(Path.of("missing")).isEmpty());
  }

  @Test
  void saveWritesNinjaV5Header() throws Exception {
    var log = new BuildLog();
    log.record(new BuildLog.Entry(1, 2, 3, Path.of("x"), 42L));
    Path file = tempDir.resolve(".ninja_log");
    log.save(file);

    String content = Files.readString(file);
    assertTrue(content.startsWith("# ninja log v5\n"));
    assertTrue(content.contains("x"));
  }

  @Test
  void loadSkipsMalformedLines() throws Exception {
    Path file = tempDir.resolve(".ninja_log");
    Files.writeString(
        file,
        """
        # ninja log v5
        100\t200\t300\tout.o\t42
        bad line
        400\t500\tout2.o
        """);
    BuildLog log = BuildLog.load(file);
    assertTrue(log.get(Path.of("out.o")).isPresent());
    assertTrue(log.get(Path.of("out2.o")).isEmpty());
  }

  @Test
  void loadReturnsEmptyOnWrongHeader() throws Exception {
    Path file = tempDir.resolve(".ninja_log");
    Files.writeString(file, "# ninja log v4\n100\t200\t300\tout.o\t42\n");
    BuildLog log = BuildLog.load(file);
    assertTrue(log.isEmpty());
  }

  @Test
  void recordOverwritesPreviousEntry() {
    var log = new BuildLog();
    log.record(new BuildLog.Entry(1, 2, 3, Path.of("x"), 10L));
    log.record(new BuildLog.Entry(4, 5, 6, Path.of("x"), 20L));

    if (log.get(Path.of("x")).orElseThrow() instanceof BuildLog.Entry e) {
      assertEquals(6, e.mtimeMs());
      assertEquals(20L, e.commandHash());
    }
  }

  @Test
  void hashCommandIsDeterministic() {
    long h1 = BuildLog.hashCommand("echo hello > out.txt");
    long h2 = BuildLog.hashCommand("echo hello > out.txt");
    assertEquals(h1, h2);
  }

  @Test
  void hashCommandDiffersForDifferentCommands() {
    long h1 = BuildLog.hashCommand("echo v1 > out.txt");
    long h2 = BuildLog.hashCommand("echo v2 > out.txt");
    assertTrue(h1 != h2);
  }
}
