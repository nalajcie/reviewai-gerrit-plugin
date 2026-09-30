/*
 * Copyright (c) 2026. The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.patch;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fits a unified diff into a line budget by giving files less context around their hunks.
 *
 * <p>The patch is sent with whole changed files as context (patchFullFileMaxBytes). When it is
 * longer than the budget, the file whose shortening saves the most lines gets the next smaller
 * context (25, then 10 lines, then the configured minimum), until the patch fits or every file has
 * the minimum. Changed lines are never dropped. Lines outside file diffs (commit message, review
 * group headers) are kept as they are.
 */
public final class PatchContextBudget {
  static final int[] CONTEXT_LEVELS = {25, 10};

  private static final Pattern HUNK_HEADER =
      Pattern.compile("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@(.*)$");
  private static final Pattern DIFF_PATH = Pattern.compile("^diff --git a/(.+) b/(.+)$");

  private PatchContextBudget() {}

  /** The patch sent to the AI and what was shortened to fit the budget. */
  public record Result(
      String patch, int originalLines, int lines, int files, Map<String, Integer> shortenedFiles) {
    public boolean shortened() {
      return !shortenedFiles.isEmpty();
    }

    /** Number of shortened files by context lines, largest context first. */
    public Map<Integer, Integer> shortenedFilesByContext() {
      Map<Integer, Integer> counts = new TreeMap<>((a, b) -> Integer.compare(b, a));
      shortenedFiles.values().forEach(context -> counts.merge(context, 1, Integer::sum));
      return counts;
    }
  }

  /**
   * Returns the patch shortened to at most {@code budgetLines} lines where possible; with a budget
   * of 0 or less, or a patch that fits, the patch is returned unchanged.
   */
  public static Result fit(String patch, int budgetLines, int minContextLines) {
    List<Part> parts = parse(patch);
    int files = (int) parts.stream().filter(FileDiff.class::isInstance).count();
    int originalLines = lineCount(parts);
    if (budgetLines <= 0 || originalLines <= budgetLines || files == 0) {
      return new Result(patch, originalLines, originalLines, files, Map.of());
    }
    List<Integer> levels = new ArrayList<>();
    for (int level : CONTEXT_LEVELS) {
      if (level > minContextLines) {
        levels.add(level);
      }
    }
    levels.add(Math.max(0, minContextLines));

    List<FileDiff> diffs =
        parts.stream().filter(FileDiff.class::isInstance).map(FileDiff.class::cast).toList();
    int total = originalLines;
    while (total > budgetLines) {
      FileDiff best = null;
      int bestSaving = 0;
      List<String> bestLines = null;
      int bestLevel = 0;
      for (FileDiff diff : diffs) {
        int next = diff.levelIndex + 1;
        if (next >= levels.size()) {
          continue;
        }
        List<String> reduced = diff.withContext(levels.get(next));
        int saving = diff.current.size() - reduced.size();
        // A file that is already short at this level may save lines only at a smaller one.
        while (saving <= 0 && next + 1 < levels.size()) {
          next++;
          reduced = diff.withContext(levels.get(next));
          saving = diff.current.size() - reduced.size();
        }
        if (saving > bestSaving) {
          best = diff;
          bestSaving = saving;
          bestLines = reduced;
          bestLevel = next;
        }
      }
      if (best == null) {
        break;
      }
      best.current = bestLines;
      best.levelIndex = bestLevel;
      best.context = levels.get(bestLevel);
      total -= bestSaving;
    }

    Map<String, Integer> shortened = new LinkedHashMap<>();
    StringBuilder out = new StringBuilder();
    for (Part part : parts) {
      if (part instanceof FileDiff diff) {
        if (diff.context >= 0) {
          shortened.put(diff.path, diff.context);
        }
        diff.current.forEach(line -> out.append(line).append('\n'));
      } else {
        out.append(((Text) part).line).append('\n');
      }
    }
    if (!patch.endsWith("\n") && out.length() > 0) {
      out.setLength(out.length() - 1);
    }
    return new Result(out.toString(), originalLines, total, files, shortened);
  }

  /** The paths of a patch's file diffs as they appear in its {@code diff --git} lines. */
  public static Set<String> filePaths(String patch) {
    Set<String> paths = new LinkedHashSet<>();
    for (Part part : parse(patch)) {
      if (part instanceof FileDiff diff) {
        paths.add(diff.path);
      }
    }
    return paths;
  }

  private static int lineCount(List<Part> parts) {
    int count = 0;
    for (Part part : parts) {
      count += part instanceof FileDiff diff ? diff.current.size() : 1;
    }
    return count;
  }

  private sealed interface Part permits Text, FileDiff {}

  private record Text(String line) implements Part {}

  private static final class FileDiff implements Part {
    final String path;
    final List<String> header = new ArrayList<>();
    final List<Hunk> hunks = new ArrayList<>();
    final Map<Integer, List<String>> byContext = new HashMap<>();
    List<String> current;
    int levelIndex = -1;
    int context = -1;

    FileDiff(String path) {
      this.path = path;
    }

    List<String> original() {
      List<String> lines = new ArrayList<>(header);
      for (Hunk hunk : hunks) {
        lines.add(hunk.header);
        lines.addAll(hunk.lines);
      }
      return lines;
    }

