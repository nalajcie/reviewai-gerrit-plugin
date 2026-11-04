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

package com.googlesource.gerrit.plugins.reviewai.web;

import com.google.common.annotations.VisibleForTesting;
import com.google.gerrit.entities.Change;
import com.google.gerrit.entities.PatchSet;
import com.google.gerrit.extensions.restapi.AuthException;
import com.google.gerrit.extensions.restapi.BadRequestException;
import com.google.gerrit.extensions.restapi.ResourceConflictException;
import com.google.gerrit.extensions.restapi.Response;
import com.google.gerrit.extensions.restapi.RestReadView;
import com.google.gerrit.server.change.RevisionResource;
import com.google.gerrit.server.data.ChangeAttribute;
import com.google.gerrit.server.data.PatchSetAttribute;
import com.google.gerrit.server.events.PatchSetCreatedEvent;
import com.google.gson.annotations.SerializedName;
import com.google.inject.Inject;
import com.google.inject.Injector;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.commands.ClientCommandExtension;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.AiRequestPreview;
import com.googlesource.gerrit.plugins.reviewai.config.ConfigCreator;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.listener.EventBuildFeatures;
import com.googlesource.gerrit.plugins.reviewai.listener.GerritEventContextModule;
import com.googlesource.gerrit.plugins.reviewai.permissions.AiAction;
import com.googlesource.gerrit.plugins.reviewai.permissions.AiRolePolicy;
import com.googlesource.gerrit.plugins.reviewai.permissions.AiRoleResolver;
import com.googlesource.gerrit.plugins.reviewai.review.ReviewContextPreview;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.kohsuke.args4j.Option;

/**
 * {@code GET /changes/<id>/revisions/<rev>/reviewai-gerrit-plugin~review-context}: the AI requests
 * that an automatic review of the patch set would send, built by the review code without sending
 * them. It posts no comment, stores nothing and calls no AI provider. Like {@code /show}, it needs
 * the development build and the ReviewAI Administrator role.
 *
 * <p>Options: {@code agent=code|commit|all} (default code); {@code no-group}: only this change
 * (default: its submitted-together review group, as automatic reviews); {@code stored-memory}:
 * start from the conversation stored for the patch set, as a repeated review does.
 */
public class DevReviewContext implements RestReadView<RevisionResource> {
  private final Injector injector;
  private final ConfigCreator configCreator;
  private final AiReviewPermission aiReviewPermission;
  private final AiRoleResolver roleResolver;
  private final ClientCommandExtension commandExtension;

  @Option(name = "--agent", metaVar = "AGENT", usage = "code (default), commit or all")
  private String agent = "code";

  @Option(name = "--no-group", usage = "only this change, not its submitted-together group")
  private boolean noGroup;

  @Option(
      name = "--stored-memory",
      usage = "start from the conversation stored for the patch set, as a repeated review")
  private boolean storedMemory;

  @Inject
  DevReviewContext(
      Injector injector,
      ConfigCreator configCreator,
      AiReviewPermission aiReviewPermission,
      AiRoleResolver roleResolver,
      ClientCommandExtension commandExtension) {
    this.injector = injector;
    this.configCreator = configCreator;
    this.aiReviewPermission = aiReviewPermission;
    this.roleResolver = roleResolver;
    this.commandExtension = commandExtension;
  }

  @Override
  public Response<Output> apply(RevisionResource resource) throws Exception {
    ReviewContextPreview.Agent selectedAgent = parseAgent(agent);
    aiReviewPermission.checkCanAiReview(resource.getChangeResource());
    Change change = resource.getChange();
    Configuration config = configCreator.createConfig(resource.getProject(), change.getKey());
    if (!AiRolePolicy.isAllowed(
        roleResolver.resolve(config, resource.getUser(), resource.getProject(), change.getId()),
        AiAction.USE_ADMINISTRATOR_FEATURES)) {
      throw new AuthException("review-context needs the ReviewAI Administrator role");
    }
    if (!resource.isCurrent()) {
      throw new ResourceConflictException(
          "ReviewAI reviews only the current patch set; patch set "
              + resource.getPatchSet().number()
              + " is not current");
    }
    PatchSetCreatedEvent event = patchSetCreatedEvent(change, resource.getPatchSet());
    ReviewContextPreview preview =
        injector
            .createChildInjector(
                new GerritEventContextModule(
                    config, event, new EventBuildFeatures(commandExtension)))
            .getInstance(ReviewContextPreview.class)
            .forUser(resource.getUser());
    ReviewContextPreview.Result result = preview.preview(selectedAgent, !noGroup, storedMemory);
    return Response.ok(Output.of(config, change, resource.getPatchSet(), selectedAgent, result));
  }

