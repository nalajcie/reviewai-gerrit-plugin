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
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.BranchNameKey;
import com.google.gerrit.entities.Change;
import com.google.gerrit.entities.Project;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritClient;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.api.ai.AiResponseContent;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.AiRequestPreview;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.ChangeSetData;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.CommentData;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.GerritClientData;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.interfaces.aibackend.common.client.api.gerrit.IGerritClientPatchSet;
import com.googlesource.gerrit.plugins.reviewai.localization.Localizer;
import com.googlesource.gerrit.plugins.reviewai.review.topic.ReviewGroupMember;
import com.googlesource.gerrit.plugins.reviewai.review.topic.TopicPatchSetReviewMerger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

public class ReviewGroupReviewerTest {
  private static final String SUPERPROJECT_PATCH =
      String.join(
          "\n",
          "diff --git a/core-libs b/core-libs",
          "submodule core-libs: revision-old -> revision-11",
          "");
  private static final String CORE_LIBS_PATCH =
      String.join(
          "\n",
          "diff --git a/src/span.h b/src/span.h",
          "--- a/src/span.h",
          "+++ b/src/span.h",
          "@@ -1 +1 @@",
          "-old",
          "+new",
          "");

  private final Configuration config = mock(Configuration.class);
  private final GerritClient gerritClient = mock(GerritClient.class);
  private final PatchSetReviewer patchSetReviewer = mock(PatchSetReviewer.class);
  private final ChangeSetData changeSetData = new ChangeSetData(1);
  private final Localizer localizer = mock(Localizer.class);
  private final AiResponseContent reply = new AiResponseContent("");

  private GerritChange superproject;
  private GerritChange coreLibs;
  private GerritChange prime;
  private TopicPatchSetReviewer reviewer;

