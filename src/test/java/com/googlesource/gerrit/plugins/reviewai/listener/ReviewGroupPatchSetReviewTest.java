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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.BranchNameKey;
import com.google.gerrit.entities.Change;
import com.google.gerrit.entities.Project;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritClient;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.ChangeSetData;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration.TopicReviewScope;
import com.googlesource.gerrit.plugins.reviewai.review.PatchSetReviewer;
import com.googlesource.gerrit.plugins.reviewai.review.topic.ReviewGroupMember;
import java.util.ArrayList;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

public class ReviewGroupPatchSetReviewTest {
  private final Configuration config = mock(Configuration.class);
  private final PatchSetReviewer reviewer = mock(PatchSetReviewer.class);
  private final GerritClient gerritClient = mock(GerritClient.class);
  private final ReviewGroupResolver resolver = mock(ReviewGroupResolver.class);
  private final AiReviewApplicabilityChecker applicabilityChecker =
      mock(AiReviewApplicabilityChecker.class);
  private final TopicPatchSetReviewCoordinator coordinator = new TopicPatchSetReviewCoordinator();

  private GerritChange superproject;
  private GerritChange coreLibs;
  private List<ReviewGroupMember> group;

  @Before
  public void setUp() {
    superproject = change("superproject", 10, "topic-1");
    coreLibs = change("core-libs", 11, "topic-1");
    group =
        List.of(
            new ReviewGroupMember(superproject, config, true),
            new ReviewGroupMember(coreLibs, config, true));
    when(config.getTopicReviewScope()).thenReturn(TopicReviewScope.SUBMITTED_TOGETHER);
    when(config.getTopicPatchSetWaitMs()).thenReturn(0);
    when(resolver.resolve(config, gerritClient, superproject)).thenReturn(group);
  }

  @Test
  public void reviewsSubmittedTogetherGroupWhenEveryMemberIsApplicable() throws Exception {
    when(resolver.isApplicable(group)).thenReturn(true);

    handler(superproject, new ChangeSetData(1)).processEvent();

    verify(reviewer).reviewGroup(group, true);
    verify(gerritClient).retrievePatchSetInfo(coreLibs);
  }

  @Test
  public void aFailingGroupReviewReportsItsFailureOnTheTriggeringChange() throws Exception {
    when(resolver.isApplicable(group)).thenReturn(true);
    ChangeSetData changeSetData = new ChangeSetData(1);
    // The last member reviewed before the failure was another change, already answered
    changeSetData.setReviewChange(coreLibs);
    changeSetData.markReviewPublished(coreLibs);
    doAnswer(
            invocation -> {
              throw new IllegalStateException("member failed");
            })
        .when(reviewer)
        .reviewGroup(group, true);

    try {
      handler(superproject, changeSetData).processEvent();
      org.junit.Assert.fail("the failure must reach the event task, which reports it");
    } catch (IllegalStateException expected) {
      assertEquals("member failed", expected.getMessage());
    }

    assertEquals(superproject, changeSetData.getReviewChange());
    assertFalse(changeSetData.isReviewPublished());
  }

  @Test
  public void aFailingGroupReviewDoesNotReportOnATriggerThatGotItsReview() throws Exception {
    when(resolver.isApplicable(group)).thenReturn(true);
    ChangeSetData changeSetData = new ChangeSetData(1);
    doAnswer(
            invocation -> {
              changeSetData.markReviewPublished(superproject);
              throw new IllegalStateException("member failed");
            })
        .when(reviewer)
        .reviewGroup(group, true);

    try {
      handler(superproject, changeSetData).processEvent();
      org.junit.Assert.fail("the failure must reach the event task");
    } catch (IllegalStateException expected) {
      // reported by the event task
    }

    assertTrue(changeSetData.isReviewPublished());
  }

  @Test
  public void defersGroupUntilEveryMemberIsApplicable() throws Exception {
    when(resolver.isApplicable(group)).thenReturn(false);

    handler(superproject, new ChangeSetData(1)).processEvent();

    verify(reviewer, never()).reviewGroup(any(), anyBoolean());
    verify(reviewer, never()).review(any(), anyBoolean());
  }

  @Test
  public void reviewsGroupOnlyOncePerSetOfPatchSets() throws Exception {
    when(resolver.isApplicable(group)).thenReturn(true);
    when(resolver.resolve(null, gerritClient, coreLibs)).thenReturn(group);
    when(resolver.resolve(config, gerritClient, coreLibs)).thenReturn(group);

    handler(superproject, deferredReview()).processEvent();
    handler(coreLibs, deferredReview()).processEvent();

    verify(reviewer, times(1)).reviewGroup(group, true);
  }

