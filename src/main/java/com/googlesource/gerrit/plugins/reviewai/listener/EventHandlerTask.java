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

package com.googlesource.gerrit.plugins.reviewai.listener;

import com.google.common.annotations.VisibleForTesting;
import com.google.gerrit.entities.Account;
import com.google.gerrit.entities.Change;
import com.google.gerrit.server.CurrentUser;
import com.google.gerrit.server.IdentifiedUser;
import com.google.gerrit.server.account.AccountCache;
import com.google.gerrit.server.data.AccountAttribute;
import com.google.gerrit.server.events.CommentAddedEvent;
import com.google.gerrit.server.events.PatchSetCreatedEvent;
import com.google.gerrit.server.events.PatchSetEvent;
import com.google.inject.Inject;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.account.ReviewAiUser;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritClient;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.ChangeSetData;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.CommentData;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.GerritClientData;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.data.ReviewFeedbackPublisher;
import com.googlesource.gerrit.plugins.reviewai.interfaces.listener.IEventHandlerType;
import com.googlesource.gerrit.plugins.reviewai.localization.Localizer;
import com.googlesource.gerrit.plugins.reviewai.localization.SystemMessageFormatter;
import com.googlesource.gerrit.plugins.reviewai.metrics.ReviewAiMetrics;
import com.googlesource.gerrit.plugins.reviewai.metrics.cost.AiBudgetGuard;
import com.googlesource.gerrit.plugins.reviewai.permissions.AiAction;
import com.googlesource.gerrit.plugins.reviewai.permissions.AiRole;
import com.googlesource.gerrit.plugins.reviewai.permissions.AiRolePolicy;
import com.googlesource.gerrit.plugins.reviewai.permissions.AiRoleResolver;
import com.googlesource.gerrit.plugins.reviewai.review.AiProviderCooldown;
import com.googlesource.gerrit.plugins.reviewai.review.PatchSetReviewer;
import com.googlesource.gerrit.plugins.reviewai.web.AiReviewPermission;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class EventHandlerTask implements Runnable {
  @VisibleForTesting
  public enum Result {
    OK,
    NOT_SUPPORTED,
    SUPERSEDED,
    FAILURE
  }

  public enum SupportedEvents {
    PATCH_SET_CREATED,
    COMMENT_ADDED
  }

  public static final Map<SupportedEvents, Class<?>> EVENT_CLASS_MAP =
      Map.of(
          SupportedEvents.PATCH_SET_CREATED, PatchSetCreatedEvent.class,
          SupportedEvents.COMMENT_ADDED, CommentAddedEvent.class);

  private static final Map<String, SupportedEvents> EVENT_TYPE_MAP =
      Map.of(
          "patchset-created", SupportedEvents.PATCH_SET_CREATED,
          "comment-added", SupportedEvents.COMMENT_ADDED);

  private final Configuration config;
  private final GerritClient gerritClient;
  private final ChangeSetData changeSetData;
  private final GerritChange change;
  private final PatchSetReviewer reviewer;
  private final AiReviewPermission aiReviewPermission;
  private final IdentifiedUser.GenericFactory identifiedUserFactory;
  private final AccountCache accountCache;
  private final AiRoleResolver roleResolver;
  private final ReviewAgentEventRequestStatusUpdater reviewAgentRequestStatusUpdater;
  private final TopicPatchSetReviewCoordinator topicPatchSetReviewCoordinator;
  private final AiReviewApplicabilityChecker aiReviewApplicabilityChecker;
  private final ReviewGroupResolver reviewGroupResolver;
  private final ReviewAiMetrics metrics;
  private final ReviewFeedbackPublisher reviewFeedbackPublisher;
  private final Localizer localizer;
  private final AiBudgetGuard budgetGuard;
  private final DeniedAiRequestNotifier deniedAiRequestNotifier;

  private SupportedEvents processing_event_type;
  private IEventHandlerType eventHandlerType;
  private CurrentUser eventUser;
  private String sourceEventId;
  private boolean preparationAttempted;
  private boolean commentAddressed;
  private boolean administratorUser;

  @Inject
  EventHandlerTask(
      Configuration config,
      ChangeSetData changeSetData,
      GerritChange change,
      PatchSetReviewer reviewer,
      GerritClient gerritClient,
      AiReviewPermission aiReviewPermission,
      IdentifiedUser.GenericFactory identifiedUserFactory,
      AccountCache accountCache,
      AiRoleResolver roleResolver,
      ReviewAgentEventRequestStatusUpdater reviewAgentRequestStatusUpdater,
      TopicPatchSetReviewCoordinator topicPatchSetReviewCoordinator,
      AiReviewApplicabilityChecker aiReviewApplicabilityChecker,
      ReviewGroupResolver reviewGroupResolver,
      ReviewAiMetrics metrics,
      ReviewFeedbackPublisher reviewFeedbackPublisher,
      Localizer localizer,
      AiBudgetGuard budgetGuard,
      DeniedAiRequestNotifier deniedAiRequestNotifier) {
    this.changeSetData = changeSetData;
    this.change = change;
    this.reviewer = reviewer;
    this.gerritClient = gerritClient;
    this.config = config;
    this.aiReviewPermission = aiReviewPermission;
    this.identifiedUserFactory = identifiedUserFactory;
    this.accountCache = accountCache;
    this.roleResolver = roleResolver;
    this.reviewAgentRequestStatusUpdater = reviewAgentRequestStatusUpdater;
    this.topicPatchSetReviewCoordinator = topicPatchSetReviewCoordinator;
    this.aiReviewApplicabilityChecker = aiReviewApplicabilityChecker;
    this.reviewGroupResolver = reviewGroupResolver;
    this.metrics = metrics;
    this.reviewFeedbackPublisher = reviewFeedbackPublisher;
    this.localizer = localizer;
    this.budgetGuard = budgetGuard;
    this.deniedAiRequestNotifier = deniedAiRequestNotifier;
    log.debug("EventHandlerTask initialized for change ID: {}", change.getFullChangeId());
  }

  @Override
  public void run() {
    log.debug("EventHandlerTask started for event type: {}", change.getEventType());
    Result result = execute();
    log.debug("EventHandlerTask execution completed with result: {}", result);
  }

  @VisibleForTesting
  public Result execute() {
    return execute(null);
  }

  public Result execute(String requestedSourceEventId) {
    PreparedEventHandlerTask preparedTask = prepareForIntake(requestedSourceEventId);
    if (preparedTask.decision().disposition() == AiRequestIntakeDecision.Disposition.IGNORE) {
      preparedTask.discard();
      return Result.NOT_SUPPORTED;
    }
    return preparedTask.execute();
  }

  PreparedEventHandlerTask prepareForIntake(String requestedSourceEventId) {
    if (preparationAttempted) {
      throw new IllegalStateException("Event handler task is already prepared");
    }
    preparationAttempted = true;
    log.debug("Starting event processing for change ID: {}", change.getFullChangeId());
    sourceEventId = requestedSourceEventId;
    boolean preprocessed = preProcessEvent();
    if (preprocessed && isAutomaticRequest()) {
      // The model chosen in the Review Agent chat applies to the chat and to requested reviews,
      // not to the automatic reviews of every later patch set.
      config.ignoreSelectedAiModel();
    }
    ReviewAgentEventRequestStatusUpdater.PendingRequest pendingRequest =
        reviewAgentRequestStatusUpdater.getPendingRequest(sourceEventId);
    AiRequestIntakeDecision decision =
        preprocessed ? classify() : AiRequestIntakeDecision.ignored();
    if (!preprocessed) {
      log.debug(
          "Preprocessing event not supported or failed for event type: {}", change.getEventType());
    }
    String budgetRefusalMessage = null;
    Optional<AiBudgetGuard.Exhausted> exhaustedBudget = checkBudget(decision);
    if (exhaustedBudget.isPresent()) {
      AiBudgetGuard.Exhausted exhausted = exhaustedBudget.get();
      if (isAutomaticRequest()) {
        log.info(
            "Skipping automatic AI review of {}: {} AI budget exhausted ({} = {} USD, estimated"
                + " spend {} USD)",
            change.getFullChangeId(),
            exhausted.budget(),
            exhausted.configKey(),
            formatUsd(exhausted.limitUsd()),
            formatUsd(exhausted.spentUsd()));
        decision = AiRequestIntakeDecision.ignored();
      } else {
        log.info(
            "Refusing AI request on {}: {} AI budget exhausted beyond the manual allowance"
                + " ({} = {} USD, estimated spend {} USD)",
            change.getFullChangeId(),
            exhausted.budget(),
            exhausted.configKey(),
            formatUsd(exhausted.limitUsd()),
            formatUsd(exhausted.spentUsd()));
        budgetRefusalMessage =
            SystemMessageFormatter.getLocalizedWarningMessage(
                localizer,
                "message.ai.budget.exhausted",
                exhausted.budget(),
                formatUsd(exhausted.spentUsd()),
                formatUsd(exhausted.limitUsd()));
        decision = AiRequestIntakeDecision.direct();
      }
    }
    if (decision.disposition() != AiRequestIntakeDecision.Disposition.IGNORE
        && isAutomaticRequest()) {
      Optional<Instant> pausedUntil = AiProviderCooldown.automaticReviewsPausedUntil(config);
      if (pausedUntil.isPresent()) {
        log.info(
            "Skipping automatic AI review of {}: {} refused a request for its spending limit;"
                + " automatic reviews pause until {} (aiSpendingLimitCooldownMinutes)",
            change.getFullChangeId(),
            config.getAiProviderType().getConfigName(),
            pausedUntil.get());
        decision = AiRequestIntakeDecision.ignored();
      }
    }
    return new PreparedEventHandlerTask(
        decision,
        sourceEventId,
        eventHandlerType,
        change,
        changeSetData,
        reviewer,
        administratorUser,
        pendingRequest,
        metrics,
        localizer,
        budgetRefusalMessage);
  }

  private Optional<AiBudgetGuard.Exhausted> checkBudget(AiRequestIntakeDecision decision) {
    if (budgetGuard == null
        || decision.disposition() != AiRequestIntakeDecision.Disposition.PERSIST) {
      return Optional.empty();
    }
    return budgetGuard.check(
        config,
        change.getProjectName(),
        isAutomaticRequest() ? AiBudgetGuard.Origin.AUTOMATIC : AiBudgetGuard.Origin.MANUAL);
  }

  private boolean isAutomaticRequest() {
    return isAutomaticRequest(change, changeSetData);
  }

  /** A review of a new patch set or a deferred (label-triggered) review, not one asked for. */
  static boolean isAutomaticRequest(GerritChange change, ChangeSetData changeSetData) {
    return change.getPatchSetEvent() instanceof PatchSetCreatedEvent
        || Boolean.TRUE.equals(changeSetData.getDeferredReview());
  }

  private static String formatUsd(double usd) {
    return String.format(Locale.ROOT, "%.2f", usd);
  }

  private boolean preProcessEvent() {
    String eventType = Optional.ofNullable(change.getEventType()).orElse("");
    processing_event_type = EVENT_TYPE_MAP.get(eventType);
    if (processing_event_type == null) {
      log.debug("Event type not supported: {}", eventType);
      return false;
    }
    eventUser = getEventUser();
    if (isOwnCommentEvent()) {
      // The plugin never answers its own comments; checking its permission only logged a denial.
      log.debug("Ignoring the ReviewAI user's own comment on {}", change.getFullChangeId());
      return false;
    }
    if (!isReviewEnabled(change)) {
      log.debug("Review not enabled for event type: {}", eventType);
      return false;
    }

    IEventHandlerType.PreprocessResult preprocessResult;
    do {
      eventHandlerType = getEventHandlerType();
      log.debug("Event handler type resolved for event: {}", eventType);
      preprocessResult = eventHandlerType.preprocessEvent();
      captureCommentEventContext();
      switch (preprocessResult) {
        case EXIT -> {
          log.debug("Exiting event handler preprocessing for event type: {}", eventType);
          return false;
        }
        case SWITCH_TO_PATCH_SET_CREATED -> {
          log.debug("Switching to patch set created event type");
          processing_event_type = SupportedEvents.PATCH_SET_CREATED;
        }
      }
    } while (preprocessResult == IEventHandlerType.PreprocessResult.SWITCH_TO_PATCH_SET_CREATED);
    log.debug("Preprocessing completed successfully for event type: {}", eventType);
    return true;
  }

  private AiRequestIntakeDecision classify() {
    if (change.getPatchSetEvent() instanceof PatchSetCreatedEvent) {
      return AiRequestIntakeClassifier.patchSetReview();
    }
    return AiRequestIntakeClassifier.comment(
        commentAddressed, Boolean.TRUE.equals(changeSetData.getDeferredReview()), changeSetData);
  }

  private void captureCommentEventContext() {
    if (!(change.getPatchSetEvent() instanceof CommentAddedEvent)) {
      return;
    }
    GerritClientData clientData = gerritClient.getClientData(change);
    CommentData commentData = clientData == null ? null : clientData.getCommentData();
    if (commentData != null) {
      if (sourceEventId == null) {
        sourceEventId = commentData.getSourceChangeMessageId();
      }
      commentAddressed =
          commentAddressed
              || commentData.getAddressedComments() != null
                  && !commentData.getAddressedComments().isEmpty();
    }
  }

  private IEventHandlerType getEventHandlerType() {
    Change.Id changeId = change.getChangeNumber().map(Change::id).orElse(null);
    AiRole userRole = roleResolver.resolve(config, eventUser, change.getProjectNameKey(), changeId);
    administratorUser = AiRolePolicy.isAllowed(userRole, AiAction.USE_ADMINISTRATOR_FEATURES);
    return switch (processing_event_type) {
      case PATCH_SET_CREATED ->
          new EventHandlerTypePatchSetReview(
              config,
              changeSetData,
              change,
              reviewer,
              gerritClient,
              topicPatchSetReviewCoordinator,
              aiReviewApplicabilityChecker,
              reviewGroupResolver.forUser(eventUser),
              administratorUser);
      case COMMENT_ADDED ->
          new EventHandlerTypeCommentAdded(
              config,
              changeSetData,
              change,
              reviewer,
              gerritClient,
              aiReviewApplicabilityChecker,
              reviewFeedbackPublisher,
              userRole,
              sourceEventId);
    };
  }

  private boolean isReviewEnabled(GerritChange change) {
    if (!aiReviewPermission.canAiReview(change, eventUser)) {
      // INFO, so that a wrong AI Review permission (ACL) shows in error_log
      log.info(aiReviewDeniedMessage(getEventAccount(), eventUser, change));
      if (deniedAiRequestNotifier != null) {
        deniedAiRequestNotifier.notifyIfExplicitRequest(change, getEventAccount().orElse(null));
      }
      return false;
    }

    return true;
  }

  private boolean isOwnCommentEvent() {
    if (processing_event_type != SupportedEvents.COMMENT_ADDED) {
      return false;
    }
    try {
      return ReviewAiUser.matches(
          getEventAccount().orElse(null),
          config.getUserId(),
          config.getGerritUserName(),
          config.getGerritUserEmail());
    } catch (RuntimeException e) {
      log.debug("Could not compare the event user with the ReviewAI user", e);
      return false;
    }
  }

  /** Names the user and the change of an event skipped for lack of the AI Review permission. */
  static String aiReviewDeniedMessage(
      Optional<AccountAttribute> eventAccount, CurrentUser eventUser, GerritChange change) {
    String accountId =
        eventAccount
            .map(account -> account.accountId)
            .map(String::valueOf)
            .or(
                () ->
                    Optional.ofNullable(eventUser)
                        .filter(CurrentUser::isIdentifiedUser)
                        .map(user -> String.valueOf(user.getAccountId().get())))
            .orElse("?");
    String username =
        eventAccount
            .map(account -> account.username)
            .or(() -> Optional.ofNullable(eventUser).flatMap(CurrentUser::getUserName))
            .orElse("?");
    return String.format(
        "Not reviewing change %s (%s): the event user %s (account %s) lacks the AI Review"
            + " permission on its branch",
        change.getChangeNumber().map(String::valueOf).orElse("?"),
        change.getFullChangeId(),
        username,
        accountId);
  }

  private CurrentUser getEventUser() {
    Optional<AccountAttribute> eventAccount = getEventAccount();
    if (eventAccount.isEmpty()) {
      return null;
    }

    AccountAttribute account = eventAccount.get();
    if (account.accountId != null) {
      return identifiedUserFactory.create(Account.id(account.accountId));
    }
    return Optional.ofNullable(account.username)
        .flatMap(accountCache::getByUsername)
        .map(identifiedUserFactory::create)
        .orElse(null);
  }

  private Optional<AccountAttribute> getEventAccount() {
    PatchSetEvent patchSetEvent = change.getPatchSetEvent();
    try {
      return switch (processing_event_type) {
        case COMMENT_ADDED ->
            patchSetEvent instanceof CommentAddedEvent commentAddedEvent
                ? Optional.ofNullable(
                    commentAddedEvent.author == null ? null : commentAddedEvent.author.get())
                : Optional.empty();
        case PATCH_SET_CREATED ->
            patchSetEvent instanceof PatchSetCreatedEvent patchSetCreatedEvent
                ? Optional.ofNullable(
                    patchSetCreatedEvent.uploader == null
                        ? null
                        : patchSetCreatedEvent.uploader.get())
                : Optional.empty();
      };
    } catch (RuntimeException e) {
      log.debug("Failed to retrieve event account for change {}", change.getFullChangeId(), e);
      return Optional.empty();
    }
  }
}
