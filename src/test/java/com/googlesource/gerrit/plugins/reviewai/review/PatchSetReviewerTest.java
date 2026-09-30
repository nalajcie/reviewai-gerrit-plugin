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
import static org.junit.Assert.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.inject.util.Providers;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritClient;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritClientReview;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.api.ai.AiResponseContent;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.AiRequestCancellation;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.ChangeSetData;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.review.ConcernStatus;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.review.PendingReviewConcernUpdates;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.review.ReviewConcern;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.review.ReviewConcernLedger;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.review.ReviewerConcerns;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.data.ReviewConcernPublisher;
import com.googlesource.gerrit.plugins.reviewai.errors.exceptions.AiRequestSupersededException;
import com.googlesource.gerrit.plugins.reviewai.interfaces.aibackend.common.client.api.ai.IAiClient;
import com.googlesource.gerrit.plugins.reviewai.listener.AiReviewApplicabilityChecker;
import com.googlesource.gerrit.plugins.reviewai.localization.Localizer;
import java.util.List;
import org.junit.Test;

public class PatchSetReviewerTest {
  @Test
  public void absentAiResponseDoesNotProduceVote() {
    PatchSetReviewer reviewer = reviewer();

    assertNull(reviewer.getReviewScore(change(), null));
  }

  @Test
  public void emptyAiResponseRetainsPositiveNeutralVote() {
    PatchSetReviewer reviewer = reviewer();

    assertEquals(Integer.valueOf(1), reviewer.getReviewScore(change(), new AiResponseContent("")));
  }

  @Test
  public void allDismissedConcernsResetVoteToNeutral() {
    PatchSetReviewer reviewer = reviewer();
    GerritChange change = change();
    AiResponseContent response = new AiResponseContent("");
    ReviewConcern dismissedConcern = new ReviewConcern();
    dismissedConcern.setStatus(ConcernStatus.DISMISSED);
    ReviewerConcerns reviewerConcerns = new ReviewerConcerns();
    reviewerConcerns.setConcerns(List.of(dismissedConcern));
    ReviewConcernLedger ledger = new ReviewConcernLedger();
    ledger.setReviewers(List.of(reviewerConcerns));
    PendingReviewConcernUpdates updates = new PendingReviewConcernUpdates();
    updates.put(change.getFullChangeId(), ledger);
    response.setPendingConcernUpdates(updates);

    assertEquals(Integer.valueOf(0), reviewer.getReviewScore(change, response));
  }

  @Test
  public void oversizedPatchSetProducesWarningWithoutVote() throws Exception {
    Configuration config = mock(Configuration.class);
    when(config.getMaxReviewLines()).thenReturn(1);
    ChangeSetData changeSetData = new ChangeSetData(1);
    PatchSetReviewer reviewer = reviewer(config, changeSetData);

    AiResponseContent response = reviewer.getReviewReply(change(), "first line\nsecond line");

    assertNull(response);
    assertEquals(
        "Too many changes. Please consider splitting into patches smaller than 1 lines for review.",
        changeSetData.getReviewSystemMessage());
    assertNull(reviewer.getReviewScore(change(), response));
  }

  @Test
  public void commentMessageDoesNotSkipAiReviewForEmptyPatchSet() {
    GerritChange change = mock(GerritChange.class);
    when(change.getIsCommentEvent()).thenReturn(true);

    assertFalse(reviewer().shouldSkipAiReviewForEmptyPatchSet(change));
  }

  @Test(expected = AiRequestSupersededException.class)
  public void discardsCompletedAiResponseWhenReviewIsSuperseded() throws Exception {
    Configuration config = mock(Configuration.class);
    when(config.getMaxReviewLines()).thenReturn(10);
    ChangeSetData changeSetData = new ChangeSetData(1);
    AiRequestCancellation cancellation = new AiRequestCancellation();
    changeSetData.setAiRequestCancellation(cancellation);
    GerritChange change = change();
    IAiClient aiClient = mock(IAiClient.class);
    when(aiClient.ask(changeSetData, change, "diff"))
        .thenAnswer(
            ignored -> {
              cancellation.requestSupersession("Superseded by patch set 2");
              return new AiResponseContent("completed response");
            });
    PatchSetReviewer reviewer =
        new PatchSetReviewer(
            mock(GerritClient.class),
            config,
            changeSetData,
            Providers.of(mock(GerritClientReview.class)),
            aiClient,
            mock(Localizer.class),
            mock(PatchSetReviewConversationRecorder.class),
            mock(ReviewConcernPublisher.class),
            mock(ReviewFeedbackLifecycle.class),
            mock(AiReviewApplicabilityChecker.class),
            null,
            null);

    reviewer.getReviewReply(change, "diff");
  }

  private static String wholeFileDiff(String path, int lines, int changedLine) {
    StringBuilder diff = new StringBuilder("diff --git a/" + path + " b/" + path + "\n");
    diff.append("--- a/").append(path).append("\n+++ b/").append(path).append('\n');
    diff.append("@@ -1,").append(lines).append(" +1,").append(lines).append(" @@\n");
    for (int i = 1; i <= lines; i++) {
      diff.append(i == changedLine ? "-old\n+new\n" : " line " + i + "\n");
    }
    return diff.toString();
  }

