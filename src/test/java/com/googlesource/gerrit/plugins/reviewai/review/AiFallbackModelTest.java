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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.BranchNameKey;
import com.google.gerrit.entities.Change;
import com.google.gerrit.entities.Project;
import com.google.inject.util.Providers;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritClient;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritClientReview;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.api.ai.AiResponseContent;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.ChangeSetData;
import com.googlesource.gerrit.plugins.reviewai.config.AiModelRoute;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.data.ReviewConcernPublisher;
import com.googlesource.gerrit.plugins.reviewai.interfaces.aibackend.common.client.api.ai.IAiClient;
import com.googlesource.gerrit.plugins.reviewai.listener.AiReviewApplicabilityChecker;
import com.googlesource.gerrit.plugins.reviewai.localization.Localizer;
import com.googlesource.gerrit.plugins.reviewai.metrics.cost.AiBudgetGuard;
import com.googlesource.gerrit.plugins.reviewai.settings.AiProviderType;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.Callable;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class AiFallbackModelTest {
  private static final AiModelRoute FLASH =
      new AiModelRoute(AiProviderType.GEMINI, "gemini-3.8-flash");
  private static final AiModelRoute SONNET =
      new AiModelRoute(AiProviderType.ANTHROPIC, "claude-sonnet-5-5");
  private static final String SPENDING_CAP =
      "429 RESOURCE_EXHAUSTED: Your project has exceeded its monthly spending cap.";

  private final List<AiModelRoute> askedRoutes = new ArrayList<>();
  private AiModelRoute activeRoute;
  private Configuration config;
  private ChangeSetData changeSetData;
  private IAiClient aiClient;
  private PatchSetReviewer reviewer;

  @Before
  public void setUp() throws Exception {
    AiProviderCooldown.reset(Clock.systemUTC());
    AutomaticReviewFailures.reset();
    config = mock(Configuration.class);
    when(config.getLocaleDefault()).thenReturn(Locale.ROOT);
    when(config.getMaxReviewLines()).thenReturn(1000);
    when(config.getAiSpendingLimitCooldownMinutes()).thenReturn(30);
    when(config.getAiFallbackModelRoute()).thenReturn(Optional.of(SONNET));
    when(config.getSelectedAiModelRoute())
        .thenAnswer(ignored -> activeRoute == null ? FLASH : activeRoute);
    when(config.withAiModelRoute(any(), any()))
        .thenAnswer(
            invocation -> {
              activeRoute = invocation.getArgument(0);
              try {
                return ((Callable<?>) invocation.getArgument(1)).call();
              } finally {
                activeRoute = null;
              }
            });
    changeSetData = new ChangeSetData(1);
    aiClient = mock(IAiClient.class);
    reviewer =
        new PatchSetReviewer(
            mock(GerritClient.class),
            config,
            changeSetData,
            Providers.of(mock(GerritClientReview.class)),
            aiClient,
            new Localizer(config),
            mock(PatchSetReviewConversationRecorder.class),
            mock(ReviewConcernPublisher.class),
            mock(ReviewFeedbackLifecycle.class),
            mock(AiReviewApplicabilityChecker.class),
            null,
            null);
  }

  @After
  public void tearDown() {
    AiProviderCooldown.reset(Clock.systemUTC());
    AutomaticReviewFailures.reset();
  }

  private void answer(Exception primaryFailure, Exception fallbackFailure) throws Exception {
    when(aiClient.ask(any(), any(), anyString()))
        .thenAnswer(
            invocation -> {
              AiModelRoute route = config.getSelectedAiModelRoute();
              askedRoutes.add(route);
              Exception failure = route.equals(FLASH) ? primaryFailure : fallbackFailure;
              if (failure != null) {
                throw failure;
              }
              return new AiResponseContent("reviewed by " + route.modelRoute());
            });
  }

  @Test
  public void anOverloadedModelIsRetriedOnceWithTheFallbackModel() throws Exception {
    answer(new dev.langchain4j.exception.InternalServerException("503 UNAVAILABLE"), null);

    AiResponseContent reply = reviewer.requestReviewReply(change(), "diff", "diff");

    assertEquals("reviewed by Anthropic/claude-sonnet-5-5", reply.getMessageContent());
    assertEquals(List.of(FLASH, SONNET), askedRoutes);
    assertEquals(
        "Reviewed with Anthropic/claude-sonnet-5-5 because Gemini/gemini-3.8-flash was"
            + " unavailable (overloaded).",
        changeSetData.getReviewModelNote());
    assertTrue(AiProviderCooldown.pausedUntil(AiProviderType.GEMINI).isEmpty());
  }

  @Test
  public void aSpendingLimitPausesTheModelAndLaterReviewsUseTheFallbackDirectly() throws Exception {
    answer(new RuntimeException(SPENDING_CAP), null);

    reviewer.requestReviewReply(change(), "diff", "diff");
    assertTrue(AiProviderCooldown.pausedUntil(AiProviderType.GEMINI).isPresent());
    assertTrue(changeSetData.getReviewModelNote().endsWith("(spending limit)."));
    assertTrue(AiProviderCooldown.automaticReviewsPausedUntil(config).isEmpty());

    askedRoutes.clear();
    reviewer.requestReviewReply(change(), "diff", "diff");
    assertEquals(List.of(SONNET), askedRoutes);
  }

  @Test
  public void aRequestedReviewDoesNotFallBack() throws Exception {
    RuntimeException failure =
        new dev.langchain4j.exception.InternalServerException("503 UNAVAILABLE");
    answer(failure, null);
    changeSetData.setForcedReview(true);

    assertSame(
        failure,
        assertThrows(
            RuntimeException.class, () -> reviewer.requestReviewReply(change(), "diff", "diff")));
    assertEquals(List.of(FLASH), askedRoutes);
    assertNull(changeSetData.getReviewModelNote());
  }

  @Test
  public void anUnreadableAnswerDoesNotFallBack() throws Exception {
    RuntimeException failure =
        new RuntimeException(new com.google.gson.JsonSyntaxException("Invalid escape"));
    answer(failure, null);

    assertThrows(
        RuntimeException.class, () -> reviewer.requestReviewReply(change(), "diff", "diff"));
    assertEquals(List.of(FLASH), askedRoutes);
  }

  @Test
  public void aFailingFallbackReportsTheFirstFailure() throws Exception {
    RuntimeException primaryFailure =
        new dev.langchain4j.exception.InternalServerException("503 UNAVAILABLE");
    RuntimeException fallbackFailure =
        new dev.langchain4j.exception.RateLimitException("429 rate limited");
    answer(primaryFailure, fallbackFailure);

    Exception thrown =
        assertThrows(
            RuntimeException.class, () -> reviewer.requestReviewReply(change(), "diff", "diff"));

    assertSame(primaryFailure, thrown);
    assertSame(fallbackFailure, thrown.getSuppressed()[0]);
    assertEquals(List.of(FLASH, SONNET), askedRoutes);
  }

  @Test
  public void anExhaustedBudgetStopsTheFallback() throws Exception {
    answer(new dev.langchain4j.exception.InternalServerException("503 UNAVAILABLE"), null);
    AiBudgetGuard budgetGuard = mock(AiBudgetGuard.class);
    when(budgetGuard.check(eq(config), any(), eq(AiBudgetGuard.Origin.AUTOMATIC)))
        .thenReturn(Optional.of(new AiBudgetGuard.Exhausted("daily", "aiBudgetDailyUsd", 21, 20)));
    reviewer.setBudgetGuard(budgetGuard);

    assertThrows(
        RuntimeException.class, () -> reviewer.requestReviewReply(change(), "diff", "diff"));
    assertEquals(List.of(FLASH), askedRoutes);
    verify(budgetGuard, times(1)).check(eq(config), any(), eq(AiBudgetGuard.Origin.AUTOMATIC));
  }

  @Test
  public void automaticReviewsStayPausedWithoutAFallbackOfAnotherProvider() {
    AiProviderCooldown.start(AiProviderType.GEMINI, 30, "p~master~I1");

    assertTrue(AiProviderCooldown.automaticReviewsPausedUntil(config).isEmpty());
    when(config.getAiFallbackModelRoute()).thenReturn(Optional.empty());
    assertTrue(AiProviderCooldown.automaticReviewsPausedUntil(config).isPresent());
    when(config.getAiFallbackModelRoute())
        .thenReturn(Optional.of(new AiModelRoute(AiProviderType.GEMINI, "gemini-3.1-pro")));
    assertTrue(AiProviderCooldown.automaticReviewsPausedUntil(config).isPresent());
  }

  private static GerritChange change() {
    GerritChange change =
        new GerritChange(
            Project.nameKey("p"),
            BranchNameKey.create(Project.nameKey("p"), "master"),
            Change.key("I1"));
    change.setPatchSetNumber(1);
    return change;
  }
}
