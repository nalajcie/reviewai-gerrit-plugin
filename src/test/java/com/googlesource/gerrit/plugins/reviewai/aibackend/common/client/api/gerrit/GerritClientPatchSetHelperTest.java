/*
 * Copyright (c) 2026. Amarula Solutions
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

package com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

public class GerritClientPatchSetHelperTest {
  private static final String OLD_SHA = "1111111111111111111111111111111111111111";
  private static final String NEW_SHA = "2222222222222222222222222222222222222222";
  private static final String HEADER = "Subject: [PATCH] Update submodules\n\n";
  private static final String GITLINK_DIFF =
      String.join(
          "\n",
          "diff --git a/core-libs b/core-libs",
          "index 1111111..2222222 160000",
          "--- a/core-libs",
          "+++ b/core-libs",
          "@@ -1 +1 @@",
          "-Subproject commit " + OLD_SHA,
          "+Subproject commit " + NEW_SHA,
          "");
  private static final String NEW_GITLINK_DIFF =
      String.join(
          "\n",
          "diff --git a/dsp-libs b/dsp-libs",
          "new file mode 160000",
          "index 0000000..2222222",
          "--- /dev/null",
          "+++ b/dsp-libs",
          "@@ -0,0 +1 @@",
          "+Subproject commit " + NEW_SHA,
          "");
  private static final String FILE_DIFF =
      String.join(
          "\n",
          "diff --git a/README b/README",
          "--- a/README",
          "+++ b/README",
          "@@ -1 +1 @@",
          "-old",
          "+new",
          "");

  @Test
  public void rendersGitlinkUpdatesAsReadableLines() {
    String rendered =
        GerritClientPatchSetHelper.renderGitlinkDiffs(
            HEADER + GITLINK_DIFF + NEW_GITLINK_DIFF + FILE_DIFF);

    assertEquals(
        HEADER
            + "diff --git a/core-libs b/core-libs\n"
            + "submodule core-libs: "
            + OLD_SHA
            + " -> "
            + NEW_SHA
            + "\n"
            + "diff --git a/dsp-libs b/dsp-libs\n"
            + "submodule dsp-libs: (none) -> "
            + NEW_SHA
            + "\n"
            + FILE_DIFF,
        rendered);
  }

  @Test
  public void keepsGitlinksOnlyWhenRequested() {
    String patch = HEADER + GerritClientPatchSetHelper.renderGitlinkDiffs(GITLINK_DIFF) + FILE_DIFF;

    String withoutGitlinks =
        GerritClientPatchSetHelper.filterPatchByEnabledFileExtensions(
            patch, List.of("c"), List.of());
    String withGitlinks =
        GerritClientPatchSetHelper.filterPatchByEnabledFileExtensions(
            patch, List.of("c"), List.of(), true);

    assertEquals(
        HEADER
            + String.format(
                GerritClientPatchSetHelper.FILTERED_FILES_NOTE, 2, "`core-libs`, `README`")
            + ".\n\n",
        withoutGitlinks);
    assertTrue(withGitlinks.contains("submodule core-libs: "));
    assertFalse(withGitlinks.contains("diff --git a/README"));
    assertTrue(withGitlinks.contains("does not review (`enabled"));
    assertEquals(
        List.of("core-libs"), GerritClientPatchSetHelper.extractFilesFromPatch(withGitlinks));
  }

  @Test
  public void listsTheChangedFilesWhoseTypeIsNotReviewed() {
    String config =
        String.join(
            "\n",
            "diff --git a/_projects/ppb-som1/build.project b/_projects/ppb-som1/build.project",
            "--- a/_projects/ppb-som1/build.project",
            "+++ b/_projects/ppb-som1/build.project",
            "@@ -1 +1 @@",
            "-PPB_CFG_DEVNAME_IMU=ism330dlc",
            "+PPB_CFG_DEVNAME_IMU=lsm6dsv320x",
            "");
    String source = FILE_DIFF.replace("README", "main.c");

    String filtered =
        GerritClientPatchSetHelper.filterPatchByEnabledFileExtensions(
            HEADER + config + source, List.of("c"), List.of());

    assertTrue(
        filtered.startsWith(
            HEADER
                + String.format(
                    GerritClientPatchSetHelper.FILTERED_FILES_NOTE,
                    1,
                    "`_projects/ppb-som1/build.project`")));
    assertTrue(filtered.endsWith(source));
    assertFalse(filtered.contains("lsm6dsv320x"));
    assertEquals(List.of("main.c"), GerritClientPatchSetHelper.extractFilesFromPatch(filtered));
    // nothing is added when every file is shown
    assertEquals(
        HEADER + source,
        GerritClientPatchSetHelper.filterPatchByEnabledFileExtensions(
            HEADER + source, List.of("c"), List.of()));
  }

  @Test
  public void replacesGeneratedFileDiffsWithAPlaceholder() {
    String generated =
        String.join(
            "\n",
            "diff --git a/cosemsrv/generated/model_data.c b/cosemsrv/generated/model_data.c",
            "index 1111111..2222222 100644",
            "--- a/cosemsrv/generated/model_data.c",
            "+++ b/cosemsrv/generated/model_data.c",
            "@@ -1,3 +1,3 @@",
            " static const int a = 1;",
            "-static const int b = 2;",
            "+static const int b = 3;",
            "+static const int c = 4;",
            "-- ",
            "2.43.0",
            "");
    String patch = HEADER + FILE_DIFF + generated;

    String replaced =
        GerritClientPatchSetHelper.replaceGeneratedFileDiffs(patch, List.of("**/generated/**"));

    assertTrue(replaced.startsWith(HEADER + FILE_DIFF));
    assertTrue(
        replaced.contains(
            "diff --git a/cosemsrv/generated/model_data.c b/cosemsrv/generated/model_data.c\n"
                + String.format(GerritClientPatchSetHelper.GENERATED_FILE_PLACEHOLDER, 2, 1)
                + "\n"));
    assertTrue(replaced.contains("GENERATED CODE, NOT FOR REVIEW"));
    assertFalse(replaced.contains("static const int"));
    assertTrue(replaced.endsWith("-- \n2.43.0\n"));
    assertEquals(
        List.of("README", "cosemsrv/generated/model_data.c"),
        GerritClientPatchSetHelper.extractFilesFromPatch(replaced));
    assertEquals(patch, GerritClientPatchSetHelper.replaceGeneratedFileDiffs(patch, List.of()));
  }

  @Test
  public void summarizesFilesWithLineCountsGitlinksAndGeneratedCode() {
    String generated =
        GerritClientPatchSetHelper.replaceGeneratedFileDiffs(
            String.join(
                "\n",
                "diff --git a/gen/model.c b/gen/model.c",
                "--- a/gen/model.c",
                "+++ b/gen/model.c",
                "@@ -1 +1 @@",
                "-a",
                "+b",
                ""),
            List.of("gen/**"));
    String patch =
        HEADER
            + GerritClientPatchSetHelper.renderGitlinkDiffs(GITLINK_DIFF)
            + FILE_DIFF
            + generated;

    assertEquals(
        List.of(
            "submodule core-libs: " + OLD_SHA + " -> " + NEW_SHA,
            "README (+1 -1)",
            "gen/model.c (generated code)"),
        GerritClientPatchSetHelper.summarizeDiffs(patch));
  }

  @Test
  public void removesTrailersAfterTheChangeIdWithTheCommitMessage() {
    String patch =
        String.join(
            "\n",
            "Subject: [PATCH] fs: fix a leak",
            "",
            "Change-Id: I0123456789abcdef0123456789abcdef01234567",
            "(cherry picked from commit 89abcdef0123456789abcdef0123456789abcdef)",
            "Signed-off-by: A Developer <dev@example.com>",
            "---",
            "",
            FILE_DIFF);

    String filtered = GerritClientPatchSetHelper.filterPatchWithoutCommitMessage(null, patch);

    assertEquals("\n" + FILE_DIFF, filtered);
  }

  @Test
  public void removesTheWholeFormatPatchHeadingAndABodyWithASeparatorLine() {
    String patch =
        String.join(
            "\n",
            "From 0123456789abcdef0123456789abcdef01234567 Mon Sep 17 00:00:00 2001",
            "From: A Developer <dev@example.com>",
            "Date: Mon, 7 Dec 2026 10:00:00 +0100",
            "Subject: [PATCH] build: update",
            "",
            "Notes:",
            "---",
            "- first",
            "",
            "Change-Id: I0123456789abcdef0123456789abcdef01234567",
            "---",
            " README | 2 +-",
            "",
            FILE_DIFF);

    String filtered = GerritClientPatchSetHelper.filterPatchWithoutCommitMessage(null, patch);

    assertEquals(" README | 2 +-\n\n" + FILE_DIFF, filtered);
  }

  @Test
  public void removesEveryCommitMessageOfAReviewGroupAndKeepsTheMemberHeaders() {
    String member0 =
        String.join(
            "\n",
            "ReviewAI origin: reviewai-topic-change-0/core/",
            "Commit message path: reviewai-topic-change-0/core/COMMIT_MSG",
            "Subject: [PATCH] core: first",
            "",
            "Change-Id: I1111111111111111111111111111111111111111",
            "(cherry picked from commit 89abcdef0123456789abcdef0123456789abcdef)",
            "---",
            "",
            FILE_DIFF);
    String member1 =
        String.join(
            "\n",
            "ReviewAI origin: reviewai-topic-change-1/libs/",
            "Commit message path: reviewai-topic-change-1/libs/COMMIT_MSG",
            "Subject: [PATCH] libs: second",
            "",
            "Change-Id: I2222222222222222222222222222222222222222",
            "Signed-off-by: A Developer <dev@example.com>",
            "---",
            "",
            FILE_DIFF);
    String patch = "Review these Gerrit patch sets as one group.\n\n" + member0 + "\n" + member1;

    String filtered = GerritClientPatchSetHelper.filterPatchWithoutCommitMessage(null, patch);

    assertEquals(
        "Review these Gerrit patch sets as one group.\n\n"
            + "ReviewAI origin: reviewai-topic-change-0/core/\n"
            + "Commit message path: reviewai-topic-change-0/core/COMMIT_MSG\n"
            + "\n"
            + FILE_DIFF
            + "\n"
            + "ReviewAI origin: reviewai-topic-change-1/libs/\n"
            + "Commit message path: reviewai-topic-change-1/libs/COMMIT_MSG\n"
            + "\n"
            + FILE_DIFF,
        filtered);
    assertFalse(filtered.contains("cherry picked"));
    assertFalse(filtered.contains("Signed-off-by"));
  }

  @Test
  public void removesTheCommitMessageUpToTheChangeIdWithoutASeparator() {
    String patch =
        "Subject: [PATCH] fix\n\nChange-Id: I0123456789abcdef0123456789abcdef01234567\n"
            + FILE_DIFF;

    assertEquals(
        FILE_DIFF, GerritClientPatchSetHelper.filterPatchWithoutCommitMessage(null, patch));
  }

  @Test
  public void keepsAPatchWithoutCommitMessage() {
    assertEquals(
        FILE_DIFF, GerritClientPatchSetHelper.filterPatchWithoutCommitMessage(null, FILE_DIFF));
  }
}
