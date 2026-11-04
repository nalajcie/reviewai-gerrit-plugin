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

package com.googlesource.gerrit.plugins.reviewai.review;

import static com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritClientPatchSetHelper.extractFilesFromPatch;
import static com.googlesource.gerrit.plugins.reviewai.settings.Settings.GERRIT_PATCH_SET_FILENAME;

import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritClient;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.api.ai.AiResponseContent;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.ChangeSetData;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.data.ChangeSetDataHandler;
import com.googlesource.gerrit.plugins.reviewai.errors.exceptions.AiRequestSupersededException;
import com.googlesource.gerrit.plugins.reviewai.errors.exceptions.StalePatchSetException;
import com.googlesource.gerrit.plugins.reviewai.localization.Localizer;
import com.googlesource.gerrit.plugins.reviewai.localization.SystemMessageFormatter;
import com.googlesource.gerrit.plugins.reviewai.review.topic.ReviewGroupMember;
import com.googlesource.gerrit.plugins.reviewai.review.topic.TopicPatchSetReviewMerger;
import com.googlesource.gerrit.plugins.reviewai.review.topic.TopicReviewPatchSet;
import com.googlesource.gerrit.plugins.reviewai.utils.DiffStats;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;

@Slf4j
class TopicPatchSetReviewer {
  private final Configuration config;
  private final GerritClient gerritClient;
  private final ChangeSetData changeSetData;
  private final Localizer localizer;
  private final PatchSetReviewer patchSetReviewer;
  private final TopicPatchSetReviewMerger topicPatchSetReviewMerger;

  TopicPatchSetReviewer(
      Configuration config,
      GerritClient gerritClient,
      ChangeSetData changeSetData,
      Localizer localizer,
      PatchSetReviewer patchSetReviewer) {
    this(
        config,
        gerritClient,
        changeSetData,
        localizer,
        patchSetReviewer,
        new TopicPatchSetReviewMerger());
  }

  TopicPatchSetReviewer(
      Configuration config,
      GerritClient gerritClient,
      ChangeSetData changeSetData,
      Localizer localizer,
      PatchSetReviewer patchSetReviewer,
      TopicPatchSetReviewMerger topicPatchSetReviewMerger) {
    this.config = config;
    this.gerritClient = gerritClient;
    this.changeSetData = changeSetData;
    this.localizer = localizer;
    this.patchSetReviewer = patchSetReviewer;
    this.topicPatchSetReviewMerger = topicPatchSetReviewMerger;
  }

  void review(List<GerritChange> changes) throws Exception {
    review(changes, false);
  }

  void review(List<GerritChange> changes, boolean includeAiFailureDetails) throws Exception {
    log.debug("Starting topic review process for {} changes", changes.size());
    List<TopicReviewPatchSet> patchSets = new ArrayList<>();
    changeSetData.setReviewRepeatedCommentsMessage(null);
    // The review is a single call over the merged patch, but the limit applies per change: an
    // author can split a change, not a topic. Measuring the largest change keeps a topic of many
    // small
    // changes from being refused for being numerous, while still refusing one that is genuinely too
    // large. See PatchSetReviewer#getReviewReply(GerritChange, String, String).
    String largestChangePatch = "";
    int largestChangedLines = 0;
    for (GerritChange topicChange : changes) {
      gerritClient.requireCurrentRevision(topicChange);
      String patchSet = gerritClient.getPatchSet(topicChange);
      if (!patchSetReviewer.shouldSkipAiReviewForEmptyPatchSet(topicChange)) {
        int changedLines = DiffStats.changedLines(patchSet);
        if (changedLines > largestChangedLines) {
          largestChangedLines = changedLines;
          largestChangePatch = patchSet;
        }
        patchSets.add(topicPatchSetReviewMerger.patchSet(topicChange, patchSets.size(), patchSet));
      }
    }
    if (patchSets.size() < 2) {
      if (patchSets.isEmpty()) {
        log.debug("No topic patch sets remain after patch filtering.");
        return;
      }
      patchSetReviewer.review(patchSets.getFirst().change(), includeAiFailureDetails);
      return;
    }

    GerritChange primaryChange = patchSets.getFirst().change();
    reviewAndPublish(
        primaryChange,
        topicPatchSetReviewMerger.buildMergedPatchSet(patchSets),
        largestChangePatch,
        patchSets,
        includeAiFailureDetails,
        false);
  }

