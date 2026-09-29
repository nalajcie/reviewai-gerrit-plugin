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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.tomakehurst.wiremock.client.WireMock;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.AiRequestPreview;
import com.googlesource.gerrit.plugins.reviewai.aibackend.langchain.provider.openai.OpenAiLangChainReviewTestBase;
import com.googlesource.gerrit.plugins.reviewai.data.ReviewFeedbackStore;
import com.googlesource.gerrit.plugins.reviewai.listener.ReviewGroupResolver;
import java.util.List;
import org.junit.Test;

public class ReviewContextPreviewTest extends OpenAiLangChainReviewTestBase {
  private static final String DIRECTIVE = "Every TODO must say what is deferred.";
  private static final String COMMIT_MESSAGE_DIRECTIVE = "A task trailer is required.";

  @Override
  protected void initGlobalAndProjectConfig() {
    super.initGlobalAndProjectConfig();
    when(globalConfig.getStringList("directive")).thenReturn(new String[] {DIRECTIVE});
    when(globalConfig.getStringList("commitMessageDirective"))
        .thenReturn(new String[] {COMMIT_MESSAGE_DIRECTIVE});
    when(globalConfig.getString(eq("codeContextPolicy"), anyString())).thenReturn("ON_DEMAND");
    when(globalConfig.getString(eq("agentSpecializationLevel"), any())).thenReturn("SCOPED_AGENTS");
  }

  @Test
  public void recordsTheCodeAgentRequestWithoutCallingTheAiOrPublishing() throws Exception {
    ReviewContextPreview.Result result =
        preview().preview(ReviewContextPreview.Agent.CODE, false, false);

    assertEquals(1, result.requests().size());
    AiRequestPreview.Request request = result.requests().getFirst();
    assertEquals("REVIEW_CODE", request.stage());
    assertTrue(request.systemInstructions().contains(DIRECTIVE));
    assertFalse(request.systemInstructions().contains(COMMIT_MESSAGE_DIRECTIVE));
    AiRequestPreview.Message last = request.messages().getLast();
    assertEquals("user", last.role());
    assertTrue(last.text().contains("module_name.rsplit('.', 2)"));
    assertEquals(
        List.of("tree", "get_content", "grep"),
        request.tools().stream().map(AiRequestPreview.Tool::name).toList());
    assertTrue(request.tools().get(2).description().startsWith("Scope: ONLY the files changed"));
    assertTrue(request.tools().get(1).parameters().contains("file_path"));

    WireMock.verify(0, WireMock.postRequestedFor(WireMock.anyUrl()));
    verify(revisionApiMock, never()).review(any());
  }

  @Test
  public void recordsTheCommitMessageAgentWithItsDirectives() throws Exception {
    ReviewContextPreview.Result result =
        preview().preview(ReviewContextPreview.Agent.COMMIT_MESSAGE, false, false);

    assertEquals(1, result.requests().size());
    AiRequestPreview.Request request = result.requests().getFirst();
    assertEquals("REVIEW_COMMIT_MESSAGE", request.stage());
    assertTrue(request.systemInstructions().contains(COMMIT_MESSAGE_DIRECTIVE));
    assertTrue(request.systemInstructions().contains(DIRECTIVE));
    verify(revisionApiMock, never()).review(any());
  }

  @Test
  public void allAgentsRecordBothScopedRequests() throws Exception {
    ReviewContextPreview.Result result =
        preview().preview(ReviewContextPreview.Agent.ALL, false, false);

    assertEquals(
        List.of("REVIEW_CODE", "REVIEW_COMMIT_MESSAGE"),
        result.requests().stream().map(AiRequestPreview.Request::stage).sorted().toList());
    verify(revisionApiMock, never()).review(any());
  }

  @Test
  public void leavesPendingReviewFeedbackUnclaimed() throws Exception {
    GerritChange change = change();
    reviewFeedbackPublisher.enqueueFeedback(
        change, List.of(new ReviewFeedbackStore.FeedbackRequest("comment-1", 7)));

    preview(change).preview(ReviewContextPreview.Agent.CODE, false, false);

    assertEquals(
        List.of("comment-1"), List.copyOf(reviewFeedbackPublisher.listPending(change).keySet()));
    assertEquals(List.of("comment-1"), changeSetData.getPendingReviewFeedbackCommentIds());
  }

  @Test
  public void aReviewThatWouldNotRunSendsNoRequest() throws Exception {
    changeSetData.setReviewSystemMessage("Too many changes.");

    ReviewContextPreview.Result result =
        preview().preview(ReviewContextPreview.Agent.CODE, false, false);

    assertTrue(result.requests().isEmpty());
    assertTrue(result.notes().contains("No AI request would be sent."));
  }

  @Test
  public void previewWithoutARequestPreviewIsRefused() {
    changeSetData.setRequestPreview(null);
    try {
      patchSetReviewer.preview(change());
    } catch (Exception e) {
      assertTrue(e instanceof IllegalStateException);
      return;
    }
    throw new AssertionError("preview() must refuse to run without a request preview");
  }

  @Test
  public void theRequestPreviewIsSharedByChangeSetDataCopies() {
    AiRequestPreview preview = new AiRequestPreview(false);
    changeSetData.setRequestPreview(preview);
    assertEquals(preview, changeSetData.copy().getRequestPreview());
    changeSetData.setRequestPreview(null);
    assertNull(changeSetData.copy().getRequestPreview());
  }

  private ReviewContextPreview preview() {
    return preview(change());
  }

  private ReviewContextPreview preview(GerritChange change) {
    return new ReviewContextPreview(
        config,
        change,
        gerritClient,
        changeSetData,
        patchSetReviewer,
        mock(ReviewGroupResolver.class),
        aiReviewApplicabilityChecker);
  }

  private GerritChange change() {
    GerritChange change = getGerritChange();
    change.setChangeNumber(1);
    change.setPatchSetNumber(1);
    return change;
  }
}
