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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.common.reflect.TypeToken;
import com.google.gerrit.entities.BranchNameKey;
import com.google.gerrit.entities.Change;
import com.google.gerrit.extensions.api.GerritApi;
import com.google.gerrit.extensions.api.changes.ChangeApi;
import com.google.gerrit.extensions.api.changes.ChangeApi.CommentsRequest;
import com.google.gerrit.extensions.api.changes.Changes;
import com.google.gerrit.extensions.api.changes.NotifyHandling;
import com.google.gerrit.extensions.api.changes.ReviewInput;
import com.google.gerrit.extensions.api.changes.ReviewResult;
import com.google.gerrit.extensions.api.changes.RevisionApi;
import com.google.gerrit.extensions.client.ListChangesOption;
import com.google.gerrit.extensions.common.ChangeInfo;
import com.google.gerrit.extensions.common.CommentInfo;
import com.google.gerrit.extensions.common.FileInfo;
import com.google.gerrit.extensions.common.RevisionInfo;
import com.google.gerrit.json.OutputFormat;
import com.googlesource.gerrit.plugins.reviewai.TestResourceLoader;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.api.ai.AiResponseContent;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.ChangeSetData;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.ReviewScope;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.review.ConcernStatus;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.review.PendingReviewConcernUpdates;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.review.ReviewBatch;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.review.ReviewConcern;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.review.ReviewConcernLedger;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.review.ReviewerConcerns;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.data.PluginDataHandlerProvider;
import com.googlesource.gerrit.plugins.reviewai.errors.exceptions.GerritReviewException;
import com.googlesource.gerrit.plugins.reviewai.errors.exceptions.StalePatchSetException;
import com.googlesource.gerrit.plugins.reviewai.localization.Localizer;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;

@RunWith(MockitoJUnitRunner.class)
public class GerritClientReviewTest {
  @Mock private Configuration config;
  @Mock private PluginDataHandlerProvider pluginDataHandlerProvider;
  @Mock private Localizer localizer;
  @Mock private GerritApi gerritApi;
  @Mock private Changes changes;
  @Mock private ChangeApi changeApi;
  @Mock private ChangeApi refreshedChangeApi;
  @Mock private RevisionApi revisionApi;
  @Mock private RevisionApi olderRevisionApi;
  @Mock private ReviewResult reviewResult;
  @Mock private CommentsRequest commentsRequest;
  @Mock private CommentsRequest refreshedCommentsRequest;

  private GerritClientReview client;
  private GerritChange change;
  private ChangeSetData changeSetData;

  @Before
  public void setUp() throws Exception {
    change =
        new GerritChange(
            "project", BranchNameKey.create("project", "main"), Change.key("I1234567890"));
    changeSetData = new ChangeSetData(1);
    when(config.getGerritApi()).thenReturn(gerritApi);
    when(gerritApi.changes()).thenReturn(changes);
    when(changes.id("project", "main", "I1234567890")).thenReturn(changeApi, refreshedChangeApi);
    when(changeApi.current()).thenReturn(revisionApi);
    when(revisionApi.review(any(ReviewInput.class))).thenReturn(reviewResult);
    lenient()
        .when(localizer.getText("message.review.concern.resolution"))
        .thenReturn("Resolved by ReviewAI (%s): %s");
    lenient()
        .when(localizer.getText("message.review.concern.resolution.fixed"))
        .thenReturn("the concern is fixed in the current patch set.");
    lenient()
        .when(localizer.getText("message.review.concern.resolution.dismissed"))
        .thenReturn("the concern was dismissed as non-actionable.");
    lenient()
        .when(localizer.getText("message.review.concern.resolution.skipped"))
        .thenReturn("the concern's review scope is disabled.");
    client = new GerritClientReview(config, localizer);
  }

  @Test
  public void successfulReviewReturnsNormally() throws Exception {
    client.setReview(change, List.of(new ReviewBatch("Review comment")), changeSetData);

    verify(revisionApi).review(any(ReviewInput.class));
  }