  /**
   * Reviews a multi-project review group as one merged patch. The first member is the change that
   * triggered the review. Members that are not reviewable are included as read-only context and
   * receive no comments or votes. When the merged patch, fitted to {@code patchContextBudgetLines},
   * exceeds {@code maxReviewLines}, each reviewable member is reviewed on its own, the triggering
   * change first, with the member list prepended to its patch.
   */
  void reviewGroup(List<ReviewGroupMember> members, boolean includeAiFailureDetails)
      throws Exception {
    reviewGroup(members, includeAiFailureDetails, false);
  }

  /**
   * Builds the AI requests of {@link #reviewGroup(List, boolean)} for the change set's request
   * preview, without publishing anything.
   */
  void previewGroup(List<ReviewGroupMember> members) throws Exception {
    reviewGroup(members, false, true);
  }

  private void reviewGroup(
      List<ReviewGroupMember> groupMembers, boolean includeAiFailureDetails, boolean preview)
      throws Exception {
    log.debug("Starting review group process for {} changes", groupMembers.size());
    List<TopicReviewPatchSet> patchSets = new ArrayList<>();
    Set<GerritChange> reviewableChanges = new HashSet<>();
    changeSetData.setReviewRepeatedCommentsMessage(null);
    changeSetData.setReviewContextSummary(null);
    GerritChange triggeringMember = groupMembers.getFirst().change();
    List<ReviewGroupMember> listedMembers = new ArrayList<>();
    for (ReviewGroupMember member : groupMembers) {
      GerritChange memberChange = member.change();
      if (memberChange.isMergeCommit() && memberChange != triggeringMember) {
        // A merge commit is listed for context only: its diff against the first parent is mostly
        // commits reviewed on their own branch.
        listedMembers.add(new ReviewGroupMember(memberChange, member.config(), false));
        continue;
      }
      String patchSet;
      try {
        gerritClient.requireCurrentRevision(memberChange);
        patchSet = gerritClient.getPatchSet(memberChange);
      } catch (StalePatchSetException | AiRequestSupersededException e) {
        throw e;
      } catch (Exception e) {
        if (memberChange == triggeringMember) {
          throw e;
        }
        // One unreadable member must not fail the review of the whole group.
        log.error(
            "Could not read the patch of review group member {}; listing it as context only",
            memberChange.getFullChangeId(),
            e);
        listedMembers.add(new ReviewGroupMember(memberChange, member.config(), false));
        continue;
      }
      listedMembers.add(member);
      if (!patchSetReviewer.shouldSkipAiReviewForEmptyPatchSet(memberChange)) {
        patchSets.add(
            topicPatchSetReviewMerger.reviewGroupPatchSet(
                memberChange, patchSets.size(), patchSet));
      }
      if (member.reviewable()) {
        reviewableChanges.add(memberChange);
      }
    }
    List<ReviewGroupMember> members = listedMembers;
    List<GerritChange> withoutReviewableFiles =
        members.stream()
            .filter(ReviewGroupMember::reviewable)
            .map(ReviewGroupMember::change)
            .filter(
                memberChange ->
                    patchSets.stream().noneMatch(patchSet -> patchSet.change() == memberChange))
            .toList();
    String withoutFilesNote = withoutReviewableFilesNote(withoutReviewableFiles);
    List<TopicReviewPatchSet> publishedPatchSets =
        patchSets.stream()
            .filter(patchSet -> reviewableChanges.contains(patchSet.change()))
            .toList();
    GerritChange triggeringChange = members.getFirst().change();
    // The note on members without reviewable files concerns the whole group: it goes once, to the
    // triggering change, or to the first reviewed change when the trigger gets no message.
    boolean triggerAnswered =
        withoutReviewableFiles.contains(triggeringChange)
            || publishedPatchSets.stream()
                .anyMatch(patchSet -> patchSet.change() == triggeringChange)
            || publishedPatchSets.isEmpty();
    changeSetData.setReviewGroupNote(withoutFilesNote);
    changeSetData.setReviewGroupNoteChange(
        triggerAnswered ? triggeringChange : publishedPatchSets.getFirst().change());
    if (withoutFilesNote != null) {
      changeSetData.reportProgress(withoutFilesNote);
      if (preview) {
        changeSetData.getRequestPreview().note(withoutFilesNote);
      }
    }
    try {
      reviewGroupPatchSets(
          members,
          patchSets,
          publishedPatchSets,
          withoutReviewableFiles,
          triggeringChange,
          includeAiFailureDetails,
          preview);
    } finally {
      changeSetData.setReviewGroupNote(null);
      changeSetData.setReviewGroupNoteChange(null);
    }
  }

