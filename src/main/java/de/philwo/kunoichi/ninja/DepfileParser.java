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

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Parses GCC/Clang-style Makefile dependency files ({@code .d} files) as produced by {@code gcc
 * -MD} or {@code clang -MD}.
 *
 * <p>The format is:
 *
 * <pre>
 * output.o: input.c header1.h \
 *   header2.h header3.h
 * </pre>
 *
 * <p>Parsing is done in two passes: first, backslash-newline continuations are normalized to
 * spaces, producing a single logical line. Then the line is split on the first {@code :} to
 * separate the output name from its dependencies.
 */
public final class DepfileParser {

  /** The result of parsing a depfile: the output name and its discovered dependencies. */
  public record Depfile(String output, List<Path> deps) {
    public Depfile {
      deps = List.copyOf(deps);
    }
  }

  /**
   * Parses the content of a {@code .d} file.
   *
   * @param content the full text content of the depfile
   * @return the parsed depfile entry
   * @throws IllegalArgumentException if the content cannot be parsed
   */
  public static Depfile parse(String content) {
    // Pass 1: Normalize line continuations (\<newline>) to spaces.
    String normalized = normalizeContinuations(content);

    // Find the ':' separator between output and deps.
    int colonPos = findSeparatorColon(normalized);
    if (colonPos < 0) {
      throw new IllegalArgumentException("depfile missing ':' separator");
    }

    // Pass 2: Extract output and deps, unescaping paths.
    String output = unescapePath(normalized.substring(0, colonPos).strip());
    if (output.isEmpty()) {
      throw new IllegalArgumentException("depfile has no output name");
    }

    List<Path> deps = tokenizePaths(normalized, colonPos + 1);
    return new Depfile(output, deps);
  }

  /** Replaces backslash-newline sequences with a single space, collapsing continuation lines. */
  private static String normalizeContinuations(String content) {
    int backslash = content.indexOf('\\');
    if (backslash < 0) {
      return content; // fast path: no escapes at all
    }
    var sb = new StringBuilder(content.length());
    int i = 0;
    while (i < content.length()) {
      char c = content.charAt(i);
      if (c == '\\' && i + 1 < content.length()) {
        char next = content.charAt(i + 1);
        if (next == '\n') {
          sb.append(' ');
          i += 2;
          continue;
        }
        if (next == '\r') {
          sb.append(' ');
          i += (i + 2 < content.length() && content.charAt(i + 2) == '\n') ? 3 : 2;
          continue;
        }
      }
      sb.append(c);
      i++;
    }
    return sb.toString();
  }

  /** Finds the first unescaped {@code :} in the string. */
  private static int findSeparatorColon(String s) {
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == '\\') {
        i++; // skip the escaped character
      } else if (c == ':') {
        return i;
      }
    }
    return -1;
  }

  /** Unescapes a single path: {@code \<space>} → space, {@code \#} → {@code #}. */
  private static String unescapePath(String s) {
    if (s.indexOf('\\') < 0) {
      return s;
    }
    var sb = new StringBuilder(s.length());
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == '\\' && i + 1 < s.length()) {
        char next = s.charAt(i + 1);
        if (next == ' ' || next == '#') {
          sb.append(next);
          i++;
          continue;
        }
      }
      sb.append(c);
    }
    return sb.toString();
  }

  /** Tokenizes the dependency portion of a normalized depfile line into paths. */
  private static List<Path> tokenizePaths(String s, int start) {
    var paths = new ArrayList<Path>();
    int i = start;
    int len = s.length();
    while (i < len) {
      // Skip whitespace.
      while (i < len && isWhitespace(s.charAt(i))) {
        i++;
      }
      if (i >= len) {
        break;
      }

      // Read one path token, handling \<space> and \# escapes.
      var path = new StringBuilder();
      while (i < len && !isWhitespace(s.charAt(i))) {
        char c = s.charAt(i);
        if (c == '\\' && i + 1 < len) {
          char next = s.charAt(i + 1);
          if (next == ' ' || next == '#') {
            path.append(next);
            i += 2;
            continue;
          }
        }
        path.append(c);
        i++;
      }
      if (!path.isEmpty()) {
        paths.add(Path.of(path.toString()));
      }
    }
    return paths;
  }

  private static boolean isWhitespace(char c) {
    return c == ' ' || c == '\t' || c == '\n' || c == '\r';
  }

  private DepfileParser() {}
}