  @Test
  public void reviewMessageEndsWithTheUsageOfTheReview() throws Exception {
    when(config.getAiReviewUsageInMessage()).thenReturn(true);
    when(localizer.getText("message.review.usage")).thenReturn("usage: %s, %d, %s, %s, $%s");
    changeSetData.getAiUsageSummary().add("gemini-3.8-flash", 23_000, 1_400, 19_000_000L);
    ReviewBatch inlineComment = new ReviewBatch("Inline comment");
    inlineComment.setFilename("src/Example.java");
    inlineComment.setLine(42);

    client.setReview(change, List.of(inlineComment), changeSetData);

    ArgumentCaptor<ReviewInput> reviewInputCaptor = ArgumentCaptor.forClass(ReviewInput.class);
    verify(revisionApi).review(reviewInputCaptor.capture());
    assertTrue(
        reviewInputCaptor
            .getValue()
            .message
            .endsWith("usage: gemini-3.8-flash, 1, 23k, 1.4k, $0.019"));
  }

  @Test
  public void reviewMessageExplainsAReducedGroupReview() throws Exception {
    changeSetData.setReviewScopeNote("Only this change was reviewed.");
    ReviewBatch inlineComment = new ReviewBatch("Inline comment");
    inlineComment.setFilename("src/Example.java");
    inlineComment.setLine(42);

    client.setReview(change, List.of(inlineComment), changeSetData);

    ArgumentCaptor<ReviewInput> reviewInputCaptor = ArgumentCaptor.forClass(ReviewInput.class);
    verify(revisionApi).review(reviewInputCaptor.capture());
    assertTrue(reviewInputCaptor.getValue().message.contains("Only this change was reviewed."));
  }

  @Test
  public void reviewWithoutCommentsSaysWhatWasReviewed() throws Exception {
    stubNoIssuesTexts();
    when(config.getAiReviewCommitMessages()).thenReturn(true);
    change.setPatchSetNumber(11);

    client.setReview(change, List.of(), changeSetData);

    assertTrue(
        capturedMessage()
            .contains("Reviewed the code and the commit message of patch set 11: no new issues."));
  }

  @Test
  public void patchSetReviewWithoutCommentsNamesTheCode() throws Exception {
    stubNoIssuesTexts();
    change.setPatchSetNumber(4);
    changeSetData.setReviewScope(ReviewScope.PATCHSET);

    client.setReview(change, List.of(), changeSetData);

    assertTrue(capturedMessage().contains("Reviewed the code of patch set 4: no new issues."));
  }

  @Test
  public void reviewWithOnlyCommitMessageCommentsSaysTheCodeHadNoIssues() throws Exception {
    stubNoIssuesTexts();
    change.setPatchSetNumber(7);
    ReviewBatch commitMessageComment = new ReviewBatch("Subject is vague");
    commitMessageComment.setFilename("/COMMIT_MSG");
    commitMessageComment.setLine(7);

    client.setReview(change, List.of(commitMessageComment), changeSetData);

    assertTrue(capturedMessage().contains("Reviewed the code of patch set 7: no new issues."));
  }

  @Test
  public void reviewWithCodeCommentsDoesNotClaimTheCodeIsClean() throws Exception {
    stubNoIssuesTexts();
    ReviewBatch codeComment = new ReviewBatch("Off by one");
    codeComment.setFilename("src/Example.java");
    codeComment.setLine(42);
    ReviewBatch commitMessageComment = new ReviewBatch("Subject is vague");
    commitMessageComment.setFilename("/COMMIT_MSG");
    commitMessageComment.setLine(7);

    client.setReview(change, List.of(codeComment, commitMessageComment), changeSetData);

    String message = capturedMessage();
    assertTrue(message == null || !message.contains("no new issues"));
  }

  @Test
  public void chatReplyWithoutContentKeepsTheGenericMessage() throws Exception {
    when(localizer.getText("message.empty.review")).thenReturn("No update to show");
    change.setIsCommentEvent(true);

    client.setReview(change, List.of(), changeSetData);

    assertTrue(capturedMessage().contains("No update to show"));
  }