  private void reviewGroupPatchSets(
      List<ReviewGroupMember> members,
      List<TopicReviewPatchSet> patchSets,
      List<TopicReviewPatchSet> publishedPatchSets,
      List<GerritChange> withoutReviewableFiles,
      GerritChange triggeringChange,
      boolean includeAiFailureDetails,
      boolean preview)
      throws Exception {
    // Published once, as the review group note (see reviewGroup)
    String withoutFilesNote = null;
    if (publishedPatchSets.isEmpty()) {
      log.debug("No reviewable review group patch sets remain after patch filtering.");
      reportTriggerWithoutFiles(
          triggeringChange,
          withoutReviewableFiles,
          withoutFilesNote,
          includeAiFailureDetails,
          preview);
      return;
    }
    GerritChange singleReviewedChange =
        publishedPatchSets.stream().anyMatch(patchSet -> patchSet.change() == triggeringChange)
            ? triggeringChange
            : publishedPatchSets.getFirst().change();
    if (patchSets.size() < 2) {
      withScopeNote(
          withoutFilesNote,
          preview,
          () ->
              reviewSingleGroupMember(
                  members, patchSets, singleReviewedChange, includeAiFailureDetails, preview));
      reportTriggerWithoutFiles(
          triggeringChange,
          withoutReviewableFiles,
          withoutFilesNote,
          includeAiFailureDetails,
          preview);
      return;
    }
    int changedLines = changedLines(publishedPatchSets);
    if (config.getReviewGroupSplitSingleProject()
        && publishedPatchSets.size() > 1
        && patchSets.stream().map(patchSet -> patchSet.change().getProjectName()).distinct().count()
            == 1
        && changedLines > config.getReviewGroupSplitMinChangedLines()) {
      // A relation chain in one project: one merged request reviewed mostly its first change.
      List<GerritChange> individualChanges = new ArrayList<>();
      individualChanges.add(singleReviewedChange);
      publishedPatchSets.stream()
          .map(TopicReviewPatchSet::change)
          .filter(memberChange -> memberChange != singleReviewedChange)
          .forEach(individualChanges::add);
      log.info(
          "Review group of change {} is in one project with {} changed lines (more than {});"
              + " reviewing its {} reviewable changes one by one",
          triggeringChange.getFullChangeId(),
          changedLines,
          config.getReviewGroupSplitMinChangedLines(),
          individualChanges.size());
      changeSetData.setReviewScopeNote(
          joinNotes(
              String.format(
                  localizer.getText("message.review.group.single.project"),
                  patchSets.size() + withoutReviewableFiles.size(),
                  triggeringChange.getProjectName()),
              withoutFilesNote));
      changeSetData.reportProgress(changeSetData.getReviewScopeNote());
      if (preview) {
        changeSetData.getRequestPreview().note(changeSetData.getReviewScopeNote());
      }
      try {
        reviewMembersOneByOne(
            members, patchSets, individualChanges, includeAiFailureDetails, preview);
      } finally {
        changeSetData.setReviewScopeNote(null);
      }
      reportTriggerWithoutFiles(
          triggeringChange,
          withoutReviewableFiles,
          withoutFilesNote,
          includeAiFailureDetails,
          preview);
      return;
    }
    String mergedPatchSet =
        topicPatchSetReviewMerger.buildMergedReviewGroupPatchSet(
            members,
            patchSets,
            // A requested review (/review --topic) gets every member in full.
            !Boolean.TRUE.equals(changeSetData.getForcedReview()));
    // maxReviewLines counts changed lines (DiffStats), like for a single change: the members that
    // the merged patch carries in full. What the AI gets is bounded by patchContextBudgetLines.
    List<TopicReviewPatchSet> fullPatchSets =
        Boolean.TRUE.equals(changeSetData.getForcedReview()) ? patchSets : publishedPatchSets;
    String mergedSizeReference =
        fullPatchSets.stream().map(TopicReviewPatchSet::patchSet).collect(Collectors.joining("\n"));
    int mergedChangedLines = DiffStats.changedLines(mergedSizeReference);
    if (mergedChangedLines > config.getMaxReviewLines()) {
      List<GerritChange> individualChanges = new ArrayList<>();
      individualChanges.add(singleReviewedChange);
      publishedPatchSets.stream()
          .map(TopicReviewPatchSet::change)
          .filter(memberChange -> memberChange != singleReviewedChange)
          .forEach(individualChanges::add);
      log.info(
          "Review group of change {} has {} changed lines, more than maxReviewLines ({}); reviewing"
              + " its {} reviewable changes one by one",
          triggeringChange.getFullChangeId(),
          mergedChangedLines,
          config.getMaxReviewLines(),
          individualChanges.size());
      changeSetData.setReviewScopeNote(
          joinNotes(
              String.format(
                  localizer.getText("message.review.group.over.limit"),
                  patchSets.size(),
                  mergedChangedLines,
                  config.getMaxReviewLines()),
              withoutFilesNote));
      changeSetData.reportProgress(changeSetData.getReviewScopeNote());
      if (preview) {
        changeSetData.getRequestPreview().note(changeSetData.getReviewScopeNote());
      }
      try {
        reviewMembersOneByOne(
            members, patchSets, individualChanges, includeAiFailureDetails, preview);
      } finally {
        changeSetData.setReviewScopeNote(null);
      }
      reportTriggerWithoutFiles(
          triggeringChange,
          withoutReviewableFiles,
          withoutFilesNote,
          includeAiFailureDetails,
          preview);
      return;
    }

    Map<String, GerritChange> changesByPrefix = new LinkedHashMap<>();
    patchSets.forEach(patchSet -> changesByPrefix.put(patchSet.prefix(), patchSet.change()));
    changeSetData.setReviewGroupChangesByPrefix(changesByPrefix);
    if (preview) {
      changeSetData
          .getRequestPreview()
          .note(
              String.format(
                  "The review group of %d changes is reviewed as one merged patch of %d changed lines"
                      + " (maxReviewLines %d).",
                  patchSets.size(), mergedChangedLines, config.getMaxReviewLines()));
    }
    changeSetData.setReviewedChangeCount(patchSets.size());
    try {
      withScopeNote(
          withoutFilesNote,
          preview,
          () ->
              reviewAndPublish(
                  publishedPatchSets.getFirst().change(),
                  mergedPatchSet,
                  mergedSizeReference,
                  publishedPatchSets,
                  includeAiFailureDetails,
                  preview));
    } finally {
      changeSetData.setReviewGroupChangesByPrefix(Map.of());
      changeSetData.setReviewedChangeCount(null);
    }
    reportTriggerWithoutFiles(
        triggeringChange,
        withoutReviewableFiles,
        withoutFilesNote,
        includeAiFailureDetails,
        preview);
  }