  @VisibleForTesting
  static ReviewContextPreview.Agent parseAgent(String value) throws BadRequestException {
    String normalized = value == null ? "code" : value.trim().toLowerCase(Locale.ROOT);
    return switch (normalized) {
      case "", "code", "patchset" -> ReviewContextPreview.Agent.CODE;
      case "commit", "commit_message", "commit-message" ->
          ReviewContextPreview.Agent.COMMIT_MESSAGE;
      case "all" -> ReviewContextPreview.Agent.ALL;
      default -> throw new BadRequestException("agent must be code, commit or all: " + value);
    };
  }

  /** The event an upload of this patch set would have produced, as the listener receives it. */
  @VisibleForTesting
  static PatchSetCreatedEvent patchSetCreatedEvent(Change change, PatchSet patchSet) {
    PatchSetCreatedEvent event = new PatchSetCreatedEvent(change);
    PatchSetAttribute patchSetAttribute = new PatchSetAttribute();
    patchSetAttribute.number = patchSet.number();
    patchSetAttribute.revision = patchSet.commitId().name();
    patchSetAttribute.ref = patchSet.refName();
    ChangeAttribute changeAttribute = new ChangeAttribute();
    changeAttribute.project = change.getProject().get();
    changeAttribute.branch = change.getDest().shortName();
    changeAttribute.id = change.getKey().get();
    changeAttribute.number = change.getId().get();
    changeAttribute.topic = change.getTopic();
    changeAttribute.subject = change.getSubject();
    event.patchSet = () -> patchSetAttribute;
    event.change = () -> changeAttribute;
    event.uploader = () -> null;
    event.eventCreatedOn = Instant.now().getEpochSecond();
    return event;
  }

  public static class Output {
    public int change;

    @SerializedName("patch_set")
    public int patchSet;

    public String project;
    public String branch;
    public String agent;

    @SerializedName("agent_specialization_level")
    public String agentSpecializationLevel;

    public String model;

    @SerializedName("code_context_policy")
    public String codeContextPolicy;

    @SerializedName("code_context_search_scope")
    public String codeContextSearchScope;

    @SerializedName("code_context_projects")
    public List<String> codeContextProjects;

    @SerializedName("topic_review_scope")
    public String topicReviewScope;

    @SerializedName("max_tool_response_rounds")
    public int maxToolResponseRounds;

    @SerializedName("patch_context_lines")
    public int patchContextLines;

    @SerializedName("patch_full_file_max_bytes")
    public int patchFullFileMaxBytes;

    @SerializedName("patch_context_budget_lines")
    public int patchContextBudgetLines;

    @SerializedName("ai_review_work_in_progress")
    public boolean aiReviewWorkInProgress;

    @SerializedName("ai_reviewed_label")
    public String aiReviewedLabel;

    @SerializedName("max_review_lines")
    public int maxReviewLines;

    @SerializedName("project_instructions_in_reviews")
    public boolean projectInstructionsInReviews;

    public List<String> directives;

    @SerializedName("commit_message_directives")
    public List<String> commitMessageDirectives;

    @SerializedName("group_members")
    public List<String> groupMembers;

    public List<String> notes;
    public List<AiRequestPreview.Request> requests;

    static Output of(
        Configuration config,
        Change change,
        PatchSet patchSet,
        ReviewContextPreview.Agent agent,
        ReviewContextPreview.Result result) {
      Output output = new Output();
      output.change = change.getId().get();
      output.patchSet = patchSet.number();
      output.project = change.getProject().get();
      output.branch = change.getDest().shortName();
      output.agent = agent.name();
      output.agentSpecializationLevel = String.valueOf(config.getAgentSpecializationLevel());
      output.model = config.getAiModel();
      output.codeContextPolicy = String.valueOf(config.getCodeContextPolicy());
      output.codeContextSearchScope = String.valueOf(config.getCodeContextSearchScope());
      output.codeContextProjects = config.getCodeContextProject();
      output.topicReviewScope = String.valueOf(config.getTopicReviewScope());
      output.maxToolResponseRounds = config.getAiMaxToolResponseRounds();
      output.patchContextLines = config.getPatchContextLines();
      output.patchFullFileMaxBytes = config.getPatchFullFileMaxBytes();
      output.patchContextBudgetLines = config.getPatchContextBudgetLines();
      output.aiReviewWorkInProgress = config.getAiReviewWorkInProgress();
      output.aiReviewedLabel = config.getAiReviewedLabel();
      output.maxReviewLines = config.getMaxReviewLines();
      output.projectInstructionsInReviews = config.getAiProjectInstructionsInReviews();
      output.directives = config.getDirective();
      output.commitMessageDirectives = config.getCommitMessageDirective();
      output.groupMembers = result.groupMembers();
      output.notes = result.notes();
      output.requests = result.requests();
      return output;
    }
  }
}