  @Test
  public void completedReviewVotesTheReviewedLabel() throws Exception {
    when(config.getAiReviewedLabel()).thenReturn("AI-Review");
    when(config.getAiReviewedLabelValue()).thenReturn(1);

    client.setReview(change, List.of(), changeSetData);

    assertEquals(Map.of("AI-Review", (short) 1), capturedInput().labels);
  }

  @Test
  public void requestedReviewOnACommentEventVotesTheReviewedLabel() throws Exception {
    when(config.getAiReviewedLabel()).thenReturn("AI-Review");
    when(config.getAiReviewedLabelValue()).thenReturn(1);
    change.setIsCommentEvent(true);
    changeSetData.setForcedReview(true);

    client.setReview(change, List.of(new ReviewBatch("Review comment")), changeSetData);

    assertEquals(Map.of("AI-Review", (short) 1), capturedInput().labels);
  }

  @Test
  public void chatReplyDoesNotVoteTheReviewedLabel() throws Exception {
    lenient().when(config.getAiReviewedLabel()).thenReturn("AI-Review");
    change.setIsCommentEvent(true);

    client.setReview(change, List.of(new ReviewBatch("Answer")), changeSetData);

    assertNull(capturedInput().labels);
  }

  @Test
  public void failedReviewDoesNotVoteTheReviewedLabel() throws Exception {
    lenient().when(config.getAiReviewedLabel()).thenReturn("AI-Review");
    changeSetData.setReviewSystemMessage("AI request failed");

    client.setReview(change, List.of(), changeSetData);

    assertNull(capturedInput().labels);
  }

  @Test
  public void commitMessageOnlyReviewDoesNotVoteTheReviewedLabel() throws Exception {
    lenient().when(config.getAiReviewedLabel()).thenReturn("AI-Review");
    changeSetData.setReviewScope(ReviewScope.COMMIT_MESSAGE);

    client.setReview(change, List.of(new ReviewBatch("Subject is vague")), changeSetData);

    assertNull(capturedInput().labels);
  }

  @Test
  public void refusedReviewedLabelVoteStillPostsTheReview() throws Exception {
    when(config.getAiReviewedLabel()).thenReturn("AI-Review");
    when(config.getAiReviewedLabelValue()).thenReturn(1);
    List<Map<String, Short>> postedLabels = new ArrayList<>();
    when(revisionApi.review(any(ReviewInput.class)))
        .thenAnswer(
            invocation -> {
              ReviewInput input = invocation.getArgument(0);
              postedLabels.add(input.labels == null ? null : new LinkedHashMap<>(input.labels));
              if (input.labels != null && input.labels.containsKey("AI-Review")) {
                throw new com.google.gerrit.extensions.restapi.AuthException(
                    "Applying label \"AI-Review\": 1 is restricted");
              }
              return reviewResult;
            });

    client.setReview(change, List.of(new ReviewBatch("Review comment")), changeSetData);

    assertEquals(2, postedLabels.size());
    assertEquals(Map.of("AI-Review", (short) 1), postedLabels.get(0));
    assertNull(postedLabels.get(1));
  }

  @Test
  public void noReviewedLabelConfiguredVotesNothing() throws Exception {
    client.setReview(change, List.of(new ReviewBatch("Review comment")), changeSetData);

    assertNull(capturedInput().labels);
  }

  @Test
  public void reviewMessageSaysWhatWasSentToTheAi() throws Exception {
    changeSetData.setReviewContextSummary("_Sent to the AI: the patch of this change._");
    ReviewBatch inlineComment = new ReviewBatch("Inline comment");
    inlineComment.setFilename("src/Example.java");
    inlineComment.setLine(42);

    client.setReview(change, List.of(inlineComment), changeSetData);

    assertTrue(capturedMessage().contains("_Sent to the AI: the patch of this change._"));
  }

