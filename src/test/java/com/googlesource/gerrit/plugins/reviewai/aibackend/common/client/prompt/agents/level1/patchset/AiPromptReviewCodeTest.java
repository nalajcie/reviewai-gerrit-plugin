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

package com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.prompt.agents.level1.patchset;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.Change;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.code.context.CodeContextPolicyNone;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.prompt.agents.level0.singleagent.AiPromptReview;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.ChangeSetData;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration.AgentSpecializationLevel;
import org.junit.Test;

public class AiPromptReviewCodeTest {
  private static final String COMMIT_MESSAGE_SCOPE = "another agent reviews it separately";

  @Test
  public void codeAgentIsToldThatTheCommitMessageIsReviewedSeparately() {
    Configuration config = config(AgentSpecializationLevel.SCOPED_AGENTS);

    String instructions =
        new AiPromptReviewCode(
                config, new ChangeSetData(1), change(), new CodeContextPolicyNone(config))
            .getDefaultAiAssistantInstructions();

    assertTrue(instructions, instructions.contains(COMMIT_MESSAGE_SCOPE));
  }

  @Test
  public void singleAgentStillReviewsTheCommitMessage() {
    Configuration config = config(AgentSpecializationLevel.SINGLE_AGENT);

    String instructions =
        new AiPromptReview(
                config, new ChangeSetData(1), change(), new CodeContextPolicyNone(config))
            .getDefaultAiAssistantInstructions();

    assertFalse(instructions, instructions.contains(COMMIT_MESSAGE_SCOPE));
  }

  @Test
  public void codeAgentRequestHasNoCommitMessageTrailers() {
    Configuration config = config(AgentSpecializationLevel.SCOPED_AGENTS);
    String patch =
        "Subject: [PATCH] fs: fix\n\nChange-Id: I123456\n"
            + "(cherry picked from commit 89abcdef0123456789abcdef0123456789abcdef)\n---\n\n"
            + "diff --git a/a.c b/a.c\n--- a/a.c\n+++ b/a.c\n@@ -1 +1 @@\n-x\n+y\n";

    String request =
        new AiPromptReviewCode(
                config, new ChangeSetData(1), change(), new CodeContextPolicyNone(config))
            .getDefaultAiThreadReviewMessage(patch);

    assertFalse(request, request.contains("cherry picked"));
    assertFalse(request, request.contains("fs: fix"));
    assertTrue(request, request.contains("+y"));
  }

  private static Configuration config(AgentSpecializationLevel level) {
    Configuration config = mock(Configuration.class);
    when(config.getAgentSpecializationLevel()).thenReturn(level);
    when(config.getAiReviewCommitMessages()).thenReturn(true);
    return config;
  }

  private static GerritChange change() {
    GerritChange change = mock(GerritChange.class);
    when(change.getChangeKey()).thenReturn(Change.key("I123456"));
    when(change.getFullChangeId()).thenReturn("project~master~I123456");
    return change;
  }
}
