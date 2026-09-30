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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

public class PatchContextBudgetTest {
  private static final String PREAMBLE =
      String.join(
          "\n",
          "From 1234 Mon Sep 17 00:00:00 2001",
          "Subject: [PATCH] meter: fix rtc init",
          "",
          "Explain why.",
          "---",
          "");

  /** A whole-file diff of {@code lines} lines with one changed line at {@code changedLine}. */
  private static String fullFileDiff(String path, int lines, int... changedLines) {
    StringBuilder diff = new StringBuilder();
    diff.append("diff --git a/").append(path).append(" b/").append(path).append('\n');
    diff.append("index 1111111..2222222 100644\n");
    diff.append("--- a/").append(path).append('\n');
    diff.append("+++ b/").append(path).append('\n');
    diff.append("@@ -1,").append(lines).append(" +1,").append(lines).append(" @@\n");
    Set<Integer> changed = new java.util.HashSet<>();
    for (int line : changedLines) {
      changed.add(line);
    }
    for (int i = 1; i <= lines; i++) {
      if (changed.contains(i)) {
        diff.append("-old ").append(i).append('\n');
        diff.append("+new ").append(i).append('\n');
      } else {
        diff.append(" line ").append(i).append('\n');
      }
    }
    return diff.toString();
  }

  private static List<String> hunkHeaders(String patch) {
    List<String> headers = new ArrayList<>();
    for (String line : patch.split("\n")) {
      if (line.startsWith("@@")) {
        headers.add(line);
      }
    }
    return headers;
  }

  @Test
  public void patchWithinBudgetIsUnchanged() {
    String patch = PREAMBLE + fullFileDiff("a.c", 20, 10);

    PatchContextBudget.Result result = PatchContextBudget.fit(patch, 1000, 3);

    assertEquals(patch, result.patch());
    assertFalse(result.shortened());
    assertEquals(1, result.files());
    assertEquals(result.originalLines(), result.lines());
  }

  @Test
  public void zeroBudgetTurnsTheBudgetOff() {
    String patch = PREAMBLE + fullFileDiff("a.c", 200, 100);

    assertEquals(patch, PatchContextBudget.fit(patch, 0, 3).patch());
  }

  @Test
  public void shortensContextAroundTheChangeAndRecomputesTheHunkHeader() {
    String patch = PREAMBLE + fullFileDiff("a.c", 200, 100);

    PatchContextBudget.Result result = PatchContextBudget.fit(patch, 80, 3);

    // 25 lines before and after line 100: old and new lines 75..125
    assertEquals(List.of("@@ -75,51 +75,51 @@"), hunkHeaders(result.patch()));
    assertTrue(result.patch().startsWith(PREAMBLE));
    assertTrue(result.patch().contains(" line 75\n"));
    assertFalse(result.patch().contains(" line 74\n"));
    assertTrue(result.patch().contains("-old 100\n+new 100\n"));
    assertEquals(Map.of("a.c", 25), result.shortenedFiles());
    assertEquals(result.patch().split("\n").length, result.lines());
    assertTrue(result.lines() <= 80);
  }

  @Test
  public void goesDownToTheMinimumContextWhenNeeded() {
    String patch = PREAMBLE + fullFileDiff("a.c", 200, 100);

    PatchContextBudget.Result result = PatchContextBudget.fit(patch, 15, 3);

    assertEquals(List.of("@@ -97,7 +97,7 @@"), hunkHeaders(result.patch()));
    assertEquals(Map.of("a.c", 3), result.shortenedFiles());
  }

  @Test
  public void splitsDistantChangesIntoSeparateHunksAndKeepsCloseOnesTogether() {
    String patch = fullFileDiff("a.c", 300, 50, 55, 250);

    PatchContextBudget.Result result = PatchContextBudget.fit(patch, 40, 3);

    assertEquals(
        List.of("@@ -47,12 +47,12 @@", "@@ -247,7 +247,7 @@"), hunkHeaders(result.patch()));
  }

  @Test
  public void keepsAddedFilesAndTextOutsideFileDiffs() {
    String added =
        String.join(
            "\n",
            "diff --git a/new.c b/new.c",
            "new file mode 100644",
            "index 0000000..3333333",
            "--- /dev/null",
            "+++ b/new.c",
            "@@ -0,0 +1,3 @@",
            "+one",
            "+two",
            "+three",
            "");
    String patch =
        PREAMBLE
            + "ReviewAI review group members:\n- reviewai-topic-change-0/meter/: change 1\n\n"
            + fullFileDiff("reviewai-topic-change-0/meter/big.c", 300, 150)
            + added;

    PatchContextBudget.Result result = PatchContextBudget.fit(patch, 60, 3);

    assertTrue(result.patch().contains("ReviewAI review group members:\n"));
    assertTrue(result.patch().contains(added));
    assertEquals(Map.of("reviewai-topic-change-0/meter/big.c", 10), result.shortenedFiles());
    assertEquals(2, result.files());
  }

  @Test
  public void keepsTheNoNewlineMarkerWithItsLine() {
    String patch =
        String.join(
            "\n",
            "diff --git a/a.txt b/a.txt",
            "--- a/a.txt",
            "+++ b/a.txt",
            "@@ -1,40 +1,40 @@",
            String.join(
                "\n",
                java.util.stream.IntStream.rangeClosed(1, 39).mapToObj(i -> " l" + i).toList()),
            "-last",
            "\\ No newline at end of file",
            "+last!",
            "\\ No newline at end of file",
            "");

    PatchContextBudget.Result result = PatchContextBudget.fit(patch, 12, 3);

    assertEquals(List.of("@@ -37,4 +37,4 @@"), hunkHeaders(result.patch()));
    assertTrue(
        result
            .patch()
            .endsWith(
                "-last\n\\ No newline at end of file\n+last!\n\\ No newline at end of file\n"));
  }

  @Test
  public void shortensTheFileThatSavesMostFirst() {
    String patch = fullFileDiff("small.c", 60, 30) + fullFileDiff("big.c", 400, 200);

    PatchContextBudget.Result result = PatchContextBudget.fit(patch, 130, 3);

    // shortening big.c to 25 lines is enough; small.c keeps its whole content
    assertEquals(Map.of("big.c", 25), result.shortenedFiles());
    assertTrue(result.patch().contains(" line 1\n line 2\n"));
  }

  @Test
  public void reportsShortenedFilesByContext() {
    String patch = fullFileDiff("a.c", 400, 200) + fullFileDiff("b.c", 400, 200);

    PatchContextBudget.Result result = PatchContextBudget.fit(patch, 30, 3);

    assertEquals(Map.of(3, 2), result.shortenedFilesByContext());
    assertEquals(Set.of("a.c", "b.c"), PatchContextBudget.filePaths(patch));
  }

  @Test
  public void staysAboveBudgetWhenChangesAloneAreLonger() {
    String patch =
        fullFileDiff("a.c", 100, java.util.stream.IntStream.rangeClosed(1, 100).toArray());

    PatchContextBudget.Result result = PatchContextBudget.fit(patch, 10, 3);

    assertEquals(patch, result.patch());
    assertFalse(result.shortened());
    assertTrue(result.lines() > 10);
  }
}