  @Test
  public void chatReplyDoesNotRepeatWhatWasSentToTheAi() throws Exception {
    lenient().when(localizer.getText("message.empty.review")).thenReturn("No update to show");
    changeSetData.setReviewContextSummary("_Sent to the AI: the patch of this change._");
    change.setIsCommentEvent(true);

    client.setReview(change, List.of(new ReviewBatch("Answer")), changeSetData);

    String message = capturedMessage();
    assertTrue(message == null || !message.contains("Sent to the AI"));
  }

  private ReviewInput capturedInput() throws Exception {
    ArgumentCaptor<ReviewInput> reviewInputCaptor = ArgumentCaptor.forClass(ReviewInput.class);
    verify(revisionApi).review(reviewInputCaptor.capture());
    return reviewInputCaptor.getValue();
  }

  private void stubNoIssuesTexts() {
    when(localizer.getText("message.review.no.issues"))
        .thenReturn("Reviewed %s of patch set %s: no new issues.");
    lenient()
        .when(localizer.getText("message.review.no.issues.full"))
        .thenReturn("the code and the commit message");
    lenient().when(localizer.getText("message.review.no.issues.code")).thenReturn("the code");
  }

  private String capturedMessage() throws Exception {
    ArgumentCaptor<ReviewInput> reviewInputCaptor = ArgumentCaptor.forClass(ReviewInput.class);
    verify(revisionApi).review(reviewInputCaptor.capture());
    return reviewInputCaptor.getValue().message;
  }

  @Test
  public void reviewMessageHasNoUsageUnlessEnabled() throws Exception {
    changeSetData.getAiUsageSummary().add("gemini-3.8-flash", 23_000, 1_400, 19_000_000L);

    client.setReview(change, List.of(new ReviewBatch("Review comment")), changeSetData);

    ArgumentCaptor<ReviewInput> reviewInputCaptor = ArgumentCaptor.forClass(ReviewInput.class);
    verify(revisionApi).review(reviewInputCaptor.capture());
    String message = reviewInputCaptor.getValue().message;
    assertTrue(message == null || !message.contains("gemini-3.8-flash"));
  }

  @Test
  public void publishesPatchSetAndInlineCommentsAsUnresolved() throws Exception {
    ReviewBatch patchSetComment = new ReviewBatch("Patch set comment");
    ReviewBatch inlineComment = new ReviewBatch("Inline comment");
    inlineComment.setFilename("src/Example.java");
    inlineComment.setLine(42);

    client.setReview(change, List.of(patchSetComment, inlineComment), changeSetData);

    ArgumentCaptor<ReviewInput> reviewInputCaptor = ArgumentCaptor.forClass(ReviewInput.class);
    verify(revisionApi).review(reviewInputCaptor.capture());
    ReviewInput reviewInput = reviewInputCaptor.getValue();
    assertTrue(reviewInput.comments.get("/PATCHSET_LEVEL").getFirst().unresolved);
    assertTrue(reviewInput.comments.get("src/Example.java").getFirst().unresolved);
  }

  @Test
  public void publishesReviewToPinnedRevision() throws Exception {
    change.setPatchSetRevision("revision-3");
    ChangeInfo changeInfo = new ChangeInfo();
    changeInfo.currentRevision = "revision-3";
    when(changeApi.get(ListChangesOption.CURRENT_REVISION)).thenReturn(changeInfo);
    when(changeApi.revision("revision-3")).thenReturn(revisionApi);

    client.setReview(change, List.of(new ReviewBatch("Review comment")), changeSetData);

    verify(changeApi).revision("revision-3");
    verify(revisionApi).review(any(ReviewInput.class));
  }