    /** The file diff with at most {@code context} unchanged lines around each change. */
    List<String> withContext(int context) {
      return byContext.computeIfAbsent(
          context,
          ignored -> {
            List<String> lines = new ArrayList<>(header);
            for (Hunk hunk : hunks) {
              lines.addAll(hunk.withContext(context));
            }
            return lines;
          });
    }
  }

  private static final class Hunk {
    final String header;
    final int oldStart;
    final int newStart;
    final String section;
    final List<String> lines = new ArrayList<>();

    Hunk(String header, int oldStart, int newStart, String section) {
      this.header = header;
      this.oldStart = oldStart;
      this.newStart = newStart;
      this.section = section;
    }

    List<String> withContext(int context) {
      int size = lines.size();
      boolean[] keep = new boolean[size];
      for (int i = 0; i < size; i++) {
        if (isChange(lines.get(i))) {
          for (int j = Math.max(0, i - context); j <= Math.min(size - 1, i + context); j++) {
            keep[j] = true;
          }
        }
      }
      // "\ No newline at end of file" belongs to the line before it.
      for (int i = 1; i < size; i++) {
        if (lines.get(i).startsWith("\\") && keep[i - 1]) {
          keep[i] = true;
        }
      }
      List<String> out = new ArrayList<>();
      int oldLine = oldStart;
      int newLine = newStart;
      int i = 0;
      while (i < size) {
        if (!keep[i]) {
          String line = lines.get(i);
          if (!line.startsWith("\\")) {
            oldLine++;
            newLine++;
          }
          i++;
          continue;
        }
        int hunkOld = oldLine;
        int hunkNew = newLine;
        int oldCount = 0;
        int newCount = 0;
        List<String> body = new ArrayList<>();
        while (i < size && keep[i]) {
          String line = lines.get(i);
          body.add(line);
          if (line.startsWith("-")) {
            oldCount++;
            oldLine++;
          } else if (line.startsWith("+")) {
            newCount++;
            newLine++;
          } else if (!line.startsWith("\\")) {
            oldCount++;
            newCount++;
            oldLine++;
            newLine++;
          }
          i++;
        }
        out.add(
            "@@ -"
                + range(oldCount == 0 ? hunkOld - 1 : hunkOld, oldCount)
                + " +"
                + range(newCount == 0 ? hunkNew - 1 : hunkNew, newCount)
                + " @@"
                + section);
        out.addAll(body);
      }
      return out;
    }

    private static String range(int start, int count) {
      return count == 1 ? String.valueOf(start) : start + "," + count;
    }

    private static boolean isChange(String line) {
      return line.startsWith("+") || line.startsWith("-");
    }
  }

  private static List<Part> parse(String patch) {
    List<Part> parts = new ArrayList<>();
    String[] lines = patch.split("\n", -1);
    int end = lines.length;
    if (end > 0 && lines[end - 1].isEmpty()) {
      end--;
    }
    int i = 0;
    while (i < end) {
      Matcher diffPath = DIFF_PATH.matcher(lines[i]);
      if (!diffPath.matches()) {
        parts.add(new Text(lines[i]));
        i++;
        continue;
      }
      FileDiff diff = new FileDiff(diffPath.group(2));
      diff.header.add(lines[i++]);
      while (i < end && isHeaderLine(lines[i])) {
        diff.header.add(lines[i++]);
      }
      while (i < end) {
        Matcher hunkHeader = HUNK_HEADER.matcher(lines[i]);
        if (!hunkHeader.matches()) {
          break;
        }
        int oldRemaining = count(hunkHeader.group(2));
        int newRemaining = count(hunkHeader.group(4));
        Hunk hunk =
            new Hunk(
                lines[i],
                start(hunkHeader.group(1), oldRemaining),
                start(hunkHeader.group(3), newRemaining),
                hunkHeader.group(5));
        i++;
        while (i < end && (oldRemaining > 0 || newRemaining > 0 || lines[i].startsWith("\\"))) {
          String line = lines[i];
          if (line.startsWith("\\")) {
            hunk.lines.add(line);
          } else if (line.startsWith("-")) {
            oldRemaining--;
            hunk.lines.add(line);
          } else if (line.startsWith("+")) {
            newRemaining--;
            hunk.lines.add(line);
          } else if (line.startsWith(" ") || line.isEmpty()) {
            oldRemaining--;
            newRemaining--;
            hunk.lines.add(line.isEmpty() ? " " : line);
          } else {
            break;
          }
          i++;
        }
        diff.hunks.add(hunk);
      }
      diff.current = diff.original();
      parts.add(diff);
    }
    return parts;
  }

  private static boolean isHeaderLine(String line) {
    return line.startsWith("index ")
        || line.startsWith("--- ")
        || line.startsWith("+++ ")
        || line.startsWith("new file mode")
        || line.startsWith("deleted file mode")
        || line.startsWith("old mode")
        || line.startsWith("new mode")
        || line.startsWith("similarity index")
        || line.startsWith("dissimilarity index")
        || line.startsWith("rename from")
        || line.startsWith("rename to")
        || line.startsWith("copy from")
        || line.startsWith("copy to")
        || line.startsWith("Binary files");
  }

  private static int count(String value) {
    return value == null ? 1 : Integer.parseInt(value);
  }

  /** Line numbers of an empty range are the line before it; keep them as 1-based starts. */
  private static int start(String value, int count) {
    int start = Integer.parseInt(value);
    return count == 0 ? start + 1 : start;
  }
}
