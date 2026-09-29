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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

import com.google.gerrit.entities.Account;
import com.google.gerrit.entities.BranchNameKey;
import com.google.gerrit.entities.Change;
import com.google.gerrit.entities.PatchSet;
import com.google.gerrit.entities.Project;
import com.google.gerrit.extensions.restapi.BadRequestException;
import com.google.gerrit.json.OutputFormat;
import com.google.gerrit.server.events.PatchSetCreatedEvent;
import com.google.gson.JsonObject;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.AiRequestPreview;
import com.googlesource.gerrit.plugins.reviewai.review.ReviewContextPreview;
import java.time.Instant;
import java.util.List;
import org.eclipse.jgit.lib.ObjectId;
import org.junit.Test;

public class DevReviewContextTest {
  @Test
  public void parsesTheAgentOption() throws Exception {
    assertEquals(ReviewContextPreview.Agent.CODE, DevReviewContext.parseAgent(null));
    assertEquals(ReviewContextPreview.Agent.CODE, DevReviewContext.parseAgent("Code"));
    assertEquals(ReviewContextPreview.Agent.COMMIT_MESSAGE, DevReviewContext.parseAgent("commit"));
    assertEquals(ReviewContextPreview.Agent.ALL, DevReviewContext.parseAgent("all"));
    assertThrows(BadRequestException.class, () -> DevReviewContext.parseAgent("router"));
  }

  @Test
  public void serializesTheRequestsWithTheNamesTheScriptReads() {
    AiRequestPreview.Request request =
        new AiRequestPreview.Request(
            "REVIEW_CODE",
            null,
            "p~master~I1:3:review_code",
            "gemini-3.8-flash",
            1.0,
            "## Role",
            4,
            false,
            List.of(new AiRequestPreview.Message("user", "Review the following Patch Set")),
            List.of(new AiRequestPreview.Tool("tree", "Scope: ONLY the files changed.", "{}")),
            "AUTO");
    DevReviewContext.Output output = new DevReviewContext.Output();
    output.patchSet = 3;
    output.maxToolResponseRounds = 10;
    output.requests = List.of(request);

    JsonObject json =
        OutputFormat.JSON.newGson().toJsonTree(output).getAsJsonObject();

    assertEquals(3, json.get("patch_set").getAsInt());
    assertEquals(10, json.get("max_tool_response_rounds").getAsInt());
    JsonObject serializedRequest = json.getAsJsonArray("requests").get(0).getAsJsonObject();
    assertEquals("## Role", serializedRequest.get("system_instructions").getAsString());
    assertEquals(4, serializedRequest.get("stored_memory_messages").getAsInt());
    assertEquals("p~master~I1:3:review_code", serializedRequest.get("memory_id").getAsString());
    assertEquals("AUTO", serializedRequest.get("initial_tool_choice").getAsString());
    assertEquals(
        "user",
        serializedRequest.getAsJsonArray("messages").get(0).getAsJsonObject().get("role")
            .getAsString());
    assertEquals(
        "tree",
        serializedRequest.getAsJsonArray("tools").get(0).getAsJsonObject().get("name")
            .getAsString());
  }

  @Test
  public void buildsThePatchSetCreatedEventOfTheRevision() {
    Project.NameKey project = Project.nameKey("phoenix-rtos-kernel");
    Change change =
        new Change(
            Change.key("I0123456789abcdef0123456789abcdef01234567"),
            Change.id(20083),
            Account.id(1000001),
            BranchNameKey.create(project, "master"),
            Instant.now());
    change.setTopic("timeouts");
    PatchSet patchSet =
        PatchSet.builder()
            .id(PatchSet.id(change.getId(), 3))
            .commitId(ObjectId.fromString("0123456789abcdef0123456789abcdef01234567"))
            .uploader(Account.id(1000001))
            .realUploader(Account.id(1000001))
            .createdOn(Instant.now())
            .build();

    PatchSetCreatedEvent event = DevReviewContext.patchSetCreatedEvent(change, patchSet);
    GerritChange gerritChange = new GerritChange(event);

    assertEquals("patchset-created", gerritChange.getEventType());
    assertFalse(gerritChange.getIsCommentEvent());
    assertEquals(Integer.valueOf(20083), gerritChange.getChangeNumber().orElseThrow());
    assertEquals(3, gerritChange.getPatchSetAttribute().orElseThrow().number);
    assertEquals(
        "0123456789abcdef0123456789abcdef01234567", gerritChange.getPatchSetRevision());
    assertEquals("timeouts", gerritChange.getTopic().orElseThrow());
    assertEquals("phoenix-rtos-kernel~master~I0123456789abcdef0123456789abcdef01234567",
        gerritChange.getFullChangeId());
  }
}