  @Before
  public void setUp() throws Exception {
    superproject = change("superproject", 10, "Update submodules");
    coreLibs = change("core-libs", 11, "Add span helpers");
    prime = change("PRIME", 12, "Use span helpers");
    GerritClientData clientData = mock(GerritClientData.class);
    when(clientData.getCommentProperties()).thenReturn(List.of());
    when(clientData.getGerritClientPatchSet()).thenReturn(mock(IGerritClientPatchSet.class));
    when(clientData.getCommentData()).thenReturn(mock(CommentData.class));
    when(localizer.getText(anyString())).thenReturn("localized");
    when(gerritClient.getClientData(any())).thenReturn(clientData);
    when(gerritClient.getPatchSet(superproject)).thenReturn(SUPERPROJECT_PATCH);
    when(gerritClient.getPatchSet(coreLibs)).thenReturn(CORE_LIBS_PATCH);
    when(gerritClient.getPatchSet(prime)).thenReturn(CORE_LIBS_PATCH.replace("span.h", "main.c"));
    when(config.getMaxReviewLines()).thenReturn(1000);
    reply.setReplies(List.of());
    when(patchSetReviewer.getReviewReply(any(), anyString(), anyString())).thenReturn(reply);
    // a published group review asks through requestReviewReply (cooldown and fallback handling)
    when(patchSetReviewer.requestReviewReply(any(), anyString(), anyString()))
        .thenAnswer(
            invocation ->
                patchSetReviewer.getReviewReply(
                    invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2)));
    when(patchSetReviewer.getReviewScores(reply)).thenReturn(List.of());
    reviewer =
        new TopicPatchSetReviewer(config, gerritClient, changeSetData, localizer, patchSetReviewer);
  }

  @Test
  public void mergesMembersWithProjectPrefixesAndPublishesOnlyToReviewableMembers()
      throws Exception {
    List<Map<String, GerritChange>> toolPrefixes = new ArrayList<>();
    doAnswer(
            invocation -> {
              toolPrefixes.add(changeSetData.getReviewGroupChangesByPrefix());
              return reply;
            })
        .when(patchSetReviewer)
        .getReviewReply(any(), anyString(), anyString());

    reviewer.reviewGroup(members(), false);

    ArgumentCaptor<String> mergedPatch = ArgumentCaptor.forClass(String.class);
    InOrder order = inOrder(gerritClient, patchSetReviewer);
    order.verify(gerritClient).getPatchSet(coreLibs);
    order.verify(gerritClient).retrievePatchSetInfo(superproject);
    order
        .verify(patchSetReviewer)
        .getReviewReply(eq(superproject), mergedPatch.capture(), anyString());
    String patch = mergedPatch.getValue();
    assertTrue(patch.contains("ReviewAI review group members:"));
    assertTrue(
        patch.contains(
            "- reviewai-topic-change-1/core-libs/: change 11 in project core-libs, branch master:"
                + " \"Add span helpers\""));
    assertTrue(
        patch.contains(
            "change 12 in project PRIME, branch master: \"Use span helpers\" (context only"));
    assertTrue(patch.contains("diff --git a/reviewai-topic-change-1/core-libs/src/span.h"));
    // An automatic review lists the files of a context-only member instead of its diff.
    assertFalse(patch.contains("diff --git a/reviewai-topic-change-2/PRIME/src/main.c"));
    assertTrue(patch.contains(TopicPatchSetReviewMerger.CONTEXT_ONLY_MARKER));
    assertTrue(patch.contains("* reviewai-topic-change-2/PRIME/src/main.c (+"));
    assertTrue(
        patch.contains(
            "submodule core-libs: revision-old -> revision-11 (= change 11 in core-libs)"));
    assertEquals(
        List.of(
            "reviewai-topic-change-0/superproject/",
            "reviewai-topic-change-1/core-libs/",
            "reviewai-topic-change-2/PRIME/"),
        new ArrayList<>(toolPrefixes.getFirst().keySet()));
    verify(patchSetReviewer)
        .publishTopicReviewPart(
            reply, superproject, "reviewai-topic-change-0/superproject/", List.of());
    verify(patchSetReviewer)
        .publishTopicReviewPart(reply, coreLibs, "reviewai-topic-change-1/core-libs/", List.of());
    verify(patchSetReviewer, never()).publishTopicReviewPart(any(), eq(prime), any(), any());
    assertEquals(Map.of(), changeSetData.getReviewGroupChangesByPrefix());
  }

  @Test
  public void aMergeCommitMemberIsListedWithoutItsPatchAndGetsNoReview() throws Exception {
    coreLibs.setParents(List.of("parent-1", "parent-2"));
    changeSetData.setForcedReview(true);

    reviewer.reviewGroup(members(), false);

    verify(gerritClient, never()).getPatchSet(coreLibs);
    ArgumentCaptor<String> mergedPatch = ArgumentCaptor.forClass(String.class);
    verify(patchSetReviewer).getReviewReply(eq(superproject), mergedPatch.capture(), anyString());
    String patch = mergedPatch.getValue();
    assertTrue(
        patch.contains(
            "change 11 in project core-libs, branch master: \"Add span helpers\""
                + " (merge commit, context only"));
    assertFalse(patch.contains("src/span.h"));
    verify(patchSetReviewer, never()).publishTopicReviewPart(any(), eq(coreLibs), any(), any());
    verify(patchSetReviewer)
        .publishTopicReviewPart(
            eq(reply), eq(superproject), eq("reviewai-topic-change-0/superproject/"), any());
  }

  @Test
  public void aMemberWhosePatchCannotBeReadIsListedAsContextOnly() throws Exception {
    when(gerritClient.getPatchSet(coreLibs))
        .thenThrow(new ArrayIndexOutOfBoundsException("Index 2 out of bounds for length 2"));
    changeSetData.setForcedReview(true);

    reviewer.reviewGroup(members(), false);

    ArgumentCaptor<String> mergedPatch = ArgumentCaptor.forClass(String.class);
    verify(patchSetReviewer).getReviewReply(eq(superproject), mergedPatch.capture(), anyString());
    assertTrue(
        mergedPatch
            .getValue()
            .contains(
                "change 11 in project core-libs, branch master: \"Add"
                    + " span helpers\" (context only"));
    verify(patchSetReviewer, never()).publishTopicReviewPart(any(), eq(coreLibs), any(), any());
    verify(patchSetReviewer).publishTopicReviewPart(eq(reply), eq(superproject), any(), any());
  }

  @Test
  public void aTriggeringChangeWhosePatchCannotBeReadFailsTheReview() throws Exception {
    when(gerritClient.getPatchSet(superproject)).thenThrow(new IllegalStateException("broken"));

    try {
      reviewer.reviewGroup(members(), false);
      org.junit.Assert.fail("the failure of the triggering change must be reported");
    } catch (IllegalStateException expected) {
      assertEquals("broken", expected.getMessage());
    }
    verify(patchSetReviewer, never()).getReviewReply(any(), anyString(), anyString());
  }

  @Test
  public void aRequestedGroupReviewSendsContextOnlyMembersInFull() throws Exception {
    changeSetData.setForcedReview(true);

    reviewer.reviewGroup(members(), false);

    ArgumentCaptor<String> mergedPatch = ArgumentCaptor.forClass(String.class);
    verify(patchSetReviewer).getReviewReply(eq(superproject), mergedPatch.capture(), anyString());
    assertTrue(
        mergedPatch.getValue().contains("diff --git a/reviewai-topic-change-2/PRIME/src/main.c"));
    assertFalse(mergedPatch.getValue().contains(TopicPatchSetReviewMerger.CONTEXT_ONLY_MARKER));
  }

  @Test
  public void anErrorOfOneMemberIsNotPublishedOnTheNext() throws Exception {
    when(config.getMaxReviewLines()).thenReturn(1);
    when(localizer.getText("message.review.group.over.limit"))
        .thenReturn("One by one: %d changes, %d lines, limit %d");
    List<String> messagesAtStart = new ArrayList<>();
    doAnswer(
            invocation -> {
              messagesAtStart.add(changeSetData.getReviewSystemMessage());
              changeSetData.setReviewSystemMessage("ReviewAI **ERROR**: unreadable answer");
              return null;
            })
        .when(patchSetReviewer)
        .review(any(), eq(false));

    reviewer.reviewGroup(members(), false);

    assertEquals(2, messagesAtStart.size());
    assertNull(messagesAtStart.get(1));
  }

  @Test
  public void reviewsEachReviewableMemberOnItsOwnWhenGroupIsTooLarge() throws Exception {
    when(config.getMaxReviewLines()).thenReturn(1);
    when(localizer.getText("message.review.group.over.limit"))
        .thenReturn("One by one: %d changes, %d lines, limit %d");
    Map<GerritChange, String> headers = new java.util.LinkedHashMap<>();
    List<String> scopeNotes = new ArrayList<>();
    List<String> progress = new ArrayList<>();
    changeSetData.setReviewProgressListener(progress::add);
    doAnswer(
            invocation -> {
              headers.put(invocation.getArgument(0), changeSetData.getReviewGroupHeader());
              scopeNotes.add(changeSetData.getReviewScopeNote());
              return null;
            })
        .when(patchSetReviewer)
        .review(any(), eq(false));

    reviewer.reviewGroup(members(), false);

    InOrder order = inOrder(gerritClient, patchSetReviewer);
    order.verify(gerritClient).getPatchSet(coreLibs);
    order.verify(gerritClient).retrievePatchSetInfo(superproject);
    order.verify(patchSetReviewer).review(superproject, false);
    order.verify(gerritClient).retrievePatchSetInfo(coreLibs);
    order.verify(patchSetReviewer).review(coreLibs, false);
    // the context-only member gets no review of its own
    verify(patchSetReviewer, never()).review(eq(prime), anyBoolean());
    verify(patchSetReviewer, never()).getReviewReply(any(), anyString(), anyString());
    verify(patchSetReviewer, never()).publishTopicReviewPart(any(), any(), any(), any());
    assertEquals(List.of(superproject, coreLibs), new ArrayList<>(headers.keySet()));
    assertTrue(headers.get(superproject).contains("ReviewAI review group members:"));
    assertTrue(headers.get(superproject).contains("Only the patch of change 10 is included below"));
    assertTrue(headers.get(coreLibs).contains("Only the patch of change 11 is included below"));
    assertNull(changeSetData.getReviewGroupHeader());
    assertEquals(2, scopeNotes.size());
    assertTrue(scopeNotes.getFirst().matches("One by one: \\d changes, \\d+ lines, limit 1"));
    assertNull(changeSetData.getReviewScopeNote());
    // reported before the reviews run, for the waiting Review Agent panel
    assertEquals(List.of(scopeNotes.getFirst()), progress);
  }

  @Test
  public void failingMemberReviewDoesNotStopTheOtherMembers() throws Exception {
    when(config.getMaxReviewLines()).thenReturn(1);
    when(localizer.getText("message.review.group.over.limit")).thenReturn("%d %d %d");
    IllegalStateException failure = new IllegalStateException("Gerrit refused the review");
    doAnswer(
            invocation -> {
              throw failure;
            })
        .when(patchSetReviewer)
        .review(superproject, false);

    try {
      reviewer.reviewGroup(members(), false);
      org.junit.Assert.fail("the member failure is rethrown after the other reviews");
    } catch (IllegalStateException e) {
      assertEquals(failure, e);
    }

    verify(patchSetReviewer).review(coreLibs, false);
    assertNull(changeSetData.getReviewScopeNote());
  }

  @Test
  public void supersededMemberReviewStopsTheGroup() throws Exception {
    when(config.getMaxReviewLines()).thenReturn(1);
    when(localizer.getText("message.review.group.over.limit")).thenReturn("%d %d %d");
    doAnswer(
            invocation -> {
              throw new com.googlesource.gerrit.plugins.reviewai.errors.exceptions
                  .AiRequestSupersededException("new patch set");
            })
        .when(patchSetReviewer)
        .review(superproject, false);

    try {
      reviewer.reviewGroup(members(), false);
      org.junit.Assert.fail("supersession is rethrown");
    } catch (
        com.googlesource.gerrit.plugins.reviewai.errors.exceptions.AiRequestSupersededException
            expected) {
      // expected
    }
    verify(patchSetReviewer, never()).review(coreLibs, false);
  }

  @Test
  public void changedLinesDecideWhetherTheGroupFitsAndCountsTheMergedChanges() throws Exception {
    StringBuilder longFile = new StringBuilder("diff --git a/src/big.c b/src/big.c\n");
    longFile.append("--- a/src/big.c\n+++ b/src/big.c\n@@ -1,200 +1,200 @@\n");
    for (int i = 1; i <= 200; i++) {
      longFile.append(i == 100 ? "-old\n+new\n" : " line" + i + "\n");
    }
    when(gerritClient.getPatchSet(coreLibs)).thenReturn(longFile.toString());
    when(config.getMaxReviewLines()).thenReturn(80);
    when(config.getPatchContextBudgetLines()).thenReturn(50);
    when(config.getPatchContextLines()).thenReturn(3);
    List<Integer> counts = new ArrayList<>();
    doAnswer(
            invocation -> {
              counts.add(changeSetData.getReviewedChangeCount());
              return reply;
            })
        .when(patchSetReviewer)
        .getReviewReply(any(), anyString(), anyString());

    reviewer.reviewGroup(members(), false);

    // maxReviewLines counts changed lines: the merged patch is longer than 80 lines, but changes 4
    ArgumentCaptor<String> mergedPatch = ArgumentCaptor.forClass(String.class);
    verify(patchSetReviewer).getReviewReply(eq(superproject), mergedPatch.capture(), anyString());
    assertTrue(mergedPatch.getValue().split("\n").length > 80);
    verify(patchSetReviewer, never()).review(any(), anyBoolean());
    assertEquals(List.of(3), counts);
    assertNull(changeSetData.getReviewedChangeCount());
  }

  @Test
  public void singleProjectChainIsReviewedChangeByChangeWhenConfigured() throws Exception {
    when(config.getReviewGroupSplitSingleProject()).thenReturn(true);
    when(localizer.getText("message.review.group.single.project"))
        .thenReturn("%d related changes in %s, one by one");
    GerritChange first = change("sensorbox", 20, "conf: add helpers");
    GerritChange second = change("sensorbox", 21, "conf: use helpers");
    when(gerritClient.getPatchSet(first)).thenReturn(CORE_LIBS_PATCH);
    when(gerritClient.getPatchSet(second)).thenReturn(CORE_LIBS_PATCH.replace("span.h", "b.c"));
    List<String> scopeNotes = new ArrayList<>();
    doAnswer(
            invocation -> {
              scopeNotes.add(changeSetData.getReviewScopeNote());
              return null;
            })
        .when(patchSetReviewer)
        .review(any(), eq(false));

    reviewer.reviewGroup(
        List.of(
            new ReviewGroupMember(first, config, true),
            new ReviewGroupMember(second, config, true)),
        false);

    InOrder order = inOrder(patchSetReviewer);
    order.verify(patchSetReviewer).review(first, false);
    order.verify(patchSetReviewer).review(second, false);
    verify(patchSetReviewer, never()).getReviewReply(any(), anyString(), anyString());
    assertEquals(
        List.of(
            "2 related changes in sensorbox, one by one",
            "2 related changes in sensorbox, one by one"),
        scopeNotes);
    assertNull(changeSetData.getReviewScopeNote());
  }

  @Test
  public void smallSingleProjectChainStaysMergedBelowTheChangedLinesThreshold() throws Exception {
    // sat-core 19490 (2026-09-30): 5 changes of 10-18 lines cost 23 requests when split
    when(config.getReviewGroupSplitSingleProject()).thenReturn(true);
    when(config.getReviewGroupSplitMinChangedLines()).thenReturn(400);
    GerritChange first = change("sat-core", 30, "adcs: fix fifo reference");
    GerritChange second = change("sat-core", 31, "senslog: init cond var");
    when(gerritClient.getPatchSet(first)).thenReturn(CORE_LIBS_PATCH);
    when(gerritClient.getPatchSet(second)).thenReturn(CORE_LIBS_PATCH.replace("span.h", "b.c"));

    reviewer.reviewGroup(
        List.of(
            new ReviewGroupMember(first, config, true),
            new ReviewGroupMember(second, config, true)),
        false);

    verify(patchSetReviewer).getReviewReply(eq(first), anyString(), anyString());
    verify(patchSetReviewer, never()).review(any(), anyBoolean());
  }

  @Test
  public void singleProjectChainAboveTheThresholdIsSplit() throws Exception {
    when(config.getReviewGroupSplitSingleProject()).thenReturn(true);
    when(config.getReviewGroupSplitMinChangedLines()).thenReturn(3);
    GerritChange first = change("sensorbox", 40, "conf: add helpers");
    GerritChange second = change("sensorbox", 41, "conf: use helpers");
    when(gerritClient.getPatchSet(first)).thenReturn(CORE_LIBS_PATCH);
    when(gerritClient.getPatchSet(second)).thenReturn(CORE_LIBS_PATCH.replace("span.h", "b.c"));

    reviewer.reviewGroup(
        List.of(
            new ReviewGroupMember(first, config, true),
            new ReviewGroupMember(second, config, true)),
        false);

    // 2 changed lines per change, 4 > 3
    verify(patchSetReviewer).review(first, false);
    verify(patchSetReviewer).review(second, false);
    verify(patchSetReviewer, never()).getReviewReply(any(), anyString(), anyString());
  }

  @Test
  public void changedLinesCountAddedAndRemovedLinesOnly() {
    GerritChange change = change("p", 1, "s");
    String patch =
        String.join(
            "\n",
            "Subject: [PATCH] s",
            "---",
            "diff --git a/f b/f",
            "--- a/f",
            "+++ b/f",
            "@@ -1,3 +1,3 @@",
            " same",
            "-old",
            "+new",
            "+added");
    assertEquals(
        3,
        TopicPatchSetReviewer.changedLines(
            List.of(
                new com.googlesource.gerrit.plugins.reviewai.review.topic.TopicReviewPatchSet(
                    change, "p/", patch))));
  }

  @Test
  public void groupAcrossProjectsStaysMergedWhenSingleProjectSplitIsOn() throws Exception {
    when(config.getReviewGroupSplitSingleProject()).thenReturn(true);

    reviewer.reviewGroup(members(), false);

    verify(patchSetReviewer).getReviewReply(eq(superproject), anyString(), anyString());
    verify(patchSetReviewer, never()).review(any(), anyBoolean());
  }

  @Test
  public void mergedPatchAsksForEveryMemberToBeReviewed() throws Exception {
    reviewer.reviewGroup(members(), false);

    ArgumentCaptor<String> mergedPatch = ArgumentCaptor.forClass(String.class);
    verify(patchSetReviewer).getReviewReply(eq(superproject), mergedPatch.capture(), anyString());
    assertTrue(
        mergedPatch.getValue().contains("Review every reviewable change with the same care"));
  }

  @Test
  public void skipsGroupWhenNoReviewableMemberHasPatch() throws Exception {
    when(patchSetReviewer.shouldSkipAiReviewForEmptyPatchSet(superproject)).thenReturn(true);
    when(patchSetReviewer.shouldSkipAiReviewForEmptyPatchSet(coreLibs)).thenReturn(true);

    reviewer.reviewGroup(members(), false);

    // Only the triggering change is told that it was not reviewed.
    verify(patchSetReviewer).review(superproject, false);
    verify(patchSetReviewer, never()).review(coreLibs, false);
    verify(patchSetReviewer, never()).getReviewReply(any(), anyString(), anyString());
  }

  @Test
  public void namesMembersWithoutReviewableFilesAndTellsTheTriggeringChange() throws Exception {
    when(config.getReviewGroupSplitSingleProject()).thenReturn(true);
    when(localizer.getText("message.review.group.single.project"))
        .thenReturn("%d related changes in %s, one by one.");
    when(localizer.getText("message.review.group.no.files")).thenReturn("%d without files: %s.");
    GerritChange design = change("midash", 30, "doc: design");
    GerritChange tool = change("midash", 31, "security: add tool");
    GerritChange build = change("midash", 32, "build: use tool");
    GerritChange notes = change("midash", 33, "doc: notes");
    when(gerritClient.getPatchSet(tool)).thenReturn(CORE_LIBS_PATCH);
    when(gerritClient.getPatchSet(build)).thenReturn(CORE_LIBS_PATCH.replace("span.h", "b.c"));
    when(patchSetReviewer.shouldSkipAiReviewForEmptyPatchSet(design)).thenReturn(true);
    when(patchSetReviewer.shouldSkipAiReviewForEmptyPatchSet(notes)).thenReturn(true);
    Map<Integer, String> scopeNotes = new java.util.LinkedHashMap<>();
    doAnswer(
            invocation -> {
              GerritChange reviewed = invocation.getArgument(0);
              boolean groupNote =
                  changeSetData.getReviewGroupNoteChange() != null
                      && changeSetData
                          .getReviewGroupNoteChange()
                          .getFullChangeId()
                          .equals(reviewed.getFullChangeId());
              scopeNotes.put(
                  reviewed.getChangeNumber().orElseThrow(),
                  changeSetData.getReviewScopeNote()
                      + " | "
                      + (groupNote ? changeSetData.getReviewGroupNote() : null));
              return null;
            })
        .when(patchSetReviewer)
        .review(any(), eq(false));

    reviewer.reviewGroup(
        List.of(
            new ReviewGroupMember(design, config, true),
            new ReviewGroupMember(tool, config, true),
            new ReviewGroupMember(build, config, true),
            new ReviewGroupMember(notes, config, true)),
        false);

    // The note on the members without files goes once, to the triggering change
    String splitNote = "4 related changes in midash, one by one.";
    assertEquals(
        Map.of(
            31,
            splitNote + " | null",
            32,
            splitNote + " | null",
            30,
            "null | 2 without files: 30, 33."),
        scopeNotes);
    verify(patchSetReviewer, never()).review(notes, false);
    assertNull(changeSetData.getReviewScopeNote());
    assertNull(changeSetData.getReviewGroupNote());
    assertNull(changeSetData.getReviewSystemMessage());
  }

  @Test
  public void theNoteOnMembersWithoutFilesGoesOnlyToTheTriggerOfAMergedReview() throws Exception {
    when(localizer.getText("message.review.group.no.files")).thenReturn("%d without files: %s.");
    GerritChange notes = change("core-libs", 13, "doc: notes");
    when(patchSetReviewer.shouldSkipAiReviewForEmptyPatchSet(notes)).thenReturn(true);
    List<String> groupNotesAtPublication = new ArrayList<>();
    doAnswer(
            invocation -> {
              GerritChange published = invocation.getArgument(1);
              groupNotesAtPublication.add(
                  published.getChangeNumber().orElseThrow()
                      + ":"
                      + (changeSetData.getReviewGroupNoteChange() == published
                          ? changeSetData.getReviewGroupNote()
                          : null));
              return null;
            })
        .when(patchSetReviewer)
        .publishTopicReviewPart(any(), any(), any(), any());

    reviewer.reviewGroup(
        List.of(
            new ReviewGroupMember(superproject, config, true),
            new ReviewGroupMember(coreLibs, config, true),
            new ReviewGroupMember(notes, config, true)),
        false);

    assertEquals(List.of("10:1 without files: 13.", "11:null"), groupNotesAtPublication);
    assertNull(changeSetData.getReviewScopeNote());
    assertNull(changeSetData.getReviewGroupNote());
  }

  @Test
  public void previewOfMergedGroupBuildsTheRequestAndPublishesNothing() throws Exception {
    AiRequestPreview preview = new AiRequestPreview(false);
    changeSetData.setRequestPreview(preview);

    reviewer.previewGroup(members());

    ArgumentCaptor<String> mergedPatch = ArgumentCaptor.forClass(String.class);
    verify(patchSetReviewer).getReviewReply(eq(superproject), mergedPatch.capture(), anyString());
    assertTrue(mergedPatch.getValue().contains("ReviewAI review group members:"));
    verify(patchSetReviewer, never()).publishTopicReviewPart(any(), any(), any(), any());
    verify(patchSetReviewer, never()).getReviewScores(any());
    assertTrue(preview.getNotes().getFirst().startsWith("The review group of 3 changes"));
    assertEquals(Map.of(), changeSetData.getReviewGroupChangesByPrefix());
  }

  @Test
  public void previewOfTooLargeGroupPreviewsEachReviewableMember() throws Exception {
    when(config.getMaxReviewLines()).thenReturn(1);
    when(localizer.getText("message.review.group.over.limit"))
        .thenReturn("One by one: %d changes, %d lines, limit %d");
    AiRequestPreview preview = new AiRequestPreview(false);
    changeSetData.setRequestPreview(preview);

    reviewer.previewGroup(members());

    verify(patchSetReviewer).preview(superproject);
    verify(patchSetReviewer).preview(coreLibs);
    verify(patchSetReviewer, never()).preview(prime);
    verify(patchSetReviewer, never()).review(any(), anyBoolean());
    verify(patchSetReviewer, never()).publishTopicReviewPart(any(), any(), any(), any());
    assertTrue(preview.getNotes().getFirst().startsWith("One by one: 3 changes"));
    assertNull(changeSetData.getReviewScopeNote());
  }

  private List<ReviewGroupMember> members() {
    return List.of(
        new ReviewGroupMember(superproject, config, true),
        new ReviewGroupMember(coreLibs, config, true),
        new ReviewGroupMember(prime, config, false));
  }

  private static GerritChange change(String project, int number, String subject) {
    GerritChange change =
        new GerritChange(
            Project.nameKey(project),
            BranchNameKey.create(Project.nameKey(project), "master"),
            Change.key("I" + number));
    change.setChangeNumber(number);
    change.setPatchSetNumber(1);
    change.setPatchSetRevision("revision-" + number);
    change.setSubject(subject);
    return change;
  }
}