  @Test
  public void doesNotPublishReviewWhenPinnedRevisionIsStale() throws Exception {
    change.setPatchSetRevision("revision-2");
    ChangeInfo changeInfo = new ChangeInfo();
    changeInfo.currentRevision = "revision-3";
    when(changeApi.get(ListChangesOption.CURRENT_REVISION)).thenReturn(changeInfo);

    try {
      client.setReview(change, List.of(new ReviewBatch("Review comment")), changeSetData);
      fail("Expected stale patch set review");
    } catch (StalePatchSetException e) {
      assertEquals(
          "Patch set review revision revision-2 was superseded by current revision revision-3",
          e.getMessage());
    }
  }

  @Test
  public void reviewResultErrorIsSurfaced() throws Exception {
    reviewResult.error = "submission rejected";

    try {
      client.setReview(change, List.of(new ReviewBatch("Review comment")), changeSetData);
      fail("Expected Gerrit review failure");
    } catch (GerritReviewException e) {
      assertEquals("submission rejected", e.getMessage());
    }
  }

  @Test
  public void returnsPublishedCommentIdsWhenGerritOmitsReviewTag() throws Exception {
    Map<String, List<CommentInfo>> comments = readPublishedComments();
    Map<String, List<CommentInfo>> existingComments = existingComments(comments);
    List<ReviewBatch> batches = new ArrayList<>();
    Map<String, String> expectedCommentIds = new LinkedHashMap<>();
    comments.forEach(
        (filename, filenameComments) ->
            filenameComments.stream()
                .filter(comment -> comment.tag == null)
                .forEach(
                    comment -> {
                      ReviewBatch batch = new ReviewBatch(comment.message);
                      batch.setConcernId("concern-" + comment.id);
                      batch.setId(comment.inReplyTo);
                      batch.setLine(comment.line);
                      if (!batch.getFilename().equals(filename)) {
                        batch.setFilename(filename);
                      }
                      batches.add(batch);
                      expectedCommentIds.put(batch.getConcernId(), comment.id);
                    }));
    when(changeApi.commentsRequest()).thenReturn(commentsRequest);
    when(commentsRequest.get()).thenReturn(existingComments);
    when(refreshedChangeApi.commentsRequest()).thenReturn(refreshedCommentsRequest);
    when(refreshedCommentsRequest.get()).thenReturn(comments);
    when(revisionApi.review(any(ReviewInput.class)))
        .thenAnswer(
            invocation -> {
              ReviewInput input = invocation.getArgument(0);
              assertNotNull(input.tag);
              return reviewResult;
            });

    assertEquals(
        expectedCommentIds,
        client.setReviewAndGetPublishedCommentIds(change, batches, changeSetData, null));
  }

  @Test
  public void publishesMainReviewAndFixedConcernResolutionTogether() throws Exception {
    CommentInfo comment = new CommentInfo();
    comment.id = "ai-concern";
    comment.tag = "reviewai:concerns:review-1";
    comment.line = 42;
    comment.unresolved = true;
    when(changeApi.commentsRequest()).thenReturn(commentsRequest);
    when(commentsRequest.get()).thenReturn(Map.of("src/Example.java", List.of(comment)));
    changeSetData.setReviewRepeatedCommentsMessage("My previous comment still holds");

    client.setReviewAndGetPublishedCommentIds(
        change,
        List.of(new ReviewBatch("Review comment")),
        changeSetData,
        null,
        concernResponse(
            concern("ai-concern", ConcernStatus.FIXED, "The guard now handles the input.")));

    ArgumentCaptor<ReviewInput> reviewInputCaptor = ArgumentCaptor.forClass(ReviewInput.class);
    verify(revisionApi).review(reviewInputCaptor.capture());
    ReviewInput reviewInput = reviewInputCaptor.getValue();
    assertEquals("My previous comment still holds", reviewInput.message);
    assertEquals("Review comment", reviewInput.comments.get("/PATCHSET_LEVEL").getFirst().message);
    ReviewInput.CommentInput resolution = reviewInput.comments.get("src/Example.java").getFirst();
    assertEquals("ai-concern", resolution.inReplyTo);
    assertEquals(Integer.valueOf(42), resolution.line);
    assertFalse(resolution.unresolved);
    assertEquals(
        "Resolved by ReviewAI (FIXED): The guard now handles the input.", resolution.message);
  }

