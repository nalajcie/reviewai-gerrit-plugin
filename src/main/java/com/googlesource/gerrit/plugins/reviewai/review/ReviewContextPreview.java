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

import com.google.gerrit.server.CurrentUser;
import com.google.inject.Inject;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritClient;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.AiRequestPreview;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.ChangeSetData;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.ReviewAssistantStage;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration.AgentSpecializationLevel;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration.TopicReviewScope;
import com.googlesource.gerrit.plugins.reviewai.listener.AiReviewApplicabilityChecker;
import com.googlesource.gerrit.plugins.reviewai.listener.ReviewGroupResolver;
import com.googlesource.gerrit.plugins.reviewai.review.topic.ReviewGroupMember;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;

/**
 * Shows what an automatic review of the current patch set would send to the AI, without sending it:
 * the system instructions, the messages (history and review request with the patch) and the tools
 * of every AI request, built by the same code as a real review. Nothing is published, stored or
 * claimed, and no AI provider is called.
 *
 * <p>Created in the event-scoped injector of a synthetic patchset-created event for the change.
 */
@Slf4j
public class ReviewContextPreview {
  /** Which scoped agent to show; the filter applies to {@code SCOPED_AGENTS} only. */
  public enum Agent {
    CODE,
    COMMIT_MESSAGE,
    ALL
  }

  /** The recorded requests, the members of the review group and what else the preview found. */
  public record Result(
      List<AiRequestPreview.Request> requests, List<String> groupMembers, List<String> notes) {}

  private final Configuration config;
  private final GerritChange change;
  private final GerritClient gerritClient;
  private final ChangeSetData changeSetData;
  private final PatchSetReviewer reviewer;
  private final ReviewGroupResolver reviewGroupResolver;
  private final AiReviewApplicabilityChecker applicabilityChecker;
  private CurrentUser user;

  @Inject
  ReviewContextPreview(
      Configuration config,
      GerritChange change,
      GerritClient gerritClient,
      ChangeSetData changeSetData,
      PatchSetReviewer reviewer,
      ReviewGroupResolver reviewGroupResolver,
      AiReviewApplicabilityChecker applicabilityChecker) {
    this.config = config;
    this.change = change;
    this.gerritClient = gerritClient;
    this.changeSetData = changeSetData;
    this.reviewer = reviewer;
    this.reviewGroupResolver = reviewGroupResolver;
    this.applicabilityChecker = applicabilityChecker;
  }

  /**
   * Checks the AI Review permission of review group members for {@code user}, as an automatic
   * review does for the uploader of the patch set.
   */
  public ReviewContextPreview forUser(CurrentUser user) {
    this.user = user;
    return this;
  }

  /**
   * @param agent the scoped agent whose requests to build
   * @param reviewGroup whether to build the review of the change's review group, as automatic
   *     reviews do with {@code topicReviewScope = SUBMITTED_TOGETHER}; otherwise only the change
   * @param useStoredMemory start each request from the conversation stored for this patch set, as a
   *     repeated review does, instead of fresh as its first review
   */
  public Result preview(Agent agent, boolean reviewGroup, boolean useStoredMemory) {
    AiRequestPreview preview = new AiRequestPreview(useStoredMemory);
    changeSetData.setRequestPreview(preview);
    selectAgent(agent, preview);
    List<String> groupMembers = new ArrayList<>();
    try {
      noteAutomaticReviewConditions(preview);
      gerritClient.retrievePatchSetInfo(change);
      if (reviewGroup && config.getTopicReviewScope() == TopicReviewScope.SUBMITTED_TOGETHER) {
        ReviewGroupResolver resolver =
            user == null ? reviewGroupResolver : reviewGroupResolver.forUser(user);
        List<ReviewGroupMember> group = resolver.resolve(config, gerritClient, change);
        group.forEach(member -> groupMembers.add(describe(member)));
        if (group.size() > 1) {
          if (!reviewGroupResolver.isApplicable(group)) {
            preview.note(
                "An automatic review of the group waits until every reviewable member satisfies"
                    + " its aiReviewApplicableIf.");
          }
          for (ReviewGroupMember member : group) {
            if (member.reviewable() && member.change() != change) {
              gerritClient.retrievePatchSetInfo(member.change());
            }
          }
          reviewer.previewGroup(group);
        } else {
          reviewer.preview(change);
        }
      } else {
        reviewer.preview(change);
      }
    } catch (Exception e) {
      log.warn("Review context preview of {} stopped early", change.getFullChangeId(), e);
      preview.note("The preview stopped early: " + e);
    }
    if (changeSetData.getReviewSystemMessage() != null) {
      preview.note(
          "The review posts this message instead: " + changeSetData.getReviewSystemMessage());
    }
    if (preview.getRequests().isEmpty()) {
      preview.note("No AI request would be sent.");
    }
    return new Result(preview.getRequests(), groupMembers, preview.getNotes());
  }

  private void selectAgent(Agent agent, AiRequestPreview preview) {
    if (agent == Agent.ALL) {
      return;
    }
    if (config.getAgentSpecializationLevel() != AgentSpecializationLevel.SCOPED_AGENTS) {
      preview.note(
          "agentSpecializationLevel is "
              + config.getAgentSpecializationLevel()
              + ": the agent filter applies to SCOPED_AGENTS only, all requests are shown.");
      return;
    }
    if (agent == Agent.COMMIT_MESSAGE && !config.getAiReviewCommitMessages()) {
      preview.note("aiReviewCommitMessages is false: the commit message is not in the patch.");
    }
    // What /review --scope does, without the scope's patch filter: the automatic review runs both
    // agents on the same patch, and this keeps only one of them.
    changeSetData.setForcedStagedReview(true);
    changeSetData.setReviewAssistantStage(
        agent == Agent.CODE
            ? ReviewAssistantStage.REVIEW_CODE
            : ReviewAssistantStage.REVIEW_COMMIT_MESSAGE);
  }

  private void noteAutomaticReviewConditions(AiRequestPreview preview) {
    if (!config.getAiReviewPatchSet()) {
      preview.note("aiReviewPatchSet is false here: there are no automatic reviews, only /review.");
    }
    if (!config.getAiReviewWorkInProgress() && gerritClient.isWorkInProgress(change)) {
      preview.note(
          "The change is work in progress: automatic reviews skip it (aiReviewWorkInProgress).");
    }
    String applicableIf = config.getAiReviewApplicableIf();
    if (applicableIf != null
        && !applicableIf.isBlank()
        && !applicabilityChecker.isApplicable(change, applicableIf)) {
      preview.note(
          "aiReviewApplicableIf '"
              + applicableIf
              + "' is not satisfied now: an automatic review would not run yet.");
    }
  }

  private static String describe(ReviewGroupMember member) {
    GerritChange memberChange = member.change();
    return memberChange.getChangeNumber().map(String::valueOf).orElse("?")
        + " "
        + memberChange.getProjectName()
        + (member.reviewable() ? "" : " (context only)");
  }
}
