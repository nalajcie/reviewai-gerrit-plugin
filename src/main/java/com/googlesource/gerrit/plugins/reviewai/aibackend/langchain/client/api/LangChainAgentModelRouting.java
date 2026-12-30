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

package com.googlesource.gerrit.plugins.reviewai.aibackend.langchain.client.api;

import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.ChangeSetData;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.review.ConcernReviewerId;
import com.googlesource.gerrit.plugins.reviewai.config.AiAgentRole;
import com.googlesource.gerrit.plugins.reviewai.config.AiModelRoute;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.errors.exceptions.AiRequestSupersededException;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public final class LangChainAgentModelRouting {
  private final Configuration config;
  private final Map<AiAgentRole, AiModelRoute> agentModels;

  LangChainAgentModelRouting(Configuration config) {
    this.config = config;
    Map<AiAgentRole, AiModelRoute> routes = new EnumMap<>(AiAgentRole.class);
    if (config != null) {
      config
          .getAiAgentModels()
          .forEach(
              (role, route) ->
                  AiModelRoute.parse(route).ifPresent(modelRoute -> routes.put(role, modelRoute)));
    }
    agentModels = Map.copyOf(routes);
  }

  <T> T execute(
      ChangeSetData data,
      boolean useConversationHistory,
      AiModelRoute explicitRoute,
      RoutedRequest<T> request)
      throws Exception {
    if (explicitRoute == null
        && !agentModels.isEmpty()
        && !Boolean.TRUE.equals(data.getSuggestMode())
        && !useConversationHistory) {
      return executeAssigned(roleForRequest(data), request);
    }
    return execute(explicitRoute, request);
  }

  public <T> T execute(AiAgentRole role, Callable<T> request) throws Exception {
    return executeAssigned(role, routeOverridden -> request.call());
  }

  /**
   * Runs the request on the model assigned to the role. When that model fails (an outage, a
   * spending limit) or answers nothing (it spent its output limit on thinking), the request's own
   * model answers instead: one small agent must not cost the whole review.
   */
  private <T> T executeAssigned(AiAgentRole role, RoutedRequest<T> request) throws Exception {
    AiModelRoute route = agentModels.get(role);
    if (route == null) {
      return execute(null, request);
    }
    try {
      T answer = execute(route, request);
      if (answer != null || isRequestModel(route)) {
        return answer;
      }
      log.warn(
          "The {} agent got no answer from {}; using the model of the request instead",
          role,
          route.modelRoute());
    } catch (AiRequestSupersededException | CancellationException | InterruptedException e) {
      throw e;
    } catch (Exception e) {
      if (isRequestModel(route)) {
        throw e;
      }
      log.warn(
          "The {} agent failed on {}; using the model of the request instead: {}",
          role,
          route.modelRoute(),
          e.toString());
    }
    return execute(null, request);
  }

  private boolean isRequestModel(AiModelRoute route) {
    return route.modelRoute().equals(config.getSelectedAiModelRoute().modelRoute());
  }

  private <T> T execute(AiModelRoute route, RoutedRequest<T> request) throws Exception {
    return route == null
        ? request.call(false)
        : config.withAiModelRoute(route, () -> request.call(true));
  }

  static AiAgentRole roleForRequest(ChangeSetData data) {
    if (data.getReviewAssistantStage() == null) {
      return AiAgentRole.CODE;
    }
    return switch (data.getReviewAssistantStage()) {
      case CLASSIFY_REVIEW_FEEDBACK -> AiAgentRole.FEEDBACK_CLASSIFIER;
      case REVIEW_SPECIALIZED_TRIAGE -> AiAgentRole.TRIAGE;
      case REVIEW_SPECIALIZED_CONSOLIDATION -> AiAgentRole.CONSOLIDATION;
      case REVIEW_SPECIALIZED_HISTORICAL_REPETITION -> AiAgentRole.HISTORICAL_REPETITION;
      case REVIEW_SPECIALIZED_CONFLICT_RESOLUTION -> AiAgentRole.CONFLICT_RESOLUTION;
      case REVIEW_SPECIALIZED_VERIFICATION -> AiAgentRole.VERIFICATION;
      case REVIEW_COMMIT_MESSAGE -> AiAgentRole.COMMIT_MESSAGE;
      case REVIEW_SPECIALIZED_AGENT -> AiAgentRole.valueOf(data.getSpecializedAgentName());
      case REVIEW_CONCERNS, FIND_NEW_ISSUES -> reviewerRole(data);
      default -> AiAgentRole.CODE;
    };
  }

  private static AiAgentRole reviewerRole(ChangeSetData data) {
    if (data.getConcernWorkflowInput() != null
        && data.getConcernWorkflowInput().getConcerns() != null) {
      ConcernReviewerId reviewer = data.getConcernWorkflowInput().getConcerns().getReviewer();
      if (reviewer != null) {
        if (reviewer.getKind() == ConcernReviewerId.Kind.SINGLE_AGENT
            || "PATCHSET".equals(reviewer.getName())) {
          return AiAgentRole.CODE;
        }
        return AiAgentRole.valueOf(reviewer.getName());
      }
    }
    return data.getSpecializedAgentName() == null
        ? AiAgentRole.CODE
        : AiAgentRole.valueOf(data.getSpecializedAgentName());
  }

  @FunctionalInterface
  interface RoutedRequest<T> {
    T call(boolean routeOverridden) throws Exception;
  }
}
