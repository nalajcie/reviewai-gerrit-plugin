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
package com.googlesource.gerrit.plugins.reviewai.listener;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gerrit.extensions.api.changes.ReviewInput;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.langchain.provider.openai.OpenAiLangChainReviewTestBase;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

public class EventHandlerTaskPermissionTest extends OpenAiLangChainReviewTestBase {

  @Test
  public void aDeniedMentionGetsAReplyAboutThePermission() throws Exception {
    when(aiReviewPermission.canAiReview(any(GerritChange.class), any())).thenReturn(false);
    eventComment = "Patch Set 1:\n\n@" + GERRIT_AI_USERNAME + " /review";

    assertEquals(
        EventHandlerTask.Result.NOT_SUPPORTED,
        handleEventBasedOnType(EventHandlerTask.SupportedEvents.COMMENT_ADDED));

    ArgumentCaptor<ReviewInput> input = ArgumentCaptor.forClass(ReviewInput.class);
    verify(revisionApiMock).review(input.capture());
    assertTrue(
        input
            .getValue()
            .message
            .contains("@" + GERRIT_USER_USERNAME + ", you do not have the AI Review permission"));
  }

  @Test
  public void aDeniedCommentNotAddressedToTheAiStaysSilent() throws Exception {
    when(aiReviewPermission.canAiReview(any(GerritChange.class), any())).thenReturn(false);
    eventComment = "Patch Set 1: Code-Review+1";
    when(commentsRequestMock.get()).thenReturn(java.util.Map.of());
    when(changeApiMock.commentsRequest()).thenReturn(commentsRequestMock);

    assertEquals(
        EventHandlerTask.Result.NOT_SUPPORTED,
        handleEventBasedOnType(EventHandlerTask.SupportedEvents.COMMENT_ADDED));

    verify(revisionApiMock, never()).review(any());
  }

  @Test
  public void theAiUsersOwnCommentsSkipThePermissionCheck() throws Exception {
    eventAccountId = GERRIT_AI_ACCOUNT_ID;
    eventAccountUsername = GERRIT_AI_USERNAME;
    eventComment = "Patch Set 1:\n\nReviewAI reviewed the code.";

    assertEquals(
        EventHandlerTask.Result.NOT_SUPPORTED,
        handleEventBasedOnType(EventHandlerTask.SupportedEvents.COMMENT_ADDED));

    verify(aiReviewPermission, never()).canAiReview(any(GerritChange.class), any());
  }
}
