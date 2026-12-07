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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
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
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.data.ReviewConcernPublisher;
import com.googlesource.gerrit.plugins.reviewai.interfaces.aibackend.common.client.api.ai.IAiClient;
import com.googlesource.gerrit.plugins.reviewai.listener.AiReviewApplicabilityChecker;
import com.googlesource.gerrit.plugins.reviewai.localization.Localizer;
import com.googlesource.gerrit.plugins.reviewai.settings.AiProviderType;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Locale;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class AiProviderCooldownTest {
  private static final Instant NOW = Instant.parse("2026-12-07T10:00:00Z");
  private static final String SPENDING_CAP =
      "429 RESOURCE_EXHAUSTED: Your project has exceeded its monthly spending cap.";

  @Before
  public void setUp() {
    AiProviderCooldown.reset(Clock.fixed(NOW, ZoneOffset.UTC));
    AutomaticReviewFailures.reset();
  }

  @After
  public void tearDown() {
    AiProviderCooldown.reset(Clock.systemUTC());
    AutomaticReviewFailures.reset();
  }

  @Test
  public void pausesTheProviderForTheConfiguredMinutes() {
    AiProviderCooldown.start(AiProviderType.GEMINI, 30, "p~master~I1");

    assertEquals(
        NOW.plus(Duration.ofMinutes(30)),
        AiProviderCooldown.pausedUntil(AiProviderType.GEMINI).orElseThrow());
    assertTrue(AiProviderCooldown.pausedUntil(AiProviderType.ANTHROPIC).isEmpty());
  }

  @Test
  public void thePauseEndsWhenItExpires() {
    AiProviderCooldown.start(AiProviderType.GEMINI, 30, "p~master~I1");
    AiProviderCooldown.reset(Clock.fixed(NOW.plus(Duration.ofMinutes(31)), ZoneOffset.UTC));

    assertTrue(AiProviderCooldown.pausedUntil(AiProviderType.GEMINI).isEmpty());
  }

  @Test
  public void zeroMinutesPauseNothingAndClearEndsThePause() {
    AiProviderCooldown.start(AiProviderType.GEMINI, 0, "p~master~I1");
    assertTrue(AiProviderCooldown.pausedUntil(AiProviderType.GEMINI).isEmpty());

    AiProviderCooldown.start(AiProviderType.GEMINI, 30, "p~master~I1");
    AiProviderCooldown.clear(AiProviderType.GEMINI);
    assertTrue(AiProviderCooldown.pausedUntil(AiProviderType.GEMINI).isEmpty());
  }

  @Test
  public void aSpendingLimitFailurePausesTheProviderAndAnAnswerResumesIt() throws Exception {
    Configuration config = config();
    ChangeSetData changeSetData = new ChangeSetData(1);
    IAiClient aiClient = mock(IAiClient.class);
    RuntimeException failure = new RuntimeException(SPENDING_CAP);
    when(aiClient.ask(any(), any(), anyString()))
        .thenThrow(failure)
        .thenReturn(new AiResponseContent("ok"));
    PatchSetReviewer reviewer = reviewer(config, changeSetData, aiClient);

    assertSame(
        failure,
        assertThrows(
            RuntimeException.class, () -> reviewer.requestReviewReply(change(1), "diff", "diff")));
    assertTrue(AiProviderCooldown.pausedUntil(AiProviderType.GEMINI).isPresent());

    assertNotNull(reviewer.requestReviewReply(change(1), "diff", "diff"));
    assertTrue(AiProviderCooldown.pausedUntil(AiProviderType.GEMINI).isEmpty());
  }

  @Test
  public void anOverloadDoesNotPauseTheProvider() throws Exception {
    IAiClient aiClient = mock(IAiClient.class);
    when(aiClient.ask(any(), any(), anyString()))
        .thenThrow(new dev.langchain4j.exception.InternalServerException("503 UNAVAILABLE"));
    PatchSetReviewer reviewer = reviewer(config(), new ChangeSetData(1), aiClient);

    assertThrows(Exception.class, () -> reviewer.requestReviewReply(change(1), "diff", "diff"));
    assertTrue(AiProviderCooldown.pausedUntil(AiProviderType.GEMINI).isEmpty());
  }

  @Test
  public void aFailedAutomaticReviewIsReportedOncePerPatchSet() {
    ChangeSetData changeSetData = new ChangeSetData(1);
    PatchSetReviewer reviewer = reviewer(config(), changeSetData, mock(IAiClient.class));
    RuntimeException failure = new RuntimeException(SPENDING_CAP);

    reviewer.setReviewFailureMessage(change(3), failure, false);
    assertTrue(changeSetData.getReviewSystemMessage().contains("spending limit"));

    changeSetData.setReviewSystemMessage(null);
    reviewer.setReviewFailureMessage(change(3), failure, false);
    assertNull(changeSetData.getReviewSystemMessage());

    reviewer.setReviewFailureMessage(change(4), failure, false);
    assertTrue(changeSetData.getReviewSystemMessage().contains("spending limit"));
  }

  @Test
  public void aFailedRequestedReviewIsAlwaysReported() {
    ChangeSetData changeSetData = new ChangeSetData(1);
    changeSetData.setForcedReview(true);
    PatchSetReviewer reviewer = reviewer(config(), changeSetData, mock(IAiClient.class));
    RuntimeException failure = new RuntimeException(SPENDING_CAP);

    reviewer.setReviewFailureMessage(change(3), failure, false);
    changeSetData.setReviewSystemMessage(null);
    reviewer.setReviewFailureMessage(change(3), failure, false);

    assertTrue(changeSetData.getReviewSystemMessage().contains("spending limit"));
  }

  @Test
  public void deferredReviewsAreAutomaticAndRepliesAreNot() {
    ChangeSetData changeSetData = new ChangeSetData(1);
    PatchSetReviewer reviewer = reviewer(config(), changeSetData, mock(IAiClient.class));
    GerritChange reply = change(1);
    reply.setIsCommentEvent(true);

    assertTrue(reviewer.isAutomaticReview(change(1)));
    assertFalse(reviewer.isAutomaticReview(reply));
    changeSetData.setForcedReview(true);
    assertFalse(reviewer.isAutomaticReview(change(1)));
    changeSetData.setDeferredReview(true);
    assertTrue(reviewer.isAutomaticReview(change(1)));
  }

  private static Configuration config() {
    Configuration config = mock(Configuration.class);
    when(config.getLocaleDefault()).thenReturn(Locale.ROOT);
    when(config.getMaxReviewLines()).thenReturn(1000);
    when(config.getAiProviderType()).thenReturn(AiProviderType.GEMINI);
    when(config.getSelectedAiModelRoute())
        .thenReturn(
            new com.googlesource.gerrit.plugins.reviewai.config.AiModelRoute(
                AiProviderType.GEMINI, "gemini-3.8-flash"));
    when(config.getAiSpendingLimitCooldownMinutes()).thenReturn(30);
    return config;
  }

  private static GerritChange change(int patchSet) {
    GerritChange change =
        new GerritChange(
            Project.nameKey("p"),
            BranchNameKey.create(Project.nameKey("p"), "master"),
            Change.key("I1"));
    change.setPatchSetNumber(patchSet);
    return change;
  }

  private static PatchSetReviewer reviewer(
      Configuration config, ChangeSetData changeSetData, IAiClient aiClient) {
    return new PatchSetReviewer(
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
}
