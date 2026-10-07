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

package com.googlesource.gerrit.plugins.reviewai.review;

import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritClientPatchSetHelper;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.patch.PatchContextBudget;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.localization.Localizer;
import com.googlesource.gerrit.plugins.reviewai.review.topic.TopicPatchSetReviewMerger;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/** Says what the patch sent to the AI contained, for the review message and the request preview. */
final class ReviewContextSummary {
  private ReviewContextSummary() {}

  /** The summary, or null when the texts are not available (the summary is informational). */
  static String format(
      Localizer localizer,
      Configuration config,
      PatchContextBudget.Result result,
      Integer reviewedChangeCount) {
    for (String key :
        List.of(
            "message.review.context",
            "message.review.context.change",
            "message.review.context.group",
            "message.review.context.full",
            "message.review.context.lines",
            "message.review.context.shortened",
            "message.review.context.shortened.level")) {
      if (localizer == null || localizer.getText(key) == null) {
        return null;
      }
    }
    String patch =
        reviewedChangeCount != null && reviewedChangeCount > 1
            ? String.format(localizer.getText("message.review.context.group"), reviewedChangeCount)
            : localizer.getText("message.review.context.change");
    String context =
        config.getPatchFullFileMaxBytes() > 0
            ? String.format(
                localizer.getText("message.review.context.full"),
                config.getPatchFullFileMaxBytes() / 1024)
            : String.format(
                localizer.getText("message.review.context.lines"), config.getPatchContextLines());
    if (result.shortened()) {
      List<String> levels = new ArrayList<>();
      for (Map.Entry<Integer, Integer> level : result.shortenedFilesByContext().entrySet()) {
        levels.add(
            String.format(
                localizer.getText("message.review.context.shortened.level"),
                level.getValue(),
                level.getValue() == 1 ? "file" : "files",
                level.getKey()));
      }
      context =
          String.format(
              localizer.getText("message.review.context.shortened"),
              context,
              config.getPatchContextBudgetLines(),
              String.join(", ", levels));
    }
    int generatedFiles = countGeneratedFiles(result.patch());
    if (generatedFiles > 0 && localizer.getText("message.review.context.generated") != null) {
      context =
          String.format(
              localizer.getText("message.review.context.generated"),
              context,
              generatedFiles,
              generatedFiles == 1 ? "file" : "files");
    }
    int contextOnlyChanges =
        countOccurrences(result.patch(), TopicPatchSetReviewMerger.CONTEXT_ONLY_MARKER);
    if (contextOnlyChanges > 0
        && localizer.getText("message.review.context.context.only") != null) {
      context =
          String.format(
              localizer.getText("message.review.context.context.only"),
              context,
              contextOnlyChanges,
              contextOnlyChanges == 1 ? "change" : "changes");
    }
    return String.format(
        localizer.getText("message.review.context"),
        patch,
        result.files(),
        result.lines(),
        approximateTokens(result.patch().length()),
        context);
  }

  /**
   * Tells the AI which changed files the patch shows only in part, so that it reads them with
   * get_content instead of assuming that the patch holds the whole file.
   */
  static String patchNote(PatchContextBudget.Result result) {
    return "NOTE: to fit the review budget, these changed files show only some lines of context"
        + " around each change, not their whole content; read them with get_content when you need"
        + " more: "
        + result.shortenedFiles().entrySet().stream()
            .map(file -> file.getKey() + " (" + file.getValue() + " lines)")
            .collect(Collectors.joining(", "))
        + ".";
  }

  private static int countGeneratedFiles(String patch) {
    return countOccurrences(patch, GerritClientPatchSetHelper.GENERATED_FILE_MARKER);
  }

  private static int countOccurrences(String patch, String marker) {
    int count = 0;
    for (int index = patch.indexOf(marker); index >= 0; index = patch.indexOf(marker, index + 1)) {
      count++;
    }
    return count;
  }

  private static String approximateTokens(int characters) {
    int tokens = characters / 4;
    return tokens < 1000
        ? String.valueOf(tokens)
        : String.format(Locale.ROOT, "%.1fk", tokens / 1000.0).replace(".0k", "k");
  }
}