  /** Names the members whose patch has no file of the reviewed types; null when there are none. */
  private String withoutReviewableFilesNote(List<GerritChange> withoutReviewableFiles) {
    if (withoutReviewableFiles.isEmpty()) {
      return null;
    }
    return String.format(
        localizer.getText("message.review.group.no.files"),
        withoutReviewableFiles.size(),
        withoutReviewableFiles.stream()
            .map(memberChange -> memberChange.getChangeNumber().map(String::valueOf).orElse("?"))
            .collect(Collectors.joining(", ")));
  }

  private static String joinNotes(String note, String additionalNote) {
    return additionalNote == null ? note : note + " " + additionalNote;
  }

  /** Runs {@code review} with {@code note} as the review scope note, unless a note is set. */
  private void withScopeNote(String note, boolean preview, GroupReviewStep review)
      throws Exception {
    if (note == null || changeSetData.getReviewScopeNote() != null) {
      review.run();
      return;
    }
    changeSetData.setReviewScopeNote(note);
    changeSetData.reportProgress(note);
    if (preview) {
      changeSetData.getRequestPreview().note(note);
    }
    try {
      review.run();
    } finally {
      changeSetData.setReviewScopeNote(null);
    }
  }

  /**
   * Tells the change that triggered the review, when its own patch has no file of the reviewed
   * types, that it was not reviewed and why: the reviews of the other members don't reach it.
   */
  private void reportTriggerWithoutFiles(
      GerritChange triggeringChange,
      List<GerritChange> withoutReviewableFiles,
      String withoutFilesNote,
      boolean includeAiFailureDetails,
      boolean preview)
      throws Exception {
    if (preview || !withoutReviewableFiles.contains(triggeringChange)) {
      return;
    }
    gerritClient.retrievePatchSetInfo(triggeringChange);
    changeSetData.setReviewScopeNote(withoutFilesNote);
    try {
      patchSetReviewer.review(triggeringChange, includeAiFailureDetails);
    } finally {
      changeSetData.setReviewScopeNote(null);
      changeSetData.setReviewSystemMessage(null);
    }
  }

