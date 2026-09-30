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

package com.googlesource.gerrit.plugins.reviewai.listener;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gerrit.extensions.client.ChangeKind;
import com.google.gerrit.server.data.AccountAttribute;
import com.google.gerrit.server.data.PatchSetAttribute;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritClient;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.ChangeSetData;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.interfaces.listener.IEventHandlerType.PreprocessResult;
import com.googlesource.gerrit.plugins.reviewai.review.PatchSetReviewer;
import java.util.Locale;
import java.util.Optional;
import org.junit.Before;
import org.junit.Test;

/** Reviews requested with a command run where automatic reviews do not, or say why they cannot. */
public class EventHandlerTypePatchSetReviewManualTest {
  private final Configuration config = mock(Configuration.class);
  private final GerritChange change = mock(GerritChange.class);
  private final PatchSetReviewer reviewer = mock(PatchSetReviewer.class);
  private final GerritClient gerritClient = mock(GerritClient.class);
  private final TopicPatchSetReviewCoordinator coordinator =
      mock(TopicPatchSetReviewCoordinator.class);
  private final AiReviewApplicabilityChecker applicabilityChecker =
      mock(AiReviewApplicabilityChecker.class);
  private final ChangeSetData changeSetData = new ChangeSetData(1);
  private final PatchSetAttribute patchSet = new PatchSetAttribute();

  @Before
  public void setUp() throws Exception {
    patchSet.kind = ChangeKind.REWORK;
    patchSet.author = new AccountAttribute();
    patchSet.author.username = "author";
    when(config.getLocaleDefault()).thenReturn(Locale.ROOT);
    when(config.getAiReviewApplicableIf()).thenReturn("label:Verified>=1");
    when(applicabilityChecker.isApplicable(change, "label:Verified>=1")).thenReturn(true);
    when(change.getPatchSetAttribute()).thenReturn(Optional.of(patchSet));
    when(change.getFullChangeId()).thenReturn("msp~master~I1");
    when(coordinator.awaitBatch(change, 0)).thenReturn(Optional.empty());
  }

  private EventHandlerTypePatchSetReview handler() {
    return new EventHandlerTypePatchSetReview(
        config,
        changeSetData,
        change,
        reviewer,
        gerritClient,
        coordinator,
        applicabilityChecker,
        false);
  }

  private void requestedWithCommand() {
    changeSetData.setForcedReview(true);
  }

  @Test
  public void requestedReviewRunsWhereAutomaticReviewsAreOff() throws Exception {
    when(config.getAiReviewPatchSet()).thenReturn(false);
    requestedWithCommand();

    EventHandlerTypePatchSetReview handler = handler();
    assertEquals(PreprocessResult.OK, handler.preprocessEvent());
    handler.processEvent();

    verify(reviewer).review(change, false);
    assertNull(changeSetData.getReviewSystemMessage());
  }

  @Test
  public void automaticReviewDoesNotRunWhereAutomaticReviewsAreOff() {
    when(config.getAiReviewPatchSet()).thenReturn(false);

    assertEquals(PreprocessResult.EXIT, handler().preprocessEvent());
  }

  @Test
  public void deferredReviewDoesNotRunWhereAutomaticReviewsAreOff() {
    // a deferred review starts from a label vote and is forced, but it is not requested by anybody
    when(config.getAiReviewPatchSet()).thenReturn(false);
    changeSetData.setForcedReview(true);
    changeSetData.setDeferredReview(true);

    assertEquals(PreprocessResult.EXIT, handler().preprocessEvent());
  }

  @Test
  public void requestedReviewRunsOnWorkInProgressChange() throws Exception {
    when(config.getAiReviewPatchSet()).thenReturn(true);
    when(gerritClient.isWorkInProgress(change)).thenReturn(true);
    requestedWithCommand();

    EventHandlerTypePatchSetReview handler = handler();
    assertEquals(PreprocessResult.OK, handler.preprocessEvent());
    handler.processEvent();

    verify(reviewer).review(change, false);
  }

  @Test
  public void automaticReviewSkipsWorkInProgressChangeByDefault() {
    when(config.getAiReviewPatchSet()).thenReturn(true);
    when(gerritClient.isWorkInProgress(change)).thenReturn(true);

    assertEquals(PreprocessResult.EXIT, handler().preprocessEvent());
  }

  @Test
  public void automaticReviewCoversWorkInProgressChangeWhenConfigured() {
    when(config.getAiReviewPatchSet()).thenReturn(true);
    when(config.getAiReviewWorkInProgress()).thenReturn(true);
    when(gerritClient.isWorkInProgress(change)).thenReturn(true);

    assertEquals(PreprocessResult.OK, handler().preprocessEvent());
    verify(gerritClient).retrievePatchSetInfo(change);
  }

  @Test
  public void deferredReviewCoversWorkInProgressChangeWhenConfigured() {
    // Verified+1 on a WIP change starts the deferred review when WIP changes are reviewed
    when(config.getAiReviewPatchSet()).thenReturn(true);
    when(config.getAiReviewWorkInProgress()).thenReturn(true);
    when(gerritClient.isWorkInProgress(change)).thenReturn(true);
    changeSetData.setForcedReview(true);
    changeSetData.setDeferredReview(true);

    assertEquals(PreprocessResult.OK, handler().preprocessEvent());
  }

  @Test
  public void requestedReviewSaysWhyItCannotRun() throws Exception {
    when(config.getAiReviewPatchSet()).thenReturn(true);
    when(gerritClient.isDisabledUser("author")).thenReturn(true);
    requestedWithCommand();

    EventHandlerTypePatchSetReview handler = handler();
    assertEquals(PreprocessResult.OK, handler.preprocessEvent());
    handler.processEvent();

    verify(gerritClient, never()).retrievePatchSetInfo(change);
    verify(reviewer).review(change, false);
    assertTrue(
        changeSetData
            .getReviewSystemMessage()
            .contains("did not review this change: reviews are disabled for the author author"));
    verify(coordinator, never()).awaitBatch(change, 0);
  }

  @Test
  public void mergeCommitIsNotReviewedAutomatically() {
    when(config.getAiReviewPatchSet()).thenReturn(true);
    patchSet.parents = java.util.List.of("p1", "p2");

    assertEquals(PreprocessResult.EXIT, handler().preprocessEvent());
    verify(gerritClient, never()).retrievePatchSetInfo(change);
  }

  @Test
  public void requestedReviewOfMergeCommitSaysWhy() throws Exception {
    when(config.getAiReviewPatchSet()).thenReturn(true);
    patchSet.parents = java.util.List.of("p1", "p2");
    requestedWithCommand();

    EventHandlerTypePatchSetReview handler = handler();
    assertEquals(PreprocessResult.OK, handler.preprocessEvent());
    handler.processEvent();

    assertTrue(changeSetData.getReviewSystemMessage().contains("merge commits are not reviewed"));
    verify(reviewer).review(change, false);
  }

  @Test
  public void automaticReviewOfDisabledAuthorStaysSilent() throws Exception {
    when(config.getAiReviewPatchSet()).thenReturn(true);
    when(gerritClient.isDisabledUser("author")).thenReturn(true);

    assertEquals(PreprocessResult.EXIT, handler().preprocessEvent());
    verify(reviewer, never()).review(eq(change), anyBoolean());
  }
}
