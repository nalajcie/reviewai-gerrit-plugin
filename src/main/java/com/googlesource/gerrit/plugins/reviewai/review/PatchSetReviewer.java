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

package com.googlesource.gerrit.plugins.reviewai.review;

import static com.googlesource.gerrit.plugins.reviewai.review.PatchSetConcernHandler.detachedConcernIds;
import static com.googlesource.gerrit.plugins.reviewai.review.PatchSetConcernHandler.isDetachedConcern;

import com.google.gerrit.extensions.api.changes.ChangeApi;
import com.google.gerrit.extensions.api.changes.NotifyHandling;
import com.google.gerrit.extensions.api.changes.ReviewInput;
import com.google.gerrit.extensions.api.changes.ReviewResult;
import com.google.gerrit.server.config.CanonicalWebUrl;
import com.google.gerrit.server.util.ManualRequestContext;
import com.google.inject.Inject;
import com.google.inject.Provider;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritClient;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritClientReview;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.code.context.ondemand.CodeContextProjectResolver;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.messages.debug.DebugCodeBlocksReview;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.messages.review.RepeatedCommentReferenceFormatter;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.patch.PatchContextBudget;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.patch.comment.GerritCommentRange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.api.ai.AiReplyItem;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.api.ai.AiResponseContent;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.api.gerrit.GerritComment;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.api.gerrit.GerritPermittedVotingRange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.ChangeSetData;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.ReviewScope;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.review.ReviewBatch;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.review.ReviewConcernLedger;
import com.googlesource.gerrit.plugins.reviewai.config.AiModelRoute;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.data.ChangeSetDataHandler;
import com.googlesource.gerrit.plugins.reviewai.data.ReviewConcernPublisher;
import com.googlesource.gerrit.plugins.reviewai.errors.exceptions.AiRequestSupersededException;
import com.googlesource.gerrit.plugins.reviewai.errors.exceptions.GerritReviewException;
import com.googlesource.gerrit.plugins.reviewai.errors.exceptions.StalePatchSetException;
import com.googlesource.gerrit.plugins.reviewai.interfaces.aibackend.common.client.api.ai.IAiClient;
import com.googlesource.gerrit.plugins.reviewai.listener.AiReviewApplicabilityChecker;
import com.googlesource.gerrit.plugins.reviewai.localization.Localizer;
import com.googlesource.gerrit.plugins.reviewai.localization.SystemMessageFormatter;
import com.googlesource.gerrit.plugins.reviewai.metrics.cost.AiBudgetGuard;
import com.googlesource.gerrit.plugins.reviewai.review.topic.ReviewGroupMember;
import com.googlesource.gerrit.plugins.reviewai.review.topic.TopicReviewReplyMapper;
import com.googlesource.gerrit.plugins.reviewai.settings.AiProviderType;
import com.googlesource.gerrit.plugins.reviewai.utils.DiffStats;
import java.util.*;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class PatchSetReviewer {
  private static final String SPLIT_REVIEW_MSG =
      "Too many changes. Please consider splitting into patches smaller "
          + "than %s changed lines for review.";

  private final Configuration config;
  private final GerritClient gerritClient;
  private final ChangeSetData changeSetData;
  private final Provider<GerritClientReview> clientReviewProvider;
  @Getter private final IAiClient openAiClient;
  private final Localizer localizer;
  private final DebugCodeBlocksReview debugCodeBlocksReview;
  private final PatchSetReviewConversationRecorder conversationRecorder;
  private final RepeatedCommentReferenceFormatter repeatedCommentReferenceFormatter;
  private final TopicPatchSetReviewer topicPatchSetReviewer;
  private final TopicReviewReplyMapper topicReviewReplyMapper;
  private final ReviewConcernPublisher reviewConcernPublisher;
  private final PatchSetConcernHandler concernHandler;
  private final ReviewFeedbackLifecycle reviewFeedbackLifecycle;
  private final AiReviewApplicabilityChecker aiReviewApplicabilityChecker;
  private final CodeContextProjectResolver codeContextProjectResolver;

  // Optional so that the reviewer can be built without the AI usage store (tests).
  private AiBudgetGuard budgetGuard;
  private GerritCommentRange gerritCommentRange;
  private List<ReviewBatch> reviewBatches;
  private List<GerritComment> commentProperties;
  private List<Double> reviewScores = new ArrayList<>();

  @Inject
  public PatchSetReviewer(
      GerritClient gerritClient,
      Configuration config,
      ChangeSetData changeSetData,
      Provider<GerritClientReview> clientReviewProvider,
      IAiClient openAiClient,
      Localizer localizer,
      PatchSetReviewConversationRecorder conversationRecorder,
      ReviewConcernPublisher reviewConcernPublisher,
      ReviewFeedbackLifecycle reviewFeedbackLifecycle,
      AiReviewApplicabilityChecker aiReviewApplicabilityChecker,
      CodeContextProjectResolver codeContextProjectResolver,
      @CanonicalWebUrl @Nullable String canonicalWebUrl) {
    this.config = config;
    this.gerritClient = gerritClient;
    this.changeSetData = changeSetData;
    this.clientReviewProvider = clientReviewProvider;
    this.openAiClient = openAiClient;
    this.localizer = localizer;
    this.conversationRecorder = conversationRecorder;
    this.reviewConcernPublisher = reviewConcernPublisher;
    this.concernHandler =
        new PatchSetConcernHandler(gerritClient, changeSetData, reviewConcernPublisher, localizer);
    this.reviewFeedbackLifecycle = reviewFeedbackLifecycle;
    this.aiReviewApplicabilityChecker = aiReviewApplicabilityChecker;
    this.codeContextProjectResolver = codeContextProjectResolver;
    this.repeatedCommentReferenceFormatter =
        new RepeatedCommentReferenceFormatter(
            gerritClient, changeSetData, localizer, canonicalWebUrl);
    this.topicReviewReplyMapper = new TopicReviewReplyMapper();
    this.topicPatchSetReviewer =
        new TopicPatchSetReviewer(config, gerritClient, changeSetData, localizer, this);
    debugCodeBlocksReview = new DebugCodeBlocksReview(localizer);
    log.debug("PatchSetReviewer initialized.");
  }

  public void review(GerritChange change) throws Exception {
    review(change, false);
  }

  @Inject(optional = true)
  void setBudgetGuard(AiBudgetGuard budgetGuard) {
    this.budgetGuard = budgetGuard;
  }

  public void review(GerritChange change, boolean includeAiFailureDetails) throws Exception {
    changeSetData.setReviewChange(change);
    changeSetData.setReviewPublished(false);
    log.debug("Starting review process for change: {}", change.getFullChangeId());
    gerritClient.requireCurrentRevision(change);
    reviewBatches = new ArrayList<>();
    reviewScores = new ArrayList<>();
    changeSetData.setReviewRepeatedCommentsMessage(null);
    changeSetData.setReviewContextSummary(null);
    changeSetData.setReviewModelNote(null);
    changeSetData.setReviewDetachedConcernsMessage(null);
    reviewFeedbackLifecycle.reset(changeSetData);
    if (!changeSetData.shouldRequestAiReview()) {
      log.debug(
          "Skipping patch retrieval and AI request because only a system response is needed.");
      clientReviewProvider.get().setReview(change, reviewBatches, changeSetData, null);
      return;
    }
    commentProperties = gerritClient.getClientData(change).getCommentProperties();
    gerritCommentRange = new GerritCommentRange(gerritClient, change);
    String patchSet = gerritClient.getPatchSet(change);
    prepareConcernContext(change);
    if (shouldSkipAiReviewForEmptyPatchSet(change)) {
      detachPreviousConcernsForEmptyPatchSet(change);
      changeSetData.setReviewSystemMessage(
          SystemMessageFormatter.getLocalizedMessage(localizer, "message.review.skipped"));
      log.debug(
          "Skipping AI review for change {} because no files remain after patch filtering.",
          change.getFullChangeId());
      if (change.getIsCommentEvent() || changeSetData.getForcedReview()) {
        clientReviewProvider.get().setReview(change, reviewBatches, changeSetData, null);
      }
      return;
    }
    ChangeSetDataHandler.update(config, change, gerritClient, changeSetData, localizer);
    ReviewFeedbackLifecycle.Session feedbackSession =
        reviewFeedbackLifecycle.begin(change, changeSetData);

    AiResponseContent reviewReply = null;
    try {
      reviewReply = requestReviewReply(change, withReviewGroupHeader(patchSet), patchSet);
      log.debug("AI final response: {}", reviewReply);
    } catch (AiRequestSupersededException e) {
      reviewFeedbackLifecycle.release(change, feedbackSession, e);
      throw e;
    } catch (Exception e) {
      log.error(
          "AI request failed for change `{}`. domain=`{}`, model=`{}`, requestBody={}. Cause: {}",
          change.getFullChangeId(),
          config.getAiDomain(),
          config.getAiModel(),
          openAiClient.getRequestBody() == null ? "<unavailable>" : openAiClient.getRequestBody(),
          e.getMessage(),
          e);
      setReviewFailureMessage(change, e, includeAiFailureDetails);
    }
    if (reviewReply == null && changeSetData.getReviewSystemMessage() == null) {
      reviewFeedbackLifecycle.settle(change, changeSetData, feedbackSession, false);
      log.debug("Skipping Gerrit review publication because no AI review was performed.");
      return;
    }
    if (reviewReply != null) {
      detachConcernsWithoutFiles(reviewReply, change);
      reviewBatches = retrieveReviewBatches(reviewReply, change);
    }
    Integer reviewScore = getReviewScore(change, reviewReply);
    Map<String, String> publishedCommentIdsByConcern;
    try {
      GerritClientReview reviewClient = reviewClientFor(change);
      publishedCommentIdsByConcern =
          reviewClient.setReviewAndGetPublishedCommentIds(
              change, reviewBatches, changeSetData, reviewScore, reviewReply);
      reviewConcernPublisher.persist(reviewReply, change, publishedCommentIdsByConcern);
      reviewFeedbackLifecycle.settle(change, changeSetData, feedbackSession, reviewReply != null);
      conversationRecorder.record(change, reviewBatches, reviewClient.getPublishedReviewScore());
    } catch (Exception e) {
      reviewFeedbackLifecycle.release(change, feedbackSession, e);
      throw e;
    }
  }

  /**
   * Runs the steps of {@link #review(GerritChange, boolean)} that build the AI request, with the
   * change set's {@code AiRequestPreview} recording the requests instead of sending them. Nothing
   * is published or stored: pending review feedback is read, not claimed. Keep in sync with
   * review().
   */
  public void preview(GerritChange change) throws Exception {
    if (changeSetData.getRequestPreview() == null) {
      throw new IllegalStateException("preview() needs an AiRequestPreview on the ChangeSetData");
    }
    gerritClient.requireCurrentRevision(change);
    changeSetData.setReviewRepeatedCommentsMessage(null);
    reviewFeedbackLifecycle.reset(changeSetData);
    if (!changeSetData.shouldRequestAiReview()) {
      return;
    }
    String patchSet = gerritClient.getPatchSet(change);
    prepareConcernContext(change);
    if (shouldSkipAiReviewForEmptyPatchSet(change)) {
      changeSetData.setReviewSystemMessage(
          SystemMessageFormatter.getLocalizedMessage(localizer, "message.review.skipped"));
      return;
    }
    ChangeSetDataHandler.update(config, change, gerritClient, changeSetData, localizer);
    reviewFeedbackLifecycle.peek(change, changeSetData);
    getReviewReply(change, withReviewGroupHeader(patchSet), patchSet);
  }

  /** Publishes failure feedback only when the review has not already been accepted by Gerrit. */
  public void reportReviewFailure(GerritChange requestedChange) {
    if (changeSetData.isReviewPublished() || Thread.currentThread().isInterrupted()) {
      return;
    }
    GerritChange failedChange =
        Optional.ofNullable(changeSetData.getReviewChange()).orElse(requestedChange);
    try (ManualRequestContext ignored = config.openRequestContext()) {
      changeSetData.getAiRequestCancellation().throwIfSupersessionRequested();
      ChangeApi changeApi = failedChange.getChangeApi(config);
      failedChange.requireCurrentRevision(changeApi);
      ReviewInput input = ReviewInput.create();
      input.message(
          SystemMessageFormatter.getLocalizedErrorMessage(localizer, "message.review.failed"));
      input.notify = NotifyHandling.NONE;
      ReviewResult result = failedChange.getRevisionApi(changeApi).review(input);
      if (result.error != null && !result.error.isEmpty()) {
        throw new GerritReviewException(result.error);
      }
    } catch (StalePatchSetException | AiRequestSupersededException e) {
      log.debug(
          "Skipping failure feedback for superseded review {}", failedChange.getFullChangeId());
    } catch (Exception e) {
      if (e instanceof InterruptedException) {
        Thread.currentThread().interrupt();
      }
      log.warn(
          "Could not publish review failure feedback for {}", failedChange.getFullChangeId(), e);
    }
  }

  private void prepareConcernContext(GerritChange change) throws Exception {
    changeSetData.setPreviousReviewConcernLedger(null);
    changeSetData.setIncrementalPatchSet(null);
    var existingLedger = reviewConcernPublisher.load(change);
    if (existingLedger.isPresent()) {
      changeSetData.setPreviousReviewConcernLedger(existingLedger.get());
      changeSetData.setIncrementalPatchSet(gerritClient.getIncrementalPatchSet(change));
    }
    reviewFeedbackLifecycle.loadMemory(change, changeSetData);
  }

  void detachPreviousConcernsForEmptyPatchSet(GerritChange change) {
    concernHandler.detachPreviousConcernsForEmptyPatchSet(change);
  }

  public void reviewTopic(List<GerritChange> changes, boolean includeAiFailureDetails)
      throws Exception {
    topicPatchSetReviewer.review(changes, includeAiFailureDetails);
  }

  public void reviewGroup(List<ReviewGroupMember> members, boolean includeAiFailureDetails)
      throws Exception {
    topicPatchSetReviewer.reviewGroup(members, includeAiFailureDetails);
  }

  /** Like {@link #preview(GerritChange)}, for the review of a multi-project review group. */
  public void previewGroup(List<ReviewGroupMember> members) throws Exception {
    if (changeSetData.getRequestPreview() == null) {
      throw new IllegalStateException(
          "previewGroup() needs an AiRequestPreview on the ChangeSetData");
    }
    topicPatchSetReviewer.previewGroup(members);
  }

  private String withReviewGroupHeader(String patchSet) {
    String reviewGroupHeader = changeSetData.getReviewGroupHeader();
    if (reviewGroupHeader == null || reviewGroupHeader.isBlank()) {
      return patchSet;
    }
    return reviewGroupHeader + "\n\n" + patchSet;
  }

  boolean shouldSkipAiReviewForEmptyPatchSet(GerritChange change) {
    if (change.getIsCommentEvent()
        || changeSetData.getReviewScope() == ReviewScope.COMMIT_MESSAGE) {
      return false;
    }
    List<String> patchSetFiles =
        gerritClient.getClientData(change).getGerritClientPatchSet().getPatchSetFiles();
    return patchSetFiles == null || patchSetFiles.isEmpty();
  }

  void publishTopicReviewPart(
      AiResponseContent reviewReply,
      GerritChange change,
      String topicFilenamePrefix,
      List<Double> topicReviewScores)
      throws Exception {
    changeSetData.setReviewChange(change);
    changeSetData.setReviewPublished(false);
    reviewBatches = new ArrayList<>();
    reviewScores = new ArrayList<>();
    changeSetData.setReviewNoticeMessage(null);
    changeSetData.setReviewRepeatedCommentsMessage(null);
    changeSetData.setReviewDetachedConcernsMessage(null);
    gerritClient.retrievePatchSetInfo(change);
    gerritClient.getPatchSet(change);
    commentProperties = gerritClient.getClientData(change).getCommentProperties();
    gerritCommentRange = new GerritCommentRange(gerritClient, change);
    ChangeSetDataHandler.update(config, change, gerritClient, changeSetData, localizer);
    if (reviewReply != null) {
      reviewBatches = retrieveReviewBatches(reviewReply, change, topicFilenamePrefix);
    }
    Integer reviewScore =
        reviewReply == null
            ? null
            : getReviewScore(
                change, topicReviewScores == null ? reviewScores : topicReviewScores, reviewReply);
    GerritClientReview reviewClient = reviewClientFor(change);
    Map<String, String> publishedCommentIdsByConcern =
        reviewClient.setReviewAndGetPublishedCommentIds(
            change, reviewBatches, changeSetData, reviewScore, reviewReply);
    reviewConcernPublisher.persist(reviewReply, change, publishedCommentIdsByConcern);
    conversationRecorder.record(change, reviewBatches, reviewClient.getPublishedReviewScore());
  }

  void detachConcernsWithoutFiles(AiResponseContent reviewReply, GerritChange change) {
    concernHandler.detachConcernsWithoutFiles(reviewReply, change);
  }

  void detachConcernsWithoutFiles(
      AiResponseContent reviewReply, GerritChange change, Predicate<String> fileInRevision) {
    concernHandler.detachConcernsWithoutFiles(reviewReply, change, fileInRevision);
  }

  private GerritClientReview reviewClientFor(GerritChange change) {
    return ReviewCommentAnchoring.prepareClient(clientReviewProvider.get(), gerritClient, change);
  }

  List<ReviewBatch> retrieveReviewBatches(AiResponseContent reviewReply, GerritChange change) {
    return retrieveReviewBatches(reviewReply, change, null);
  }

  private List<ReviewBatch> retrieveReviewBatches(
      AiResponseContent reviewReply, GerritChange change, String topicFilenamePrefix) {
    List<ReviewBatch> batches = new ArrayList<>();
    concernHandler.setDetachedConcernsMessage(reviewReply, change, topicFilenamePrefix);
    ReviewCommentAnchoring commentAnchoring =
        new ReviewCommentAnchoring(gerritClient, change, commentProperties, gerritCommentRange);
    List<AiReplyItem> filteredRepeatedReplyItems = new ArrayList<>();
    Set<String> detachedConcernIds = detachedConcernIds(reviewReply);
    List<String> debugDetails = new ArrayList<>();
    log.debug("Retrieving review batches for change: {}", change.getFullChangeId());
    if (reviewReply.getMessageContent() != null && !reviewReply.getMessageContent().isEmpty()) {
      batches.add(new ReviewBatch(reviewReply.getMessageContent()));
      log.debug("Added single message content to review batches.");
      return batches;
    }
    for (AiReplyItem replyItem : reviewReply.getReplies()) {
      Optional<AiReplyItem> topicReplyItem =
          topicReviewReplyMapper.replyForChange(replyItem, topicFilenamePrefix);
      if (topicReplyItem.isEmpty()) {
        continue;
      }
      replyItem = topicReplyItem.get();
      if (isDetachedConcern(replyItem, detachedConcernIds)) {
        continue;
      }
      String reply = replyItem.getReply();
      Double score = replyItem.getScore();
      boolean isIrrelevant = isIrrelevantReply(replyItem);
      boolean isHidden =
          replyItem.isRepeated()
              || replyItem.isDuplicated()
              || replyItem.isConflicting()
              || isIrrelevant;
      boolean hiddenByReplyFilter =
          !change.getIsCommentEvent() && changeSetData.getReplyFilterEnabled() && isHidden;
      if (hiddenByReplyFilter && replyItem.isRepeated() && !isIrrelevant) {
        filteredRepeatedReplyItems.add(replyItem);
      }
      if (isScoredReply(replyItem, isIrrelevant)
          && score != null
          && !isDetachedConcern(replyItem, detachedConcernIds)) {
        log.debug("Score added: {}", score);
        reviewScores.add(score);
      }
      if (reply == null || hiddenByReplyFilter) {
        continue;
      }
      if (changeSetData.getDebugReviewMode()) {
        debugDetails.add(debugCodeBlocksReview.getDebugCodeBlock(replyItem, isHidden));
      }
      ReviewBatch batchMap = new ReviewBatch(reply);
      batchMap.setConcernId(replyItem.getConcernId());
      commentAnchoring.anchor(batchMap, replyItem, reviewReply);
      batches.add(batchMap);
      log.debug("Added review batch from reply item: {}", batchMap);
    }
    if (!debugDetails.isEmpty()) {
      changeSetData.setReviewStatusMessage(String.join("\n\n", debugDetails));
    }
    setRepeatedCommentsMessage(filteredRepeatedReplyItems, change);
    return batches;
  }

  List<Double> getReviewScores(AiResponseContent reviewReply) {
    if (reviewReply == null || reviewReply.getReplies() == null) {
      return List.of();
    }
    List<Double> scores = new ArrayList<>();
    Set<String> detachedConcernIds = detachedConcernIds(reviewReply);
    for (AiReplyItem replyItem : reviewReply.getReplies()) {
      boolean isIrrelevant = isIrrelevantReply(replyItem);
      Double score = replyItem.getScore();
      if (isScoredReply(replyItem, isIrrelevant)
          && score != null
          && !isDetachedConcern(replyItem, detachedConcernIds)) {
        scores.add(score);
      }
    }
    return scores;
  }

  private void setRepeatedCommentsMessage(
      List<AiReplyItem> filteredRepeatedReplyItems, GerritChange change) {
    repeatedCommentReferenceFormatter
        .format(filteredRepeatedReplyItems, change)
        .ifPresent(changeSetData::setReviewRepeatedCommentsMessage);
  }

  /**
   * {@link #getReviewReply(GerritChange, String, String)} for a review that is published: a failure
   * because the provider's account cannot pay (spending limit, credits) pauses the automatic
   * reviews on that provider, and an answer ends the pause.
   *
   * <p>An automatic review whose model is unavailable (spending limit, credits, overload after the
   * retries) runs once more with {@code aiFallbackModel}, when it is set, its provider is not
   * paused and the budgets allow an automatic request; while the selected model's provider is
   * paused, automatic reviews use the fallback model directly. The review message then names the
   * model that reviewed.
   */
  AiResponseContent requestReviewReply(GerritChange change, String patchSet, String sizeReference)
      throws Exception {
    AiModelRoute primary = config.getSelectedAiModelRoute();
    AiProviderType provider = primary == null ? null : primary.provider();
    Optional<AiModelRoute> fallback = getFallbackRoute(change, primary);
    if (fallback.isPresent()
        && AiProviderCooldown.pausedUntil(provider).isPresent()
        && canUseFallback(change, fallback.get())) {
      log.info(
          "Automatic review of {} uses aiFallbackModel {}: {} is paused after a spending limit",
          change.getFullChangeId(),
          fallback.get().modelRoute(),
          provider.getConfigName());
      return reviewWithFallback(change, patchSet, sizeReference, primary, fallback.get(), null);
    }
    try {
      AiResponseContent reply = getReviewReply(change, patchSet, sizeReference);
      if (reply != null) {
        AiProviderCooldown.clear(provider);
      }
      return reply;
    } catch (AiRequestSupersededException e) {
      throw e;
    } catch (Exception e) {
      if (SystemMessageFormatter.isAiAccountRefusal(e)) {
        AiProviderCooldown.start(
            provider, config.getAiSpendingLimitCooldownMinutes(), change.getFullChangeId());
      }
      if (fallback.isEmpty()
          || !SystemMessageFormatter.isAiUnavailable(e)
          || !canUseFallback(change, fallback.get())) {
        throw e;
      }
      log.warn(
          "Automatic review of {} failed with {} ({}); retrying once with aiFallbackModel {}",
          change.getFullChangeId(),
          primary.modelRoute(),
          e.getMessage(),
          fallback.get().modelRoute());
      return reviewWithFallback(change, patchSet, sizeReference, primary, fallback.get(), e);
    }
  }

  private Optional<AiModelRoute> getFallbackRoute(GerritChange change, AiModelRoute primary) {
    if (primary == null || !isAutomaticReview(change)) {
      return Optional.empty();
    }
    return config.getAiFallbackModelRoute().filter(route -> !route.equals(primary));
  }

  private boolean canUseFallback(GerritChange change, AiModelRoute fallback) {
    Optional<java.time.Instant> pausedUntil = AiProviderCooldown.pausedUntil(fallback.provider());
    if (pausedUntil.isPresent()) {
      log.info(
          "Not using aiFallbackModel {} for {}: {} is paused until {} after a spending limit",
          fallback.modelRoute(),
          change.getFullChangeId(),
          fallback.provider().getConfigName(),
          pausedUntil.get());
      return false;
    }
    if (budgetGuard != null) {
      Optional<AiBudgetGuard.Exhausted> exhausted =
          budgetGuard.check(config, change.getProjectName(), AiBudgetGuard.Origin.AUTOMATIC);
      if (exhausted.isPresent()) {
        log.info(
            "Not using aiFallbackModel {} for {}: {} AI budget exhausted",
            fallback.modelRoute(),
            change.getFullChangeId(),
            exhausted.get().budget());
        return false;
      }
    }
    return true;
  }

  private AiResponseContent reviewWithFallback(
      GerritChange change,
      String patchSet,
      String sizeReference,
      AiModelRoute primary,
      AiModelRoute fallback,
      @Nullable Exception primaryFailure)
      throws Exception {
    AiResponseContent reply;
    try {
      reply =
          config.withAiModelRoute(fallback, () -> getReviewReply(change, patchSet, sizeReference));
    } catch (AiRequestSupersededException e) {
      throw e;
    } catch (Exception fallbackFailure) {
      log.warn(
          "aiFallbackModel {} failed too for {}: {}",
          fallback.modelRoute(),
          change.getFullChangeId(),
          fallbackFailure.getMessage());
      if (SystemMessageFormatter.isAiAccountRefusal(fallbackFailure)) {
        AiProviderCooldown.start(
            fallback.provider(),
            config.getAiSpendingLimitCooldownMinutes(),
            change.getFullChangeId());
      }
      if (primaryFailure == null) {
        throw fallbackFailure;
      }
      primaryFailure.addSuppressed(fallbackFailure);
      throw primaryFailure;
    }
    if (reply != null) {
      AiProviderCooldown.clear(fallback.provider());
      String reason =
          primaryFailure == null || SystemMessageFormatter.isAiAccountRefusal(primaryFailure)
              ? "spending limit"
              : "overloaded";
      changeSetData.setReviewModelNote(
          SystemMessageFormatter.getLocalizedMessage(
              localizer,
              "message.review.fallback.model",
              fallback.modelRoute(),
              primary.modelRoute(),
              reason));
    }
    return reply;
  }

  /**
   * Sets the error message of a review whose AI request failed. A failed automatic review is
   * reported once per patch set: a provider that keeps failing does not add the same error for
   * every deferred or group review of the patch set.
   */
  void setReviewFailureMessage(
      GerritChange change, Exception failure, boolean includeAiFailureDetails) {
    SystemMessageFormatter.logAiSpendingLimit(failure, change.getFullChangeId());
    if (isAutomaticReview(change) && !AutomaticReviewFailures.firstReport(change)) {
      log.info(
          "Not publishing the failure of the automatic review of {} again: it was reported on"
              + " this patch set already ({})",
          change.getFullChangeId(),
          AutomaticReviewFailures.key(change));
      return;
    }
    String failureMessageKey = SystemMessageFormatter.getAiFailureMessageKey(failure);
    String publicErrorMessage =
        SystemMessageFormatter.getLocalizedErrorMessage(localizer, failureMessageKey);
    changeSetData.setReviewSystemMessage(publicErrorMessage);
    changeSetData.setReviewStatusMessage(
        includeAiFailureDetails
            ? SystemMessageFormatter.getLocalizedErrorMessageWithReason(
                localizer, failureMessageKey, failure)
            : publicErrorMessage);
  }

  /** A review nobody asked for: of a new patch set, or deferred until a label was set. */
  boolean isAutomaticReview(GerritChange change) {
    return !Boolean.TRUE.equals(change.getIsCommentEvent())
        && (!Boolean.TRUE.equals(changeSetData.getForcedReview())
            || Boolean.TRUE.equals(changeSetData.getDeferredReview()));
  }

  AiResponseContent getReviewReply(GerritChange change, String patchSet) throws Exception {
    return getReviewReply(change, patchSet, patchSet);
  }

  /**
   * Generates the review reply, refusing when the change is larger than the configured limit.
   *
   * <p>The size is the number of changed lines, not the number of lines of patch: see {@link
   * DiffStats#changedLines(String)} for why the difference matters.
   *
   * @param sizeReference the patch whose size decides whether the review runs. On a re-review the
   *     delta is measured instead, because that is what the review reasons about — the full patch
   *     of a change under review since an earlier patch set is mostly history by then. A topic
   *     review passes the largest of its changes, because the limit applies to a change rather than
   *     to a topic: an author can split a change, not a topic.
   */
  AiResponseContent getReviewReply(GerritChange change, String patchSet, String sizeReference)
      throws Exception {
    log.debug("Generating review reply for patch set.");
    String measured = changeSetData.getIncrementalPatchSet();
    if (measured == null || measured.isBlank()) {
      measured = sizeReference;
    }
    int changedLines = DiffStats.changedLines(measured);
    PatchContextBudget.Result fitted = fitToContextBudget(change, patchSet);
    patchSet =
        fitted.shortened()
            ? ReviewContextSummary.patchNote(fitted) + "\n\n" + fitted.patch()
            : fitted.patch();
    if (changedLines > config.getMaxReviewLines()) {
      log.warn(
          "Change too large for review, changed lines: {}, max allowed: {}",
          changedLines,
          config.getMaxReviewLines());
      changeSetData.setReviewSystemMessage(
          String.format(SPLIT_REVIEW_MSG, config.getMaxReviewLines()));
      return null;
    }

    boolean aiReviewConditionMet =
        !changeSetData.getForcedReview()
            || aiReviewApplicabilityChecker.isApplicable(change, config.getAiReviewApplicableIf());
    changeSetData.setAiReviewConditionMet(aiReviewConditionMet);
    changeSetData.setConditionLabels(
        aiReviewConditionMet
            ? gerritClient.getConditionLabels(change, config.getAiReviewApplicableIf())
            : Map.of());
    changeSetData.setCodeContextProjects(
        codeContextProjectResolver == null
            ? List.of()
            : codeContextProjectResolver.resolve(config));
    AiResponseContent response = openAiClient.ask(changeSetData, change, patchSet);
    changeSetData.getAiRequestCancellation().throwIfSupersessionRequested();
    return response;
  }

  /**
   * Shortens the patch and the incremental patch of a follow-up review to {@code
   * patchContextBudgetLines}, and records what the AI gets: the shortened files for the code
   * context tools and a summary for the review message and the request preview.
   */
  private PatchContextBudget.Result fitToContextBudget(GerritChange change, String patchSet) {
    int budget = config.getPatchContextBudgetLines();
    int minContextLines = config.getPatchContextLines();
    PatchContextBudget.Result fitted = PatchContextBudget.fit(patchSet, budget, minContextLines);
    Set<String> shortenedFiles = new LinkedHashSet<>(fitted.shortenedFiles().keySet());
    String incrementalPatchSet = changeSetData.getIncrementalPatchSet();
    if (incrementalPatchSet != null && !incrementalPatchSet.isBlank()) {
      PatchContextBudget.Result incremental =
          PatchContextBudget.fit(incrementalPatchSet, budget, minContextLines);
      changeSetData.setIncrementalPatchSet(incremental.patch());
      shortenedFiles.addAll(incremental.shortenedFiles().keySet());
    }
    changeSetData.setPatchContextShortenedFiles(Set.copyOf(shortenedFiles));
    changeSetData.setPatchFiles(Set.copyOf(PatchContextBudget.filePaths(patchSet)));
    String summary =
        ReviewContextSummary.format(
            localizer, config, fitted, changeSetData.getReviewedChangeCount());
    changeSetData.setReviewContextSummary(summary);
    if (summary != null && changeSetData.getRequestPreview() != null) {
      changeSetData.getRequestPreview().note(summary.replace("_", ""));
    }
    boolean review =
        !Boolean.TRUE.equals(change.getIsCommentEvent())
            || Boolean.TRUE.equals(changeSetData.getForcedReview());
    if (summary != null && review) {
      // The waiting Review Agent panel shows at once what the review works on. A member reviewed
      // on its own in a large group is named, the others say "the patch of this change".
      boolean groupMember =
          changeSetData.getReviewedChangeCount() == null
              && !changeSetData.getReviewGroupChangesByPrefix().isEmpty();
      changeSetData.reportProgress(
          groupMember
              ? "Change "
                  + change.getChangeNumber().map(String::valueOf).orElse("?")
                  + ": "
                  + summary
              : summary);
    }
    log.info(
        "Review context for {}: {} of {} patch lines sent, shortened files: {}",
        change.getFullChangeId(),
        fitted.lines(),
        fitted.originalLines(),
        fitted.shortenedFiles());
    return fitted;
  }

  Integer getReviewScore(GerritChange change, AiResponseContent reviewReply) {
    return reviewReply == null ? null : getReviewScore(change, reviewScores, reviewReply);
  }

  private Integer getReviewScore(
      GerritChange change, List<Double> scores, AiResponseContent reviewReply) {
    log.debug("Calculating review score for change ID: {}", change.getFullChangeId());
    if (changeSetData.getSuggestMode()) {
      return null;
    }
    if (config.isVotingEnabled()) {
      if (change.getIsCommentEvent()) {
        return null;
      }
      boolean allConcernsDismissed =
          reviewReply != null
              && reviewReply.getPendingConcernUpdates() != null
              && reviewReply
                  .getPendingConcernUpdates()
                  .get(change.getFullChangeId())
                  .map(ReviewConcernLedger::allConcernsDismissed)
                  .orElse(false);
      int reviewScore = scores.isEmpty() ? 0 : normalizeReviewScore(Collections.min(scores));
      if (reviewScore == 0
          && config.getConvertNeutralReviewScoreToPositive()
          && !allConcernsDismissed
          && canVotePositive()) {
        reviewScore = 1;
      }
      if (reviewScore > 0 && isPartialReview()) {
        changeSetData.setReviewNoticeMessage(
            localizer.getText("message.review.partial.positive.score.skipped"));
        return null;
      }
      return reviewScore;
    } else {
      return null;
    }
  }

  private boolean isPartialReview() {
    return changeSetData.getReviewScope() == ReviewScope.PATCHSET
        || changeSetData.getReviewScope() == ReviewScope.COMMIT_MESSAGE;
  }

  private int normalizeReviewScore(double score) {
    // Gerrit labels are integers. Keep decimal scores in replies, but normalize the aggregated
    // vote to the permitted Gerrit range at submission time when it is available.
    int normalizedScore = (int) Math.floor(score);
    GerritPermittedVotingRange permittedVotingRange = changeSetData.getPermittedVotingRange();
    if (permittedVotingRange == null) {
      return normalizedScore;
    }
    return Math.clamp(
        normalizedScore, permittedVotingRange.getMin(), permittedVotingRange.getMax());
  }

  private boolean canVotePositive() {
    GerritPermittedVotingRange permittedVotingRange = changeSetData.getPermittedVotingRange();
    return permittedVotingRange == null || permittedVotingRange.getMax() >= 1;
  }

  private boolean isIrrelevantReply(AiReplyItem replyItem) {
    return replyItem.getRelevance() != null
        && replyItem.getRelevance() < config.getFilterCommentsRelevanceThreshold();
  }

  private boolean isScoredReply(AiReplyItem replyItem, boolean isIrrelevant) {
    return !replyItem.isDuplicated() && !replyItem.isConflicting() && !isIrrelevant;
  }
}