  @FunctionalInterface
  private interface GroupReviewStep {
    void run() throws Exception;
  }

  /** Lines the patches add or remove, without context and file headers. */
  static int changedLines(List<TopicReviewPatchSet> patchSets) {
    return patchSets.stream()
        .mapToInt(patchSet -> DiffStats.changedLines(patchSet.patchSet()))
        .sum();
  }

  /**
   * Reviews each change of a review group that is too large for one merged review on its own, with
   * the other members listed as context. A failing member does not stop the others; the first
   * failure is rethrown after all members had their review, a superseded request stops at once.
   */
  private void reviewMembersOneByOne(
      List<ReviewGroupMember> members,
      List<TopicReviewPatchSet> patchSets,
      List<GerritChange> changes,
      boolean includeAiFailureDetails,
      boolean preview)
      throws Exception {
    Exception firstFailure = null;
    for (GerritChange memberChange : changes) {
      try {
        reviewSingleGroupMember(members, patchSets, memberChange, includeAiFailureDetails, preview);
      } catch (AiRequestSupersededException e) {
        throw e;
      } catch (Exception e) {
        log.error(
            "Review of review group member {} failed; continuing with the other members",
            memberChange.getFullChangeId(),
            e);
        if (firstFailure == null) {
          firstFailure = e;
        }
      }
    }
    if (firstFailure != null) {
      throw firstFailure;
    }
  }