  @Test
  public void manualTopicReviewBypassesGatingAndDeduplication() throws Exception {
    ChangeSetData changeSetData = new ChangeSetData(1);
    changeSetData.setForcedReview(true);
    changeSetData.setForcedTopicReview(true);

    handler(superproject, changeSetData).processEvent();
    handler(superproject, changeSetData).processEvent();

    verify(resolver, never()).isApplicable(any());
    verify(reviewer, times(2)).reviewGroup(group, true);
  }

  @Test
  public void singleChangeGroupIsReviewedAsNormalChange() throws Exception {
    List<ReviewGroupMember> singleGroup =
        List.of(new ReviewGroupMember(superproject, config, true));
    when(resolver.resolve(config, gerritClient, superproject)).thenReturn(singleGroup);

    handler(superproject, new ChangeSetData(1)).processEvent();

    verify(reviewer).review(superproject, true);
    verify(reviewer, never()).reviewGroup(any(), anyBoolean());
  }

  @Test
  public void topicReviewOfAChangeWithoutRelatedChangesSaysSo() throws Exception {
    when(resolver.resolve(config, gerritClient, superproject))
        .thenReturn(List.of(new ReviewGroupMember(superproject, config, true)));
    when(config.getLocaleDefault()).thenReturn(java.util.Locale.ENGLISH);
    ChangeSetData changeSetData = new ChangeSetData(1);
    changeSetData.setForcedReview(true);
    changeSetData.setForcedTopicReview(true);
    List<String> progress = new ArrayList<>();
    changeSetData.setReviewProgressListener(progress::add);
    List<String> notesDuringReview = new ArrayList<>();
    doAnswer(
            invocation -> {
              notesDuringReview.add(changeSetData.getReviewScopeNote());
              return null;
            })
        .when(reviewer)
        .review(superproject, true);

    handler(superproject, changeSetData).processEvent();

    assertTrue(notesDuringReview.getFirst().startsWith("No related open changes"));
    assertEquals(notesDuringReview, progress);
    assertNull(changeSetData.getReviewScopeNote());
  }

  @Test
  public void coordinatorClaimsReviewGroupOncePerPatchSets() {
    TopicPatchSetReviewCoordinator reviewGroupCoordinator = new TopicPatchSetReviewCoordinator();
    GerritChange newPatchSet = change("core-libs", 11, "topic-1");
    newPatchSet.setPatchSetNumber(2);

    assertTrue(reviewGroupCoordinator.claimReviewGroup(List.of(superproject, coreLibs)));
    assertFalse(reviewGroupCoordinator.claimReviewGroup(List.of(coreLibs, superproject)));
    assertTrue(reviewGroupCoordinator.claimReviewGroup(List.of(superproject, newPatchSet)));
  }

  @Test
  public void coordinatorBatchesReviewGroupEventsByTopicAcrossProjects() throws Exception {
    TopicPatchSetReviewCoordinator reviewGroupCoordinator = new TopicPatchSetReviewCoordinator();

    List<GerritChange> batch = reviewGroupCoordinator.awaitReviewGroupBatch(superproject, 0);

    assertEquals(List.of(superproject), batch);
    assertEquals(List.of(), reviewGroupCoordinator.awaitReviewGroupBatch(superproject, 0));
  }

  @Test
  public void deferredReviewUsesAlreadyReviewedMembersAsContextOnly() throws Exception {
    when(resolver.isApplicable(any())).thenReturn(true);
    when(resolver.isReviewedAtCurrentPatchSet(group.get(1))).thenReturn(true);

    handler(superproject, deferredReview()).processEvent();

    List<ReviewGroupMember> reviewed = capturedGroup();
    assertTrue(reviewed.get(0).reviewable());
    assertFalse(reviewed.get(1).reviewable());
    verify(gerritClient, never()).retrievePatchSetInfo(coreLibs);
  }

  @Test
  public void deferredReviewSkipsGroupWhoseMembersWereAllReviewed() throws Exception {
    when(resolver.isApplicable(any())).thenReturn(true);
    when(resolver.isReviewedAtCurrentPatchSet(any())).thenReturn(true);

    handler(superproject, deferredReview()).processEvent();

    verify(reviewer, never()).reviewGroup(any(), anyBoolean());
    verify(reviewer, never()).review(any(), anyBoolean());
  }