  @Test
  public void resolvesDismissedAndSkippedConcernThreads() throws Exception {
    CommentInfo dismissedComment = openTaggedComment("dismissed-comment");
    CommentInfo skippedComment = openTaggedComment("skipped-comment");
    when(changeApi.commentsRequest()).thenReturn(commentsRequest);
    when(commentsRequest.get())
        .thenReturn(Map.of("src/Example.java", List.of(dismissedComment, skippedComment)));
    changeSetData.setReviewSystemMessage("Main review message");

    client.setReviewAndGetPublishedCommentIds(
        change,
        List.of(),
        changeSetData,
        null,
        concernResponse(
            concern("dismissed-comment", ConcernStatus.DISMISSED, null),
            concern("skipped-comment", ConcernStatus.SKIPPED, null)));

    ArgumentCaptor<ReviewInput> reviewInputCaptor = ArgumentCaptor.forClass(ReviewInput.class);
    verify(revisionApi).review(reviewInputCaptor.capture());
    assertEquals("Main review message", reviewInputCaptor.getValue().message);
    List<ReviewInput.CommentInput> resolutions =
        reviewInputCaptor.getValue().comments.get("src/Example.java");
    assertEquals(2, resolutions.size());
    assertEquals("dismissed-comment", resolutions.get(0).inReplyTo);
    assertEquals(
        "Resolved by ReviewAI (DISMISSED): the concern was dismissed as non-actionable.",
        resolutions.get(0).message);
    assertEquals("skipped-comment", resolutions.get(1).inReplyTo);
    assertEquals(
        "Resolved by ReviewAI (SKIPPED): the concern's review scope is disabled.",
        resolutions.get(1).message);
  }

  @Test
  public void doesNotResolveAnAlreadyResolvedConcernThread() throws Exception {
    CommentInfo root = openTaggedComment("ai-concern");
    root.setUpdated(Instant.parse("2026-08-27T10:00:00Z"));
    CommentInfo resolution = reply("resolution", root.id, false, "2026-08-27T10:01:00Z");
    when(changeApi.commentsRequest()).thenReturn(commentsRequest);
    when(commentsRequest.get()).thenReturn(Map.of("src/Example.java", List.of(root, resolution)));
    changeSetData.setReviewSystemMessage("Main review message");

    client.setReviewAndGetPublishedCommentIds(
        change,
        List.of(),
        changeSetData,
        null,
        concernResponse(
            concern("ai-concern", ConcernStatus.FIXED, "The guard now handles the input.")));

    ArgumentCaptor<ReviewInput> reviewInputCaptor = ArgumentCaptor.forClass(ReviewInput.class);
    verify(revisionApi).review(reviewInputCaptor.capture());
    assertNull(reviewInputCaptor.getValue().comments);
  }

  @Test
  public void resolvesAConcernThreadReopenedAfterResolution() throws Exception {
    CommentInfo root = openTaggedComment("ai-concern");
    root.setUpdated(Instant.parse("2026-08-27T10:00:00Z"));
    CommentInfo resolution = reply("resolution", root.id, false, "2026-08-27T10:01:00Z");
    CommentInfo reopeningReply =
        reply("reopening-reply", resolution.id, true, "2026-08-27T10:02:00Z");
    when(changeApi.commentsRequest()).thenReturn(commentsRequest);
    when(commentsRequest.get())
        .thenReturn(Map.of("src/Example.java", List.of(root, resolution, reopeningReply)));
    changeSetData.setReviewSystemMessage("Main review message");

    client.setReviewAndGetPublishedCommentIds(
        change,
        List.of(),
        changeSetData,
        null,
        concernResponse(
            concern("ai-concern", ConcernStatus.FIXED, "The guard now handles the input.")));

    ArgumentCaptor<ReviewInput> reviewInputCaptor = ArgumentCaptor.forClass(ReviewInput.class);
    verify(revisionApi).review(reviewInputCaptor.capture());
    ReviewInput.CommentInput resolutionComment =
        reviewInputCaptor.getValue().comments.get("src/Example.java").getFirst();
    assertEquals(root.id, resolutionComment.inReplyTo);
    assertFalse(resolutionComment.unresolved);
  }