  @Test
  public void patchLongerThanTheLimitIsShortenedToTheBudgetAndReviewed() throws Exception {
    Configuration config = mock(Configuration.class);
    when(config.getLocaleDefault()).thenReturn(java.util.Locale.ROOT);
    when(config.getMaxReviewLines()).thenReturn(100);
    when(config.getPatchContextBudgetLines()).thenReturn(60);
    when(config.getPatchContextLines()).thenReturn(3);
    when(config.getPatchFullFileMaxBytes()).thenReturn(65536);
    ChangeSetData changeSetData = new ChangeSetData(1);
    changeSetData.setIncrementalPatchSet(wholeFileDiff("src/old.c", 300, 10));
    GerritChange change = change();
    IAiClient aiClient = mock(IAiClient.class);
    org.mockito.ArgumentCaptor<String> sentPatch =
        org.mockito.ArgumentCaptor.forClass(String.class);
    when(aiClient.ask(
            org.mockito.ArgumentMatchers.eq(changeSetData),
            org.mockito.ArgumentMatchers.eq(change),
            sentPatch.capture()))
        .thenReturn(new AiResponseContent("ok"));
    PatchSetReviewer reviewer =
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

    AiResponseContent response =
        reviewer.getReviewReply(change, wholeFileDiff("src/meter.c", 500, 250));

    org.junit.Assert.assertNotNull(response);
    assertNull(changeSetData.getReviewSystemMessage());
    String patch = sentPatch.getValue();
    org.junit.Assert.assertTrue(
        patch.startsWith("NOTE: to fit the review budget, these changed files show only"));
    org.junit.Assert.assertTrue(patch.contains("src/meter.c (25 lines)"));
    org.junit.Assert.assertTrue(patch.contains("@@ -225,51 +225,51 @@"));
    assertEquals(
        java.util.Set.of("src/meter.c", "src/old.c"),
        changeSetData.getPatchContextShortenedFiles());
    org.junit.Assert.assertTrue(changeSetData.getIncrementalPatchSet().split("\n").length <= 60);
    assertEquals(
        "_Sent to the AI: the patch of this change, 1 changed files in 56 patch lines (about"
            + " 110 tokens); changed files up to 64 KB with their whole content, and to fit the"
            + " budget of 60 lines (`patchContextBudgetLines`) 1 file with 25 lines of context._",
        changeSetData
            .getReviewContextSummary()
            .replaceAll("about \\d+ tokens", "about 110 tokens"));
  }

  @Test
  public void patchWithinTheBudgetIsSentAsItIs() throws Exception {
    Configuration config = mock(Configuration.class);
    when(config.getLocaleDefault()).thenReturn(java.util.Locale.ROOT);
    when(config.getMaxReviewLines()).thenReturn(1000);
    when(config.getPatchContextBudgetLines()).thenReturn(600);
    when(config.getPatchContextLines()).thenReturn(3);
    ChangeSetData changeSetData = new ChangeSetData(1);
    changeSetData.setReviewedChangeCount(3);
    java.util.List<String> progress = new java.util.ArrayList<>();
    changeSetData.setReviewProgressListener(progress::add);
    GerritChange change = change();
    IAiClient aiClient = mock(IAiClient.class);
    String diff = wholeFileDiff("src/meter.c", 50, 25);
    when(aiClient.ask(changeSetData, change, diff)).thenReturn(new AiResponseContent("ok"));
    PatchSetReviewer reviewer =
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

    org.junit.Assert.assertNotNull(reviewer.getReviewReply(change, diff));
    assertEquals(java.util.Set.of(), changeSetData.getPatchContextShortenedFiles());
    // the waiting Review Agent panel gets the same line at once
    assertEquals(java.util.List.of(changeSetData.getReviewContextSummary()), progress);
    org.junit.Assert.assertTrue(
        changeSetData
            .getReviewContextSummary()
            .startsWith("_Sent to the AI: the merged patch of 3 changes, 1 changed files in 55"));
    org.junit.Assert.assertTrue(
        changeSetData
            .getReviewContextSummary()
            .endsWith("3 lines of context around each change._"));
  }

  private static PatchSetReviewer reviewer() {
    Configuration config = mock(Configuration.class);
    when(config.isVotingEnabled()).thenReturn(true);
    when(config.getConvertNeutralReviewScoreToPositive()).thenReturn(true);
    return reviewer(config, new ChangeSetData(1));
  }

  private static PatchSetReviewer reviewer(Configuration config, ChangeSetData changeSetData) {
    Localizer localizer = mock(Localizer.class);
    return new PatchSetReviewer(
        mock(GerritClient.class),
        config,
        changeSetData,
        Providers.of(mock(GerritClientReview.class)),
        mock(IAiClient.class),
        localizer,
        mock(PatchSetReviewConversationRecorder.class),
        mock(ReviewConcernPublisher.class),
        mock(ReviewFeedbackLifecycle.class),
        mock(AiReviewApplicabilityChecker.class),
        null,
        null);
  }

  private static GerritChange change() {
    GerritChange change = mock(GerritChange.class);
    when(change.getIsCommentEvent()).thenReturn(false);
    return change;
  }
}