  @Test
  public void deferredReviewOfSingleReviewedChangeIsSkipped() throws Exception {
    when(resolver.resolve(config, gerritClient, superproject))
        .thenReturn(List.of(new ReviewGroupMember(superproject, config, true)));
    when(resolver.isReviewedAtCurrentPatchSet(any())).thenReturn(true);

    handler(superproject, deferredReview()).processEvent();

    verify(reviewer, never()).review(any(), anyBoolean());
  }

  @Test
  public void newPatchSetOfTheTriggeringChangeIsReviewedEvenWithACopiedVote() throws Exception {
    when(resolver.isApplicable(any())).thenReturn(true);
    when(resolver.isReviewedAtCurrentPatchSet(any())).thenReturn(true);

    handler(superproject, new ChangeSetData(1)).processEvent();

    List<ReviewGroupMember> reviewed = capturedGroup();
    assertTrue(reviewed.get(0).reviewable());
    assertFalse(reviewed.get(1).reviewable());
  }

  @Test
  public void memberBeingReviewedByAnotherRunIsContextOnly() throws Exception {
    when(resolver.isApplicable(any())).thenReturn(true);
    coordinator.startPatchSetReviews(List.of(coreLibs));

    handler(superproject, deferredReview()).processEvent();

    assertFalse(capturedGroup().get(1).reviewable());
  }

  @Test
  public void runningReviewIsRegisteredUntilItEnds() throws Exception {
    when(resolver.isApplicable(group)).thenReturn(true);
    List<Boolean> inProgressDuringReview = new ArrayList<>();
    doAnswer(
            invocation -> {
              inProgressDuringReview.add(coordinator.isPatchSetReviewInProgress(coreLibs));
              return null;
            })
        .when(reviewer)
        .reviewGroup(any(), anyBoolean());

    handler(superproject, new ChangeSetData(1)).processEvent();

    assertEquals(List.of(true), inProgressDuringReview);
    assertFalse(coordinator.isPatchSetReviewInProgress(coreLibs));
  }

  @Test
  public void manualTopicReviewIgnoresEarlierReviews() throws Exception {
    when(resolver.isReviewedAtCurrentPatchSet(any())).thenReturn(true);
    ChangeSetData changeSetData = new ChangeSetData(1);
    changeSetData.setForcedReview(true);
    changeSetData.setForcedTopicReview(true);

    handler(superproject, changeSetData).processEvent();

    verify(reviewer).reviewGroup(group, true);
  }

  @Test
  public void coordinatorCountsOverlappingReviewsOfAPatchSet() {
    TopicPatchSetReviewCoordinator reviewCoordinator = new TopicPatchSetReviewCoordinator();
    GerritChange newPatchSet = change("core-libs", 11, "topic-1");
    newPatchSet.setPatchSetNumber(2);

    reviewCoordinator.startPatchSetReviews(List.of(coreLibs));
    reviewCoordinator.startPatchSetReviews(List.of(coreLibs));
    reviewCoordinator.finishPatchSetReviews(List.of(coreLibs));

    assertTrue(reviewCoordinator.isPatchSetReviewInProgress(coreLibs));
    assertFalse(reviewCoordinator.isPatchSetReviewInProgress(newPatchSet));
    reviewCoordinator.finishPatchSetReviews(List.of(coreLibs));
    assertFalse(reviewCoordinator.isPatchSetReviewInProgress(coreLibs));
  }

  @SuppressWarnings("unchecked")
  private List<ReviewGroupMember> capturedGroup() throws Exception {
    ArgumentCaptor<List<ReviewGroupMember>> captor = ArgumentCaptor.forClass(List.class);
    verify(reviewer).reviewGroup(captor.capture(), eq(true));
    return captor.getValue();
  }

  private EventHandlerTypePatchSetReview handler(GerritChange change, ChangeSetData changeSetData) {
    return new EventHandlerTypePatchSetReview(
        config,
        changeSetData,
        change,
        reviewer,
        gerritClient,
        coordinator,
        applicabilityChecker,
        resolver,
        true);
  }

  private static ChangeSetData deferredReview() {
    ChangeSetData changeSetData = new ChangeSetData(1);
    changeSetData.setForcedReview(true);
    changeSetData.setDeferredReview(true);
    return changeSetData;
  }

  private static GerritChange change(String project, int number, String topic) {
    GerritChange change =
        new GerritChange(
            Project.nameKey(project),
            BranchNameKey.create(Project.nameKey(project), "master"),
            Change.key("I" + number));
    change.setChangeNumber(number);
    change.setPatchSetNumber(1);
    change.setPatchSetRevision("revision-" + number);
    change.setTopic(topic);
    return change;
  }
}