  @Test
  public void leavesUnboundOrNonRootCommentsUntouched() throws Exception {
    CommentInfo comment = new CommentInfo();
    comment.id = "ai-reply";
    comment.inReplyTo = "human-comment";
    comment.tag = "reviewai:concerns:review-1";
    comment.unresolved = true;
    when(changeApi.commentsRequest()).thenReturn(commentsRequest);
    when(commentsRequest.get()).thenReturn(Map.of("src/Example.java", List.of(comment)));
    changeSetData.setReviewSystemMessage("Main review message");

    client.setReviewAndGetPublishedCommentIds(
        change,
        List.of(),
        changeSetData,
        null,
        concernResponse(
            concern("ai-reply", ConcernStatus.FIXED, "The guard now handles the input.")));

    ArgumentCaptor<ReviewInput> reviewInputCaptor = ArgumentCaptor.forClass(ReviewInput.class);
    verify(revisionApi).review(reviewInputCaptor.capture());
    assertEquals("Main review message", reviewInputCaptor.getValue().message);
    assertNull(reviewInputCaptor.getValue().comments);
  }

  private static CommentInfo openTaggedComment(String commentId) {
    CommentInfo comment = new CommentInfo();
    comment.id = commentId;
    comment.tag = "reviewai:concerns:review-1";
    comment.unresolved = true;
    return comment;
  }

  private static CommentInfo reply(
      String commentId, String inReplyTo, boolean unresolved, String updated) {
    CommentInfo comment = new CommentInfo();
    comment.id = commentId;
    comment.inReplyTo = inReplyTo;
    comment.unresolved = unresolved;
    comment.setUpdated(Instant.parse(updated));
    return comment;
  }

  private static ReviewConcern concern(
      String commentId, ConcernStatus status, String statusReason) {
    ReviewConcern concern = new ReviewConcern();
    concern.setId("concern-" + commentId);
    concern.setStatus(status);
    concern.setStatusReason(statusReason);
    concern.setPreviousCommentId(commentId);
    return concern;
  }

  private static AiResponseContent concernResponse(ReviewConcern... concerns) {
    ReviewerConcerns reviewer = new ReviewerConcerns();
    reviewer.setConcerns(List.of(concerns));
    ReviewConcernLedger ledger = new ReviewConcernLedger();
    ledger.setReviewers(List.of(reviewer));
    PendingReviewConcernUpdates updates = new PendingReviewConcernUpdates();
    updates.put("project~main~I1234567890", ledger);
    AiResponseContent response = new AiResponseContent("");
    response.setPendingConcernUpdates(updates);
    return response;
  }

  private static Map<String, List<CommentInfo>> existingComments(
      Map<String, List<CommentInfo>> comments) {
    Map<String, List<CommentInfo>> existingComments = new LinkedHashMap<>();
    comments.forEach(
        (filename, filenameComments) ->
            filenameComments.stream()
                .filter(comment -> comment.tag != null)
                .findFirst()
                .ifPresent(comment -> existingComments.put(filename, List.of(comment))));
    return existingComments;
  }

  private static Map<String, List<CommentInfo>> readPublishedComments() throws Exception {
    Type commentsType = new TypeToken<Map<String, List<CommentInfo>>>() {}.getType();
    String json =
        Files.readString(
            TestResourceLoader.getTestResourcePath()
                .resolve("__files/gerritPublishedConcernComments.json"));
    return OutputFormat.JSON.newGson().fromJson(json, commentsType);
  }

