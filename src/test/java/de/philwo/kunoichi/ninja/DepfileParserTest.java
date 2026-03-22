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

package de.philwo.kunoichi.ninja;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.philwo.kunoichi.ninja.DepfileParser.Depfile;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class DepfileParserTest {

  @Test
  void testSimple() {
    Depfile result = DepfileParser.parse("foo.o: foo.c\n");
    assertEquals("foo.o", result.output());
    assertEquals(List.of(Path.of("foo.c")), result.deps());
  }

  @Test
  void testMultipleDeps() {
    Depfile result = DepfileParser.parse("foo.o: foo.c bar.h baz.h\n");
    assertEquals("foo.o", result.output());
    assertEquals(List.of(Path.of("foo.c"), Path.of("bar.h"), Path.of("baz.h")), result.deps());
  }

  @Test
  void testLineContinuation() {
    // Use \\ in text blocks to get a literal backslash (Java text blocks treat \<newline>
    // as a line join escape, so we need \\ to produce a real backslash in the output).
    Depfile result =
        DepfileParser.parse(
            """
            foo.o: foo.c \\
              bar.h \\
              baz.h
            """);
    assertEquals("foo.o", result.output());
    assertEquals(List.of(Path.of("foo.c"), Path.of("bar.h"), Path.of("baz.h")), result.deps());
  }

  @Test
  void testCrlfContinuation() {
    Depfile result = DepfileParser.parse("foo.o: foo.c \\\r\n  bar.h\r\n");
    assertEquals("foo.o", result.output());
    assertEquals(List.of(Path.of("foo.c"), Path.of("bar.h")), result.deps());
  }

  @Test
  void testEscapedSpace() {
    Depfile result = DepfileParser.parse("foo.o: path\\ with\\ spaces.h\n");
    assertEquals("foo.o", result.output());
    assertEquals(List.of(Path.of("path with spaces.h")), result.deps());
  }

  @Test
  void testEscapedHash() {
    Depfile result = DepfileParser.parse("foo.o: file\\#2.h\n");
    assertEquals("foo.o", result.output());
    assertEquals(List.of(Path.of("file#2.h")), result.deps());
  }

  @Test
  void testAbsolutePaths() {
    Depfile result = DepfileParser.parse("foo.o: /usr/include/stdio.h /usr/include/stdlib.h\n");
    assertEquals("foo.o", result.output());
    assertEquals(
        List.of(Path.of("/usr/include/stdio.h"), Path.of("/usr/include/stdlib.h")), result.deps());
  }

  @Test
  void testNoDeps() {
    Depfile result = DepfileParser.parse("foo.o:\n");
    assertEquals("foo.o", result.output());
    assertTrue(result.deps().isEmpty());
  }

  @Test
  void testNoTrailingNewline() {
    Depfile result = DepfileParser.parse("foo.o: foo.c");
    assertEquals("foo.o", result.output());
    assertEquals(List.of(Path.of("foo.c")), result.deps());
  }

  @Test
  void testGccStyleOutput() {
    // Realistic GCC -MD output with many headers.
    Depfile result =
        DepfileParser.parse(
            """
            main.o: main.c /usr/include/stdio.h \\
              /usr/include/x86_64-linux-gnu/bits/types.h \\
              /usr/include/x86_64-linux-gnu/bits/typesizes.h \\
              config.h utils.h
            """);
    assertEquals("main.o", result.output());
    assertEquals(6, result.deps().size());
    assertEquals(Path.of("main.c"), result.deps().getFirst());
    assertEquals(Path.of("utils.h"), result.deps().getLast());
  }

  @Test
  void testEmptyContent() {
    assertThrows(IllegalArgumentException.class, () -> DepfileParser.parse(""));
  }

  @Test
  void testWhitespaceOnly() {
    assertThrows(IllegalArgumentException.class, () -> DepfileParser.parse("   \n  \n"));
  }

  @Test
  void testMissingColon() {
    assertThrows(IllegalArgumentException.class, () -> DepfileParser.parse("foo.o foo.c\n"));
  }

  @Test
  void testDepsAreImmutable() {
    Depfile result = DepfileParser.parse("foo.o: foo.c\n");
    assertThrows(UnsupportedOperationException.class, () -> result.deps().add(Path.of("x")));
  }
}
