/*
 * Copyright (c) 2026. The Android Open Source Project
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

import static com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.prompt.MessageSanitizer.sanitizeAiMessage;
import static com.googlesource.gerrit.plugins.reviewai.settings.Settings.GERRIT_PATCH_SET_FILENAME;
import static com.googlesource.gerrit.plugins.reviewai.utils.TextUtils.joinWithDoubleNewLine;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.Strings;
import com.google.gerrit.entities.LabelId;
import com.google.gerrit.extensions.api.changes.ChangeApi;
import com.google.gerrit.extensions.api.changes.NotifyHandling;
import com.google.gerrit.extensions.api.changes.ReviewInput;
import com.google.gerrit.extensions.api.changes.ReviewInput.CommentInput;
import com.google.gerrit.extensions.api.changes.ReviewResult;
import com.google.gerrit.extensions.api.changes.RevisionApi;
import com.google.gerrit.extensions.client.Comment;
import com.google.gerrit.extensions.client.ListChangesOption;
import com.google.gerrit.extensions.common.CommentInfo;
import com.google.gerrit.extensions.restapi.AuthException;
import com.google.gerrit.extensions.restapi.RestApiException;
import com.google.gerrit.server.util.ManualRequestContext;
import com.google.inject.Inject;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.commands.ClientCommandBase;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.api.ai.AiResponseContent;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.ChangeSetData;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.ReviewScope;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.review.ReviewBatch;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.review.ReviewConcern;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.errors.exceptions.GerritReviewException;
import com.googlesource.gerrit.plugins.reviewai.localization.Localizer;
import com.googlesource.gerrit.plugins.reviewai.localization.SystemMessageFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Queue;
import java.util.Set;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class GerritClientReview extends GerritClientAccount {
  private static final String COMMIT_MESSAGE_FILENAME = "/COMMIT_MSG";

  private final Localizer localizer;
  private final PublishedCommentConcernBinder concernBinder;
  private final ReviewCommentRouter commentRouter = new ReviewCommentRouter();

  private GerritChange change;
  @Getter private Integer publishedReviewScore;

  /**
   * Files in the revision being reviewed, used to keep comments off paths Gerrit would reject.
   *
   * <p>Per review, like {@link #change}: one client serves many changes. Empty means the list is
   * unknown, and nothing is filtered - guessing there would silently drop resolutions.
   */
  private List<String> patchSetFiles = List.of();

  @VisibleForTesting
  @Inject
  public GerritClientReview(Configuration config, Localizer localizer) {
    super(config);
    this.localizer = localizer;
    concernBinder = new PublishedCommentConcernBinder();
    log.debug("GerritClientReview initialized.");
  }

  /**
   * Tells this client which files the revision it is about to review contains.
   *
   * <p>This client extends {@link GerritClientAccount}, which cannot reach the patch set client, so
   * the list is handed in by the caller that already has it. Both publication paths set it before
   * publishing.
   */
  public void setPatchSetFiles(List<String> patchSetFiles) {
    this.patchSetFiles = patchSetFiles == null ? List.of() : List.copyOf(patchSetFiles);
  }

  public void setReview(
      GerritChange change,
      List<ReviewBatch> reviewBatches,
      ChangeSetData changeSetData,
      Integer reviewScore)
      throws Exception {
    setReviewAndGetPublishedCommentIds(change, reviewBatches, changeSetData, reviewScore, null);
  }

  /**
   * Collects replies that resolve open root threads published by ReviewAI and no longer actionable.
   *
   * <p>Gerrit resolves a thread by publishing a reply whose {@code unresolved} field is false.
   * Unbound comments and comments outside ReviewAI's tagged concern threads are intentionally left
   * untouched.
   */
  private Map<String, List<CommentInput>> getInactiveConcernResolutionComments(
      GerritChange change, ChangeApi changeApi, AiResponseContent response) {
    if (response == null || response.getPendingConcernUpdates() == null) {
      return Map.of();
    }
    List<ReviewConcern> inactiveConcerns =
        response.getPendingConcernUpdates().get(change.getFullChangeId()).stream()
            .flatMap(ledger -> ledger.getReviewers().stream())
            .flatMap(reviewer -> reviewer.getConcerns().stream())
            .filter(concern -> concern.getStatus().shouldResolveGerritThread())
            .filter(concern -> concern.getPreviousCommentId() != null)
            .filter(concern -> !concern.getPreviousCommentId().isBlank())
            .toList();
    if (inactiveConcerns.isEmpty()) {
      return Map.of();
    }

    try {
      Map<String, List<CommentInfo>> comments = changeApi.commentsRequest().get();
      Map<String, CommentInfo> commentsById = new LinkedHashMap<>();
      Map<String, String> filenamesByCommentId = new HashMap<>();
      Map<String, List<CommentInfo>> commentsByParentId = new HashMap<>();
      comments.forEach(
          (filename, fileComments) ->
              fileComments.forEach(
                  comment -> {
                    if (comment.id != null) {
                      commentsById.put(comment.id, comment);
                      filenamesByCommentId.put(comment.id, filename);
                    }
                    if (comment.inReplyTo != null) {
                      commentsByParentId
                          .computeIfAbsent(comment.inReplyTo, unused -> new ArrayList<>())
                          .add(comment);
                    }
                  }));

      Map<String, List<CommentInput>> resolutionComments = new LinkedHashMap<>();
      Set<String> resolvedCommentIds = new HashSet<>();
      for (ReviewConcern concern : inactiveConcerns) {
        CommentInfo comment = commentsById.get(concern.getPreviousCommentId());
        if (!isOpenReviewAiRootThread(comment, commentsByParentId)
            || !resolvedCommentIds.add(comment.id)) {
          continue;
        }
        String filename = filenamesByCommentId.get(comment.id);
        if (!isResolvableInCurrentRevision(filename)) {
          // The thread lives on a file this revision no longer has. A resolution has to reply
          // in-thread - it needs inReplyTo and unresolved=false, neither of which a patch-set-level
          // comment supports - so there is nowhere to move it. Sending it against the vanished path
          // makes Gerrit reject the whole review, so the resolution is skipped; the concern still
          // leaves the ledger, and the next patch set that carries the file resolves the thread.
          log.debug(
              "Skipping resolution of concern on '{}': not part of the current revision", filename);
          continue;
        }
        CommentInput resolution = new CommentInput();
        markAiComment(resolution);
        resolution.message = resolutionMessage(concern);
        resolution.inReplyTo = comment.id;
        resolution.line = comment.line;
        resolution.range = comment.range;
        resolution.unresolved = false;
        resolutionComments.computeIfAbsent(filename, unused -> new ArrayList<>()).add(resolution);
      }
      return resolutionComments;
    } catch (Exception e) {
      log.warn("Could not collect inactive ReviewAI concern thread resolutions", e);
      return Map.of();
    }
  }

  public Map<String, String> setReviewAndGetPublishedCommentIds(
      GerritChange change,
      List<ReviewBatch> reviewBatches,
      ChangeSetData changeSetData,
      Integer reviewScore)
      throws Exception {
    return setReviewAndGetPublishedCommentIds(
        change, reviewBatches, changeSetData, reviewScore, null);
  }

  public Map<String, String> setReviewAndGetPublishedCommentIds(
      GerritChange change,
      List<ReviewBatch> reviewBatches,
      ChangeSetData changeSetData,
      Integer reviewScore,
      AiResponseContent response)
      throws Exception {
    log.debug("Setting review for change ID: {}", change.getFullChangeId());
    this.change = change;
    publishedReviewScore = null;
    ReviewInput reviewInput = buildReview(reviewBatches, changeSetData, reviewScore);
    try (ManualRequestContext ignored = config.openRequestContext()) {
      ChangeApi changeApi = change.getChangeApi(config);
      appendConcernResolutionComments(
          reviewInput, getInactiveConcernResolutionComments(change, changeApi, response));
      if (reviewInput.comments == null
          && reviewInput.message == null
          && reviewInput.labels == null) {
        log.debug("No comments, messages, or labels to post for review.");
        return Map.of();
      }
      concernBinder.tagReview(reviewInput, reviewBatches);
      change.requireCurrentRevision(changeApi);
      Optional<Set<String>> existingCommentIds =
          concernBinder.snapshotCommentIds(changeApi, reviewInput.tag);
      RevisionApi revisionApi = change.getRevisionApi(changeApi);
      Map<Integer, Map<String, List<CommentInput>>> olderPatchSetReplies =
          commentRouter.route(changeApi, revisionApi, reviewInput);
      boolean posted = false;
      if (reviewInput.comments != null
          || reviewInput.message != null
          || reviewInput.labels != null) {
        checkResult(postReview(changeApi, revisionApi, reviewInput));
        posted = true;
        changeSetData.markReviewPublished(change);
      }
      for (Map.Entry<Integer, Map<String, List<CommentInput>>> replies :
          olderPatchSetReplies.entrySet()) {
        ReviewInput repliesInput = ReviewInput.create();
        repliesInput.comments = replies.getValue();
        repliesInput.tag = reviewInput.tag;
        // One notification per review: the first post sends it.
        repliesInput.notify = posted ? NotifyHandling.NONE : reviewInput.notify;
        checkResult(changeApi.revision(replies.getKey()).review(repliesInput));
        posted = true;
        changeSetData.markReviewPublished(change);
      }
      if (reviewInput.labels != null && reviewInput.labels.containsKey(LabelId.CODE_REVIEW)) {
        publishedReviewScore = reviewInput.labels.get(LabelId.CODE_REVIEW).intValue();
      }
      ChangeApi refreshedChangeApi = change.getChangeApi(config);
      return concernBinder.bind(
          refreshedChangeApi, reviewBatches, reviewInput.tag, existingCommentIds);
    }
  }

  private static void checkResult(ReviewResult result) throws GerritReviewException {
    if (result != null && !Strings.isNullOrEmpty(result.error)) {
      log.error("Review setting failed with status code: {}", result.error);
      throw new GerritReviewException(result.error);
    }
  }

  /**
   * Posts the review. A Code-Review score that Gerrit restricts for the AI user is retried with the
   * closest permitted score (upstream).
   */
  private ReviewResult postClampingCodeReview(
      ChangeApi changeApi, RevisionApi revisionApi, ReviewInput reviewInput) throws Exception {
    try {
      return revisionApi.review(reviewInput);
    } catch (AuthException e) {
      Short requestedScore =
          reviewInput.labels == null ? null : reviewInput.labels.get(LabelId.CODE_REVIEW);
      if (requestedScore == null
          || !String.format("Applying label \"Code-Review\": %d is restricted", requestedScore)
              .equals(e.getMessage())) {
        throw e;
      }
      // Gerrit checks labels before publishing comments, so this rejection can be retried safely.
      // Read the current caller's permissions: labels.all omits an AI user who has not reviewed
      // yet.
      Map<String, Collection<String>> permittedLabels =
          changeApi.get(ListChangesOption.DETAILED_LABELS).permittedLabels;
      Collection<String> permittedValues =
          permittedLabels == null
              ? List.of()
              : permittedLabels.getOrDefault(LabelId.CODE_REVIEW, List.of());
      Optional<Integer> permittedScore =
          permittedValues.stream()
              .map(value -> Integer.parseInt(value.trim()))
              .min(
                  Comparator.<Integer>comparingInt(value -> Math.abs(value - requestedScore))
                      .thenComparingInt(Math::abs));
      if (permittedScore.isEmpty()
          || permittedScore.get().intValue() == requestedScore.intValue()) {
        throw e;
      }
      change.requireCurrentRevision(changeApi);
      reviewInput.label(LabelId.CODE_REVIEW, permittedScore.get());
      log.info(
          "Retrying review for {} with permitted Code-Review score {} instead of {}",
          change.getFullChangeId(),
          permittedScore.get(),
          requestedScore);
      return revisionApi.review(reviewInput);
    }
  }

  /**
   * Posts the review. A vote on {@code aiReviewedLabel} that Gerrit refuses (label missing in the
   * project, no permission) must not cost the review: it is posted again without the vote.
   */
  private ReviewResult postReview(
      ChangeApi changeApi, RevisionApi revisionApi, ReviewInput reviewInput) throws Exception {
    String reviewedLabel = reviewedLabel();
    try {
      return postClampingCodeReview(changeApi, revisionApi, reviewInput);
    } catch (RestApiException e) {
      if (reviewedLabel == null
          || reviewInput.labels == null
          || !reviewInput.labels.containsKey(reviewedLabel)) {
        throw e;
      }
      log.warn(
          "Could not vote {} on change {} ({}); posting the review without the vote",
          reviewedLabel,
          change.getFullChangeId(),
          e.getMessage());
      reviewInput.labels.remove(reviewedLabel);
      if (reviewInput.labels.isEmpty()) {
        reviewInput.labels = null;
      }
      return postClampingCodeReview(changeApi, revisionApi, reviewInput);
    }
  }

  /**
   * Whether a concern thread on this file can still be resolved in the current revision.
   *
   * <p>Patch-set-level comments are always resolvable: that key is Gerrit's own and is accepted
   * whatever the revision contains. For a real path, an unknown file list accepts, matching the
   * behaviour before this guard.
   */
  private boolean isResolvableInCurrentRevision(String filename) {
    if (filename == null || filename.isEmpty()) {
      return false;
    }
    if (GERRIT_PATCH_SET_FILENAME.equals(filename)) {
      return true;
    }
    return patchSetFiles.isEmpty() || patchSetFiles.contains(filename);
  }

  private static void appendConcernResolutionComments(
      ReviewInput reviewInput, Map<String, List<CommentInput>> resolutionComments) {
    if (resolutionComments.isEmpty()) {
      return;
    }
    if (reviewInput.comments == null) {
      reviewInput.comments = new LinkedHashMap<>();
    }
    resolutionComments.forEach(
        (filename, comments) ->
            reviewInput
                .comments
                .computeIfAbsent(filename, unused -> new ArrayList<>())
                .addAll(comments));
  }

  public void setReview(
      GerritChange change, List<ReviewBatch> reviewBatches, ChangeSetData changeSetData)
      throws Exception {
    setReview(change, reviewBatches, changeSetData, null);
  }

  private ReviewInput buildReview(
      List<ReviewBatch> reviewBatches, ChangeSetData changeSetData, Integer reviewScore) {
    log.debug("Building review input.");
    ReviewInput reviewInput = ReviewInput.create();
    Map<String, List<CommentInput>> comments = new HashMap<>();
    String systemMessage = getNothingToReportMessage(changeSetData);
    if (changeSetData.getReviewSystemMessage() != null) {
      systemMessage = changeSetData.getReviewSystemMessage();
      reviewInput.notify = NotifyHandling.NONE;
    } else if (!changeSetData.shouldHideAiReview()) {
      comments = getReviewComments(reviewBatches);
      if (reviewScore != null) {
        reviewInput.label(LabelId.CODE_REVIEW, reviewScore);
        markAiVote(reviewInput);
      }
      if (reviewedLabel() != null && isCompletedReview(changeSetData)) {
        reviewInput.label(reviewedLabel(), config.getAiReviewedLabelValue());
      }
    }
    if (!shouldSuppressSystemMessage(changeSetData, reviewScore)) {
      updateSystemMessage(
          changeSetData,
          reviewInput,
          comments.isEmpty(),
          systemMessage,
          getCleanCodeMessage(changeSetData, comments));
    }

    if (!comments.isEmpty()) {
      reviewInput.comments = comments;
    }
    return reviewInput;
  }

  /** The label voted on completed reviews, null when none is configured. */
  private String reviewedLabel() {
    String label = config.getAiReviewedLabel();
    return label == null || label.isBlank() ? null : label;
  }

  /**
   * Whether this is the result of a review of the patch set (automatic, deferred or requested with
   * a command), as opposed to replies in comment threads, a commit-message-only or suggestion pass.
   * Only a completed review is marked with {@code aiReviewedLabel}; failures set a system message.
   */
  private boolean isCompletedReview(ChangeSetData changeSetData) {
    boolean review =
        !Boolean.TRUE.equals(change.getIsCommentEvent())
            || Boolean.TRUE.equals(changeSetData.getForcedReview());
    return review
        && changeSetData.getReviewSystemMessage() == null
        && !Boolean.TRUE.equals(changeSetData.getSuggestMode())
        && changeSetData.getReviewScope() != ReviewScope.COMMIT_MESSAGE;
  }

  /**
   * The message of a review without comments. For a review it says what was reviewed, so that the
   * change shows it was checked and nobody requests the same review again.
   */
  private String getNothingToReportMessage(ChangeSetData changeSetData) {
    boolean review =
        !Boolean.TRUE.equals(change.getIsCommentEvent())
            || Boolean.TRUE.equals(changeSetData.getForcedReview());
    String template = localizer.getText("message.review.no.issues");
    if (!review || template == null) {
      return localizer.getText("message.empty.review");
    }
    ReviewScope scope = changeSetData.getReviewScope();
    String reviewed =
        scope == ReviewScope.COMMIT_MESSAGE
            ? localizer.getText("message.review.no.issues.commit.message")
            : scope == ReviewScope.PATCHSET || !config.getAiReviewCommitMessages()
                ? localizer.getText("message.review.no.issues.code")
                : localizer.getText("message.review.no.issues.full");
    return String.format(template, reviewed, getPatchSetLabel());
  }

  /**
   * A review whose only comments are on the commit message also says that the code was reviewed and
   * had nothing new, otherwise it looks like the code was not reviewed at all.
   */
  private String getCleanCodeMessage(
      ChangeSetData changeSetData, Map<String, List<CommentInput>> comments) {
    boolean review =
        !Boolean.TRUE.equals(change.getIsCommentEvent())
            || Boolean.TRUE.equals(changeSetData.getForcedReview());
    String template = localizer.getText("message.review.no.issues");
    if (!review
        || template == null
        || comments.isEmpty()
        || changeSetData.getReviewSystemMessage() != null
        || changeSetData.getReviewScope() == ReviewScope.COMMIT_MESSAGE
        || !comments.keySet().stream().allMatch(COMMIT_MESSAGE_FILENAME::equals)) {
      return null;
    }
    return String.format(
        template, localizer.getText("message.review.no.issues.code"), getPatchSetLabel());
  }

  private String getPatchSetLabel() {
    return change.getPatchSetNumber() != null
        ? String.valueOf(change.getPatchSetNumber())
        : change
            .getPatchSetAttribute()
            .map(attribute -> String.valueOf(attribute.number))
            .orElse("?");
  }

  private void updateSystemMessage(
      ChangeSetData changeSetData,
      ReviewInput reviewInput,
      boolean emptyComments,
      String systemMessage,
      String cleanCodeMessage) {
    List<String> messages = new ArrayList<>();
    if (changeSetData.getReviewDetachedConcernsMessage() != null) {
      messages.add(
          SystemMessageFormatter.getPrefixedSystemMessage(
              localizer, changeSetData.getReviewDetachedConcernsMessage()));
    }
    Optional.ofNullable(ClientCommandBase.getDeprecationWarning(changeSetData, localizer))
        .ifPresent(messages::add);
    if (changeSetData.getReviewScopeNote() != null) {
      messages.add(
          SystemMessageFormatter.getPrefixedSystemMessage(
              localizer, changeSetData.getReviewScopeNote()));
    }
    if (changeSetData.getReviewModelNote() != null) {
      messages.add(
          SystemMessageFormatter.getPrefixedSystemMessage(
              localizer, changeSetData.getReviewModelNote()));
    }
    if (changeSetData.getReviewGroupNote() != null
        && change != null
        && changeSetData.getReviewGroupNoteChange() != null
        && Objects.equals(
            change.getFullChangeId(), changeSetData.getReviewGroupNoteChange().getFullChangeId())) {
      messages.add(
          SystemMessageFormatter.getPrefixedSystemMessage(
              localizer, changeSetData.getReviewGroupNote()));
    }
    if (changeSetData.getReviewNoticeMessage() != null) {
      messages.add(
          SystemMessageFormatter.getPrefixedSystemMessage(
              localizer, changeSetData.getReviewNoticeMessage()));
    }
    if (changeSetData.getReviewRepeatedCommentsMessage() != null) {
      messages.add(
          SystemMessageFormatter.getPrefixedSystemMessage(
              localizer, changeSetData.getReviewRepeatedCommentsMessage()));
    }
    if (emptyComments && changeSetData.getReviewRepeatedCommentsMessage() == null) {
      messages.add(SystemMessageFormatter.getPrefixedSystemMessage(localizer, systemMessage));
    }
    if (cleanCodeMessage != null) {
      messages.add(SystemMessageFormatter.getPrefixedSystemMessage(localizer, cleanCodeMessage));
    }
    SystemMessageFormatter.appendConfigurationWarningMessages(config, localizer, messages);
    if (changeSetData.getReviewContextSummary() != null && isCompletedReview(changeSetData)) {
      messages.add(changeSetData.getReviewContextSummary());
    }
    if (config.getAiReviewUsageInMessage() && changeSetData.getAiUsageSummary() != null) {
      changeSetData
          .getAiUsageSummary()
          .takeReportLine(localizer.getText("message.review.usage"))
          .ifPresent(messages::add);
    }

    if (!messages.isEmpty()) {
      reviewInput.message(joinWithDoubleNewLine(messages));
    }
    log.debug("System messages for review set: {}", messages);
  }

  private boolean shouldSuppressSystemMessage(ChangeSetData changeSetData, Integer reviewScore) {
    if (reviewScore == null
        || changeSetData.getReviewSystemMessage() != null
        || changeSetData.getReviewRepeatedCommentsMessage() != null
        || changeSetData.getReviewDetachedConcernsMessage() != null
        || changeSetData.hasParsedCommand("forget_thread")) {
      return false;
    }
    Integer existingReviewScore = getCurrentCodeReviewValue(changeSetData);
    return existingReviewScore == null || !existingReviewScore.equals(reviewScore);
  }

  private Integer getCurrentCodeReviewValue(ChangeSetData changeSetData) {
    try {
      return new GerritClientDetail(config, changeSetData).getCodeReviewValue(change);
    } catch (RuntimeException e) {
      log.warn(
          "Could not determine current Code-Review value for change {}",
          change.getFullChangeId(),
          e);
      return null;
    }
  }

  private static void markAiVote(ReviewInput reviewInput) {
    try {
      ReviewInput.class.getField("isAi").set(reviewInput, Boolean.TRUE);
    } catch (NoSuchFieldException e) {
      log.debug("Gerrit does not expose the AI vote flag; publishing without it.");
    } catch (IllegalAccessException e) {
      throw new IllegalStateException("Could not set Gerrit's AI vote flag", e);
    }
  }

  private static void markAiComment(CommentInput comment) {
    try {
      CommentInput.class.getField("isAi").set(comment, Boolean.TRUE);
    } catch (NoSuchFieldException e) {
      log.debug("Gerrit does not expose the AI comment flag; publishing without it.");
    } catch (IllegalAccessException e) {
      throw new IllegalStateException("Could not set Gerrit's AI comment flag", e);
    }
  }

  private Map<String, List<CommentInput>> getReviewComments(List<ReviewBatch> reviewBatches) {
    log.debug("Getting review comments.");
    Map<String, List<CommentInput>> comments = new HashMap<>();
    for (ReviewBatch reviewBatch : reviewBatches) {
      String message = sanitizeAiMessage(reviewBatch.getContent());
      if (message.trim().isEmpty()) {
        log.info(
            "Empty message from review not submitted for batch with ID: {}", reviewBatch.getId());
        continue;
      }
      String filename = reviewBatch.getFilename();
      List<CommentInput> filenameComments = comments.getOrDefault(filename, new ArrayList<>());
      CommentInput filenameComment = new CommentInput();
      markAiComment(filenameComment);
      filenameComment.message = message;
      if (reviewBatch.getLine() != null || reviewBatch.getRange() != null) {
        filenameComment.line = reviewBatch.getLine();
        Optional.ofNullable(reviewBatch.getRange())
            .ifPresent(
                r -> {
                  Comment.Range range = new Comment.Range();
                  range.startLine = r.startLine;
                  range.startCharacter = r.startCharacter;
                  range.endLine = r.endLine;
                  range.endCharacter = r.endCharacter;
                  filenameComment.range = range;
                  log.debug(
                      "Setting range for comment on file '{}': startLine {}, endLine {}",
                      filename,
                      range.startLine,
                      range.endLine);
                });
      }
      filenameComment.inReplyTo = reviewBatch.getId();
      filenameComment.unresolved = reviewBatch.isUnresolved();
      filenameComments.add(filenameComment);
      comments.putIfAbsent(filename, filenameComments);
    }
    log.debug("Review comments processed.");
    return comments;
  }

  private boolean isOpenReviewAiRootThread(
      CommentInfo root, Map<String, List<CommentInfo>> commentsByParentId) {
    if (!PublishedCommentConcernBinder.isTaggedConcernComment(root) || root.inReplyTo != null) {
      return false;
    }

    Comparator<CommentInfo> threadOrder =
        Comparator.comparing(
                (CommentInfo comment) -> comment.updated,
                Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(comment -> comment.id, Comparator.nullsFirst(Comparator.naturalOrder()));
    Queue<CommentInfo> unvisited = new PriorityQueue<>(threadOrder);
    Set<String> visitedCommentIds = new HashSet<>();
    CommentInfo latest = root;
    unvisited.add(root);
    while (!unvisited.isEmpty()) {
      CommentInfo comment = unvisited.remove();
      if (comment.id != null && !visitedCommentIds.add(comment.id)) {
        continue;
      }
      latest = comment;
      unvisited.addAll(commentsByParentId.getOrDefault(comment.id, List.of()));
    }
    return Boolean.TRUE.equals(latest.unresolved);
  }

  private String resolutionMessage(ReviewConcern concern) {
    String reason = concern.getStatusReason();
    String fallback =
        switch (concern.getStatus()) {
          case FIXED -> localizer.getText("message.review.concern.resolution.fixed");
          case DISMISSED -> localizer.getText("message.review.concern.resolution.dismissed");
          case SKIPPED -> localizer.getText("message.review.concern.resolution.skipped");
          case DETACHED -> localizer.getText("message.review.concern.resolution.file.removed");
          case PRESENT, UNCERTAIN ->
              throw new IllegalArgumentException(
                  "Cannot resolve concern with status " + concern.getStatus());
        };
    return String.format(
        localizer.getText("message.review.concern.resolution"),
        concern.getStatus(),
        reason == null || reason.isBlank() ? fallback : reason);
  }
}
