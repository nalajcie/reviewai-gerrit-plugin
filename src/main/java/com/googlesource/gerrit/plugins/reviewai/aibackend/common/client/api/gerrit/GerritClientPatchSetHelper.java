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

import static com.googlesource.gerrit.plugins.reviewai.settings.Settings.COMMIT_MESSAGE_FILTER_OUT_PREFIXES;
import static com.googlesource.gerrit.plugins.reviewai.settings.Settings.GERRIT_COMMIT_MESSAGE_PREFIX;
import static com.googlesource.gerrit.plugins.reviewai.utils.FileUtils.isFileExtensionEnabled;
import static com.googlesource.gerrit.plugins.reviewai.utils.FileUtils.isGeneratedFile;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class GerritClientPatchSetHelper {
  private static final Pattern DIFF_START_PATTERN = Pattern.compile("(?m)^diff --git ");
  private static final Pattern EXTRACT_B_FILENAMES_FROM_PATCH_SET =
      Pattern.compile("^diff --git .*? b/(.*)$", Pattern.MULTILINE);
  private static final Pattern GITLINK_MODE_PATTERN =
      Pattern.compile(
          "(?m)^(?:index \\S+ 160000|(?:new|deleted) file mode 160000|(?:old|new) mode 160000)$");
  private static final Pattern OLD_GITLINK_COMMIT_PATTERN =
      Pattern.compile("(?m)^-Subproject commit (\\S+)$");
  private static final Pattern NEW_GITLINK_COMMIT_PATTERN =
      Pattern.compile("(?m)^\\+Subproject commit (\\S+)$");
  private static final String NO_GITLINK_COMMIT = "(none)";
  public static final String GITLINK_LINE_PREFIX = "submodule ";
  // Lists the changed files whose type is not reviewed, so that an agent that sees no diff does not
  // call the commit empty (20783: two config files, "the commit is now completely empty").
  public static final String FILTERED_FILES_NOTE =
      "ReviewAI note: this patch also changes %d file(s) whose type ReviewAI does not review"
          + " (`enabledFileExtensions`/`disabledFileExtensions`); their diff is not shown, so do not"
          + " review them, but do not treat the patch as empty or as missing them: %s";
  static final int FILTERED_FILES_NOTE_MAX_FILES = 30;

  public static final String GENERATED_FILE_PLACEHOLDER =
      "GENERATED CODE, NOT FOR REVIEW (`generatedFilePattern`): %d lines added, %d removed;"
          + " the content is not shown. Do not review or comment on this file; it is listed only so"
          + " that the rest of the change can be understood.";
  public static final String GENERATED_FILE_MARKER = "GENERATED CODE, NOT FOR REVIEW ";
  private static final String FORMAT_PATCH_SIGNATURE = "\n-- \n";
  private static final Pattern FORMAT_PATCH_FROM_LINE = Pattern.compile("^From [0-9a-f]{40} .*");
  // The line that ends the commit message of a format-patch; the diff (or a diffstat) follows.
  private static final String COMMIT_MESSAGE_END = "---";
  private static final String CHANGE_ID_PREFIX =
      COMMIT_MESSAGE_FILTER_OUT_PREFIXES.get("CHANGE_ID") + " ";
  private static final String GERRIT_COMMIT_MESSAGE_PATTERN =
      "^.*?" + GERRIT_COMMIT_MESSAGE_PREFIX + "(?:\\[[^\\]]+\\] )?";

  public static String filterPatchWithCommitMessage(String formattedPatch) {
    // Remove Patch heading up to the Date annotation, so that the commit message is included.
    // Additionally, remove
    // the change type between brackets
    Pattern CONFIG_ID_HEADING_PATTERN =
        Pattern.compile(GERRIT_COMMIT_MESSAGE_PATTERN, Pattern.DOTALL);
    String result =
        CONFIG_ID_HEADING_PATTERN.matcher(formattedPatch).replaceAll(GERRIT_COMMIT_MESSAGE_PREFIX);
    log.debug("Patch filtered with commit message: {}", result);
    return result;
  }

  /**
   * Removes the commit message from a {@code git format-patch} style patch: every block from the
   * patch heading ({@code From <sha> ...} or {@code Subject: }) through the {@code ---} line that
   * ends the commit message (the last one before the diff). Trailers after the {@code Change-Id} (a
   * {@code (cherry picked from commit ...)} line, {@code Signed-off-by}) go with it. The patch of a
   * review group holds one block per member; each is removed, and the member headers that the
   * plugin adds around them are kept.
   */
  public static String filterPatchWithoutCommitMessage(GerritChange change, String formattedPatch) {
    if (formattedPatch == null || formattedPatch.isEmpty()) {
      return formattedPatch;
    }
    StringBuilder result = new StringBuilder(formattedPatch.length());
    List<String> commitMessage = null;
    for (String line : formattedPatch.split("(?<=\n)")) {
      String content = line.stripTrailing();
      // Inside a heading, "Subject:" follows "From <sha>", "From:" and "Date:"; it starts the next
      // member's commit message only after this one has ended.
      boolean blockStart =
          FORMAT_PATCH_FROM_LINE.matcher(content).matches()
              || content.startsWith(GERRIT_COMMIT_MESSAGE_PREFIX)
                  && (commitMessage == null || hasCommitMessageEnd(commitMessage));
      if (commitMessage != null && (blockStart || content.startsWith("diff --git "))) {
        appendWithoutCommitMessage(result, commitMessage);
        commitMessage = null;
      }
      if (blockStart) {
        commitMessage = new ArrayList<>();
      }
      if (commitMessage != null) {
        commitMessage.add(line);
      } else {
        result.append(line);
      }
    }
    if (commitMessage != null) {
      appendWithoutCommitMessage(result, commitMessage);
    }
    String filteredPatch = result.toString();
    log.debug(
        "Patch of change {} filtered without commit message: {}",
        change == null ? "?" : change.getFullChangeId(),
        filteredPatch);
    return filteredPatch;
  }

  private static boolean hasCommitMessageEnd(List<String> block) {
    return lastIndexOf(block, line -> COMMIT_MESSAGE_END.equals(line.stripTrailing())) >= 0;
  }

  /**
   * Appends what follows the commit message of a block: the lines after its last {@code ---} line;
   * without one, the lines after its last {@code Change-Id:} line; without either, the whole block.
   */
  private static void appendWithoutCommitMessage(StringBuilder result, List<String> block) {
    int end = lastIndexOf(block, line -> COMMIT_MESSAGE_END.equals(line.stripTrailing()));
    if (end < 0) {
      end = lastIndexOf(block, line -> line.startsWith(CHANGE_ID_PREFIX));
    }
    block.subList(end + 1, block.size()).forEach(result::append);
  }

  private static int lastIndexOf(List<String> lines, java.util.function.Predicate<String> matches) {
    for (int i = lines.size() - 1; i >= 0; i--) {
      if (matches.test(lines.get(i))) {
        return i;
      }
    }
    return -1;
  }

  public static List<String> extractFilesFromPatch(String formattedPatch) {
    Matcher extractFilenameMatcher = EXTRACT_B_FILENAMES_FROM_PATCH_SET.matcher(formattedPatch);
    List<String> files = new ArrayList<>();
    while (extractFilenameMatcher.find()) {
      files.add(extractFilenameMatcher.group(1));
      log.debug("File extracted from patch: {}", extractFilenameMatcher.group(1));
    }
    log.debug("Total files extracted from patch: {}", files.size());
    return files;
  }

  public static String filterPatchByEnabledFileExtensions(
      String formattedPatch,
      List<String> enabledFileExtensions,
      List<String> disabledFileExtensions) {
    return filterPatchByEnabledFileExtensions(
        formattedPatch, enabledFileExtensions, disabledFileExtensions, false);
  }

  /**
   * Filters the patch sections by file extension. When {@code keepGitlinks} is set, sections that
   * update a gitlink (submodule pointer) are kept regardless of the extension filters.
   */
  public static String filterPatchByEnabledFileExtensions(
      String formattedPatch,
      List<String> enabledFileExtensions,
      List<String> disabledFileExtensions,
      boolean keepGitlinks) {
    List<Integer> diffSectionStarts = diffSectionStarts(formattedPatch);
    if (diffSectionStarts.isEmpty()) {
      return formattedPatch;
    }

    StringBuilder keptSections = new StringBuilder();
    List<String> filteredFiles = new ArrayList<>();
    for (String diffSection : diffSections(formattedPatch, diffSectionStarts)) {
      String filename = extractFilenameFromPatchSection(diffSection);
      if (filename != null
          && ((keepGitlinks && isGitlinkSection(diffSection))
              || isFileExtensionEnabled(filename, enabledFileExtensions, disabledFileExtensions))) {
        keptSections.append(diffSection);
      } else if (filename != null) {
        filteredFiles.add(filename);
      }
    }

    StringBuilder filteredPatch = new StringBuilder();
    filteredPatch.append(formattedPatch, 0, diffSectionStarts.getFirst());
    if (!filteredFiles.isEmpty()) {
      filteredPatch.append(filteredFilesNote(filteredFiles)).append("\n\n");
    }
    filteredPatch.append(keptSections);
    String result = filteredPatch.toString();
    log.debug("Patch filtered by enabled file extensions: {}", result);
    return result;
  }

  private static String filteredFilesNote(List<String> filteredFiles) {
    String files =
        filteredFiles.stream()
            .limit(FILTERED_FILES_NOTE_MAX_FILES)
            .map(file -> "`" + file + "`")
            .collect(java.util.stream.Collectors.joining(", "));
    if (filteredFiles.size() > FILTERED_FILES_NOTE_MAX_FILES) {
      files += String.format(" and %d more", filteredFiles.size() - FILTERED_FILES_NOTE_MAX_FILES);
    }
    return String.format(FILTERED_FILES_NOTE, filteredFiles.size(), files) + ".";
  }

  /**
   * Replaces each gitlink (submodule pointer) diff section with a single readable line of the form
   * {@code submodule <path>: <old-sha> -> <new-sha>}, keeping the {@code diff --git} header so that
   * the section is still attributed to its path.
   */
  public static String renderGitlinkDiffs(String formattedPatch) {
    List<Integer> diffSectionStarts = diffSectionStarts(formattedPatch);
    if (diffSectionStarts.isEmpty()) {
      return formattedPatch;
    }
    StringBuilder renderedPatch = new StringBuilder();
    renderedPatch.append(formattedPatch, 0, diffSectionStarts.getFirst());
    for (String diffSection : diffSections(formattedPatch, diffSectionStarts)) {
      String filename = extractFilenameFromPatchSection(diffSection);
      if (filename == null || !GITLINK_MODE_PATTERN.matcher(diffSection).find()) {
        renderedPatch.append(diffSection);
        continue;
      }
      String header = diffSection.lines().findFirst().orElse("");
      renderedPatch
          .append(header)
          .append('\n')
          .append(GITLINK_LINE_PREFIX)
          .append(filename)
          .append(": ")
          .append(firstGroup(OLD_GITLINK_COMMIT_PATTERN, diffSection))
          .append(" -> ")
          .append(firstGroup(NEW_GITLINK_COMMIT_PATTERN, diffSection))
          .append('\n');
    }
    return renderedPatch.toString();
  }

  /**
   * Replaces the diff section of each generated file (matching {@code generatedFilePatterns}) with
   * a placeholder that names the file, says it is generated code not for review and gives its added
   * and removed line counts, keeping the {@code diff --git} header so that the section is still
   * attributed to its path.
   */
  public static String replaceGeneratedFileDiffs(
      String formattedPatch, List<String> generatedFilePatterns) {
    if (generatedFilePatterns == null || generatedFilePatterns.isEmpty()) {
      return formattedPatch;
    }
    List<Integer> diffSectionStarts = diffSectionStarts(formattedPatch);
    if (diffSectionStarts.isEmpty()) {
      return formattedPatch;
    }
    StringBuilder replacedPatch = new StringBuilder();
    replacedPatch.append(formattedPatch, 0, diffSectionStarts.getFirst());
    for (String diffSection : diffSections(formattedPatch, diffSectionStarts)) {
      String filename = extractFilenameFromPatchSection(diffSection);
      if (filename == null || !isGeneratedFile(filename, generatedFilePatterns)) {
        replacedPatch.append(diffSection);
        continue;
      }
      // The last section of a format-patch carries the "-- " signature, which is kept.
      int signature = diffSection.indexOf(FORMAT_PATCH_SIGNATURE);
      String diff = signature < 0 ? diffSection : diffSection.substring(0, signature + 1);
      int added = 0;
      int removed = 0;
      for (String line : diff.lines().skip(1).toList()) {
        if (line.startsWith("+") && !line.startsWith("+++ ")) {
          added++;
        } else if (line.startsWith("-") && !line.startsWith("--- ")) {
          removed++;
        }
      }
      replacedPatch
          .append(diff.lines().findFirst().orElse(""))
          .append('\n')
          .append(String.format(GENERATED_FILE_PLACEHOLDER, added, removed))
          .append('\n');
      if (signature >= 0) {
        replacedPatch.append(diffSection, signature + 1, diffSection.length());
      }
    }
    return replacedPatch.toString();
  }

  /**
   * Lists the files of a patch, one line each: the path with its added and removed line counts, the
   * readable gitlink line of a submodule update, or the path marked as generated code.
   */
  public static List<String> summarizeDiffs(String formattedPatch) {
    List<String> files = new ArrayList<>();
    List<Integer> diffSectionStarts = diffSectionStarts(formattedPatch);
    for (String diffSection : diffSections(formattedPatch, diffSectionStarts)) {
      String filename = extractFilenameFromPatchSection(diffSection);
      if (filename == null) {
        continue;
      }
      List<String> lines = diffSection.lines().skip(1).toList();
      String gitlink =
          lines.stream()
              .filter(line -> line.startsWith(GITLINK_LINE_PREFIX))
              .findFirst()
              .orElse(null);
      if (gitlink != null) {
        files.add(gitlink);
        continue;
      }
      if (lines.stream().anyMatch(line -> line.startsWith(GENERATED_FILE_MARKER))) {
        files.add(filename + " (generated code)");
        continue;
      }
      int added = 0;
      int removed = 0;
      for (String line : lines) {
        if (line.equals("-- ")) {
          break;
        }
        if (line.startsWith("+") && !line.startsWith("+++ ")) {
          added++;
        } else if (line.startsWith("-") && !line.startsWith("--- ")) {
          removed++;
        }
      }
      files.add(filename + " (+" + added + " -" + removed + ")");
    }
    return files;
  }

  private static boolean isGitlinkSection(String diffSection) {
    return GITLINK_MODE_PATTERN.matcher(diffSection).find()
        || diffSection.lines().skip(1).findFirst().orElse("").startsWith(GITLINK_LINE_PREFIX);
  }

  private static String firstGroup(Pattern pattern, String text) {
    Matcher matcher = pattern.matcher(text);
    return matcher.find() ? matcher.group(1) : NO_GITLINK_COMMIT;
  }

  private static List<Integer> diffSectionStarts(String formattedPatch) {
    Matcher diffStartMatcher = DIFF_START_PATTERN.matcher(formattedPatch);
    List<Integer> diffSectionStarts = new ArrayList<>();
    while (diffStartMatcher.find()) {
      diffSectionStarts.add(diffStartMatcher.start());
    }
    return diffSectionStarts;
  }

  private static List<String> diffSections(String formattedPatch, List<Integer> starts) {
    List<String> diffSections = new ArrayList<>();
    for (int i = 0; i < starts.size(); i++) {
      int end = i + 1 < starts.size() ? starts.get(i + 1) : formattedPatch.length();
      diffSections.add(formattedPatch.substring(starts.get(i), end));
    }
    return diffSections;
  }

  private static String extractFilenameFromPatchSection(String diffSection) {
    Matcher extractFilenameMatcher = EXTRACT_B_FILENAMES_FROM_PATCH_SET.matcher(diffSection);
    if (!extractFilenameMatcher.find()) {
      return null;
    }
    return extractFilenameMatcher.group(1);
  }
}