  @Test
  public void replyToAThreadOfAnOlderPatchSetIsPostedOnThatPatchSet() throws Exception {
    stubRevisionState(13, Map.of("craft/platform.c", List.of(publishedComment("parent-1", 7))));
    when(changeApi.revision(7)).thenReturn(olderRevisionApi);
    when(olderRevisionApi.review(any(ReviewInput.class))).thenReturn(reviewResult);
    ReviewBatch reply = new ReviewBatch("Thanks, the stubs return 0 now.");
    reply.setId("parent-1");
    reply.setFilename("craft/platform.c");
    reply.setLine(1603);

    client.setReview(change, List.of(reply), changeSetData);

    ArgumentCaptor<ReviewInput> captor = ArgumentCaptor.forClass(ReviewInput.class);
    verify(olderRevisionApi).review(captor.capture());
    ReviewInput.CommentInput posted = captor.getValue().comments.get("craft/platform.c").get(0);
    assertEquals("parent-1", posted.inReplyTo);
    assertEquals(Integer.valueOf(1603), posted.line);
    verify(revisionApi, never()).review(any(ReviewInput.class));
  }

  @Test
  public void repliesOnOlderPatchSetsDoNotNotifyAgainAfterTheReview() throws Exception {
    stubRevisionState(13, Map.of("craft/platform.c", List.of(publishedComment("parent-1", 7))));
    when(changeApi.revision(7)).thenReturn(olderRevisionApi);
    when(olderRevisionApi.review(any(ReviewInput.class))).thenReturn(reviewResult);
    ReviewBatch reply = new ReviewBatch("Fixed, thanks.");
    reply.setId("parent-1");
    reply.setFilename("craft/platform.c");
    reply.setLine(1603);
    ReviewBatch newComment = new ReviewBatch("Off by one");
    newComment.setFilename("src/a.c");
    newComment.setLine(3);

    client.setReview(change, List.of(reply, newComment), changeSetData);

    ArgumentCaptor<ReviewInput> current = ArgumentCaptor.forClass(ReviewInput.class);
    verify(revisionApi).review(current.capture());
    assertEquals(List.of("src/a.c"), List.copyOf(current.getValue().comments.keySet()));
    ArgumentCaptor<ReviewInput> older = ArgumentCaptor.forClass(ReviewInput.class);
    verify(olderRevisionApi).review(older.capture());
    assertEquals(NotifyHandling.NONE, older.getValue().notify);
  }

  @Test
  public void commentOnAFileTheRevisionLacksIsPostedAtPatchSetLevel() throws Exception {
    stubRevisionState(13, Map.of());
    ReviewBatch comment = new ReviewBatch("Stub returns -1");
    comment.setFilename("craft/platform.c");
    comment.setLine(1603);

    client.setReview(change, List.of(comment), changeSetData);

    ArgumentCaptor<ReviewInput> captor = ArgumentCaptor.forClass(ReviewInput.class);
    verify(revisionApi).review(captor.capture());
    assertFalse(captor.getValue().comments.containsKey("craft/platform.c"));
    ReviewInput.CommentInput moved = captor.getValue().comments.get("/PATCHSET_LEVEL").get(0);
    assertNull(moved.line);
    assertEquals("On `craft/platform.c` line 1603:\n\nStub returns -1", moved.message);
  }

  private void stubRevisionState(int currentPatchSet, Map<String, List<CommentInfo>> published)
      throws Exception {
    ChangeInfo info = new ChangeInfo();
    info.currentRevision = "current-sha";
    info.revisions = Map.of("current-sha", new RevisionInfo("refs/changes/x", currentPatchSet));
    when(changeApi.get(ListChangesOption.CURRENT_REVISION)).thenReturn(info);
    lenient().when(changeApi.commentsRequest()).thenReturn(commentsRequest);
    lenient().when(commentsRequest.get()).thenReturn(published);
    when(revisionApi.files())
        .thenReturn(Map.of("/COMMIT_MSG", new FileInfo(), "src/a.c", new FileInfo()));
  }

  private static CommentInfo publishedComment(String id, int patchSet) {
    CommentInfo comment = new CommentInfo();
    comment.id = id;
    comment.patchSet = patchSet;
    return comment;
  }
}
