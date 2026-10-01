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

package com.googlesource.gerrit.plugins.reviewai.aibackend.langchain.client.api.agents.level1;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;

import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.api.ai.AiReplyItem;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.api.ai.AiResponseContent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class CommitMessageRepliesTest {
  private static final String OWN = "reviewai-topic-change-1/pilot/";
  private static final String OTHER = "reviewai-topic-change-2/core-libs/";

  private final GerritChange change = mock(GerritChange.class);
  private final GerritChange other = mock(GerritChange.class);

  @Test
  public void singleChangeRepliesAlwaysGoToTheCommitMessage() {
    assertEquals(
        List.of("/COMMIT_MSG", "/COMMIT_MSG", "/COMMIT_MSG", "/COMMIT_MSG"),
        pin(Map.of(), "/COMMIT_MSG", "COMMIT_MSG", "src/main.c", null));
  }

  @Test
  public void singleMemberOfAGroupUsesThePlainCommitMessagePath() {
    // The members listed for context don't include the reviewed change.
    assertEquals(List.of("/COMMIT_MSG"), pin(Map.of(OTHER, other), OTHER + "COMMIT_MSG"));
  }

  @Test
  public void mergedGroupKeepsTheMemberAndDefaultsToTheReviewedChange() {
    Map<String, GerritChange> members = new LinkedHashMap<>();
    members.put(OWN, change);
    members.put(OTHER, other);

    assertEquals(
        List.of(OTHER + "COMMIT_MSG", OTHER + "COMMIT_MSG", OWN + "COMMIT_MSG", OWN + "COMMIT_MSG"),
        pin(members, OTHER + "COMMIT_MSG", OTHER + "src/span.h", "/COMMIT_MSG", null));
  }

  private static final String MERGED_PATCH =
      String.join(
          "\n",
          "Review these Gerrit patch sets ...",
          "ReviewAI origin: " + OWN,
          "Gerrit change: pilot~master~I1",
          "Subject: [PATCH] pilot: update the board config",
          "",
          "diff --git a/" + OWN + "board.yaml b/" + OWN + "board.yaml",
          "+flash: all parts",
          "",
          "ReviewAI origin: " + OTHER,
          "Gerrit change: core-libs~master~I2",
          "Subject: [PATCH] docs: plugin administration, debugging and config checks",
          "",
          "diff --git a/" + OTHER + "span.h b/" + OTHER + "span.h");

  @Test
  public void unprefixedReplyGoesToTheMemberWhoseSubjectItQuotes() {
    assertEquals(
        List.of(OTHER + "COMMIT_MSG", OWN + "COMMIT_MSG"),
        pinMerged(
            reply("/COMMIT_MSG", "The subject uses 'and' ('debugging and config checks').", null),
            reply("/COMMIT_MSG", "Say why 'update the board config' is needed.", null)));
  }

  @Test
  public void codeSnippetDecidesBeforeQuotes() {
    assertEquals(
        List.of(OTHER + "COMMIT_MSG"),
        pinMerged(
            reply(
                "COMMIT_MSG",
                "Unlike 'update the board config', this subject is a list.",
                "docs: plugin administration, debugging and config checks")));
  }

  @Test
  public void diffContentIsNotMistakenForACommitMessage() {
    // "flash: all parts" is only in the diff of OWN, not in a commit message: no match, fallback.
    assertEquals(
        List.of(OWN + "COMMIT_MSG"),
        pinMerged(reply(null, "Mention the 'flash: all parts' change.", null)));
  }

  private static final String MSP_PATCH =
      String.join(
          "\n",
          "Review these Gerrit patch sets ...",
          "ReviewAI origin: " + OWN,
          "Commit message path: " + OWN + "COMMIT_MSG",
          "Subject: [PATCH] msp_app: set rtc failed flag if restored time is before fall",
          "",
          "diff --git a/" + OWN + "main.c b/" + OWN + "main.c",
          "+\tif (tm < NILEE_BEGIN_OF_TIME) {",
          "",
          "ReviewAI origin: " + OTHER,
          "Commit message path: " + OTHER + "COMMIT_MSG",
          "Subject: [PATCH] metersrv: move msp init to main function",
          "",
          "diff --git a/" + OTHER + "src-srv/main.c b/" + OTHER + "src-srv/main.c",
          "+\tmsp_init();");

  @Test
  public void unprefixedReplyGoesToTheMemberWhoseDiffHasTheNamesItMentions() {
    // msp 19357 (2026-09-30): three plain /COMMIT_MSG replies about different members all landed
    // on the triggering change.
    assertEquals(
        List.of(OTHER + "COMMIT_MSG", OWN + "COMMIT_MSG"),
        pinMergedWith(
            MSP_PATCH,
            reply(
                "/COMMIT_MSG",
                "The commit message lacks a body explaining why `msp_init()` was" + " moved.",
                null),
            reply("/COMMIT_MSG", "Explain why tm < NILEE_BEGIN_OF_TIME sets the flag.", null)));
  }

  @Test
  public void namesFoundInSeveralMembersFallBackToTheReviewedChange() {
    assertEquals(
        List.of(OWN + "COMMIT_MSG"),
        pinMergedWith(MSP_PATCH, reply("/COMMIT_MSG", "Mention `main.c` in the body.", null)));
  }

  private List<String> pinMergedWith(String patch, AiReplyItem... replies) {
    Map<String, GerritChange> members = new LinkedHashMap<>();
    members.put(OWN, change);
    members.put(OTHER, other);
    AiResponseContent response = new AiResponseContent("");
    response.setReplies(new ArrayList<>(List.of(replies)));
    CommitMessageReplies.pin(response, change, members, patch);
    return response.getReplies().stream().map(AiReplyItem::getFilename).toList();
  }

  private List<String> pinMerged(AiReplyItem... replies) {
    Map<String, GerritChange> members = new LinkedHashMap<>();
    members.put(OWN, change);
    members.put(OTHER, other);
    AiResponseContent response = new AiResponseContent("");
    response.setReplies(new ArrayList<>(List.of(replies)));
    CommitMessageReplies.pin(response, change, members, MERGED_PATCH);
    return response.getReplies().stream().map(AiReplyItem::getFilename).toList();
  }

  private static AiReplyItem reply(String filename, String text, String codeSnippet) {
    AiReplyItem reply = AiReplyItem.builder().reply(text).build();
    reply.setFilename(filename);
    reply.setCodeSnippet(codeSnippet);
    return reply;
  }

  private List<String> pin(Map<String, GerritChange> members, String... filenames) {
    AiResponseContent response = new AiResponseContent("");
    List<AiReplyItem> replies = new ArrayList<>();
    for (String filename : filenames) {
      AiReplyItem reply = AiReplyItem.builder().reply("r").build();
      reply.setFilename(filename);
      replies.add(reply);
    }
    response.setReplies(replies);
    CommitMessageReplies.pin(response, change, members);
    return response.getReplies().stream().map(AiReplyItem::getFilename).toList();
  }

  @Test
  public void codeFindingOnACodeFileIsDropped() {
    // Change 20233 PS7 (2026-10-01): code findings of the commit-message agent showed on
    // /COMMIT_MSG line 12 and repeated the code agent's comments.
    assertEquals(
        List.of(),
        pinSingle(
            reply(
                "craft/platform/multi/platform.c",
                "Module-global state must be kept in `multi_common` (RULE #7).",
                null)));
  }

  @Test
  public void replyOnACodeFileThatTalksAboutTheCommitMessageIsKept() {
    assertEquals(
        List.of("/COMMIT_MSG", "/COMMIT_MSG"),
        pinSingle(
            reply("src/flash.c", "The subject does not say that erasing is now async.", null),
            reply("src/flash.c", "Say why 'update the board config' is needed.", null)));
  }

  @Test
  public void codeFindingOfAGroupMemberIsDropped() {
    assertEquals(
        List.of(OWN + "COMMIT_MSG"),
        pinMerged(
            reply(OTHER + "span.h", "`span_len` can overflow when `count` is negative.", null),
            reply(OWN + "COMMIT_MSG", "Add a TASK: trailer.", null)));
  }

  private List<String> pinSingle(AiReplyItem... replies) {
    AiResponseContent response = new AiResponseContent("");
    response.setReplies(new ArrayList<>(List.of(replies)));
    CommitMessageReplies.pin(
        response,
        change,
        Map.of(),
        "Subject: [PATCH] pilot: update the board config\n\ndiff --git a/src/flash.c b/src/flash.c\n");
    return response.getReplies().stream().map(AiReplyItem::getFilename).toList();
  }
}