  private void reviewSingleGroupMember(
      List<ReviewGroupMember> members,
      List<TopicReviewPatchSet> patchSets,
      GerritChange reviewedChange,
      boolean includeAiFailureDetails,
      boolean preview)
      throws Exception {
    Map<String, GerritChange> otherChangesByPrefix = new LinkedHashMap<>();
    patchSets.stream()
        .filter(patchSet -> patchSet.change() != reviewedChange)
        .forEach(patchSet -> otherChangesByPrefix.put(patchSet.prefix(), patchSet.change()));
    changeSetData.setReviewGroupChangesByPrefix(otherChangesByPrefix);
    changeSetData.setReviewGroupHeader(
        topicPatchSetReviewMerger.buildReviewGroupHeader(members, patchSets)
            + "\n\nOnly the patch of change "
            + reviewedChange.getChangeNumber().map(String::valueOf).orElse("?")
            + " is included below; the other members are listed for context. Use unprefixed"
            + " filenames in inline replies.");
    // Reading the other members' patches left their comments and revision base in the shared
    // client state; reload them for the change that is reviewed (pending feedback, history).
    gerritClient.retrievePatchSetInfo(reviewedChange);
    try {
      if (preview) {
        patchSetReviewer.preview(reviewedChange);
      } else {
        patchSetReviewer.review(reviewedChange, includeAiFailureDetails);
      }
    } finally {
      changeSetData.setReviewGroupChangesByPrefix(Map.of());
      changeSetData.setReviewGroupHeader(null);
      // An error message of this member must not be published on the next one.
      changeSetData.setReviewSystemMessage(null);
    }
  }

  private void reviewAndPublish(
      GerritChange primaryChange,
      String mergedPatchSet,
      String sizeReference,
      List<TopicReviewPatchSet> publishedPatchSets,
      boolean includeAiFailureDetails,
      boolean preview)
      throws Exception {
    gerritClient.retrievePatchSetInfo(primaryChange);
    gerritClient.getPatchSet(primaryChange);
    ChangeSetDataHandler.update(config, primaryChange, gerritClient, changeSetData, localizer);
    if (preview) {
      patchSetReviewer.getReviewReply(primaryChange, mergedPatchSet, sizeReference);
      return;
    }
    AiResponseContent reviewReply = null;
    try {
      reviewReply = patchSetReviewer.getReviewReply(primaryChange, mergedPatchSet, sizeReference);
      log.debug("AI final response for topic review: {}", reviewReply);
    } catch (AiRequestSupersededException e) {
      throw e;
    } catch (Exception e) {
      log.error(
          "AI request failed for topic review rooted at `{}`. domain=`{}`, model=`{}`. Cause: {}",
          primaryChange.getFullChangeId(),
          config.getAiDomain(),
          config.getAiModel(),
          e.getMessage(),
          e);
      SystemMessageFormatter.logAiSpendingLimit(e, primaryChange.getFullChangeId());
      String failureMessageKey = SystemMessageFormatter.getAiFailureMessageKey(e);
      String publicErrorMessage =
          SystemMessageFormatter.getLocalizedErrorMessage(localizer, failureMessageKey);
      changeSetData.setReviewSystemMessage(publicErrorMessage);
      changeSetData.setReviewStatusMessage(
          includeAiFailureDetails
              ? SystemMessageFormatter.getLocalizedErrorMessageWithReason(
                  localizer, failureMessageKey, e)
              : publicErrorMessage);
    }

    if (reviewReply == null && changeSetData.getReviewSystemMessage() == null) {
      log.debug("Skipping Gerrit topic review publication because no AI review was performed.");
      return;
    }

    if (reviewReply != null) {
      List<String> topicFiles = extractFilesFromPatch(mergedPatchSet);
      for (TopicReviewPatchSet patchSet : publishedPatchSets) {
        patchSetReviewer.detachConcernsWithoutFiles(
            reviewReply,
            patchSet.change(),
            filename ->
                filename != null
                    && !filename.isEmpty()
                    && (GERRIT_PATCH_SET_FILENAME.equals(filename)
                        || topicFiles.isEmpty()
                        || topicFiles.stream().anyMatch(path -> path.contains(filename))));
      }
    }
    List<Double> topicReviewScores = patchSetReviewer.getReviewScores(reviewReply);
    for (TopicReviewPatchSet patchSet : publishedPatchSets) {
      gerritClient.requireCurrentRevision(patchSet.change());
    }
    for (TopicReviewPatchSet patchSet : publishedPatchSets) {
      patchSetReviewer.publishTopicReviewPart(
          reviewReply, patchSet.change(), patchSet.prefix(), topicReviewScores);
    }
  }
}
