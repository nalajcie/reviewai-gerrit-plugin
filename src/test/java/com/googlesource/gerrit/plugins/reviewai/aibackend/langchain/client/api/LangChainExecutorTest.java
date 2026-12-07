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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.when;

import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.git.GitRepoFiles;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.AiRequestCancellation;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.ChangeSetData;
import com.googlesource.gerrit.plugins.reviewai.config.AiModelRoute;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.metrics.ReviewAiMetrics;
import com.googlesource.gerrit.plugins.reviewai.metrics.cost.AiCostTracker;
import com.googlesource.gerrit.plugins.reviewai.settings.AiProviderType;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.TokenWindowChatMemory;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ResponseFormat;
import dev.langchain4j.model.chat.request.ResponseFormatType;
import dev.langchain4j.model.chat.request.ToolChoice;
import dev.langchain4j.model.chat.request.json.JsonArraySchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.TokenUsage;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.mockito.Mockito;

public class LangChainExecutorTest {
  private static final String LARGE_TREE_RESOURCE = "__files/ondemand/treeLarge.txt";
  private static final String COMPRESSED_TREE_OUTPUT_RESOURCE =
      "__files/ondemand/treeCompressedRoot.txt";

  @Test
  public void continuationRequestKeepsToolResultsWhenMemoryWindowTrims() throws Exception {
    Configuration config = Mockito.mock(Configuration.class);
    when(config.getAiMaxToolResponseRounds()).thenReturn(3);

    GerritChange change = Mockito.mock(GerritChange.class);
    when(change.getFullChangeId()).thenReturn("project~branch~change");

    List<String> largeTree = readTestResource(LARGE_TREE_RESOURCE).lines().toList();
    String compressedTreeOutput = readTestResource(COMPRESSED_TREE_OUTPUT_RESOURCE).stripTrailing();
    GitRepoFiles gitRepoFiles = Mockito.mock(GitRepoFiles.class);
    when(gitRepoFiles.getPatchSetFileTree(config, change, null)).thenReturn(largeTree, largeTree);
    when(gitRepoFiles.getPatchSetChangedFiles(change)).thenReturn(null);

    ToolExecutionRequest firstToolRequest = toolRequest("call_1");
    ToolExecutionRequest secondToolRequest = toolRequest("call_2");
    RecordingChatModel model =
        new RecordingChatModel(
            AiMessage.from(List.of(firstToolRequest, secondToolRequest)), AiMessage.from("done"));
    ChatMemory memory =
        TokenWindowChatMemory.builder()
            .id("review")
            .maxTokens(1000, new TestTokenCountEstimator())
            .build();
    memory.add(UserMessage.from("review"));

    AiMessage result =
        new LangChainExecutor(
                config, null, List.of(treeToolSpecification()), true, gitRepoFiles, null)
            .execute(model, change, memory);

    assertEquals("done", result.text());
    assertEquals(2, model.requests.size());
    List<ChatMessage> continuationMessages = model.requests.get(1).messages();
    assertTrue(hasToolRequest(continuationMessages, "call_1"));
    assertTrue(hasToolRequest(continuationMessages, "call_2"));
    assertTrue(hasToolResult(continuationMessages, "call_1", compressedTreeOutput));
    assertTrue(hasToolResult(continuationMessages, "call_2", compressedTreeOutput));
  }

  @Test
  public void recordsCostForInitialAndContinuationRequests() {
    Configuration config = Mockito.mock(Configuration.class);
    when(config.getAiMaxToolResponseRounds()).thenReturn(3);
    when(config.getSelectedAiModelRoute())
        .thenReturn(new AiModelRoute(AiProviderType.OPENAI, "gpt-4.1"));

    GerritChange change = Mockito.mock(GerritChange.class);
    when(change.getFullChangeId()).thenReturn("project~branch~change");
    GitRepoFiles gitRepoFiles = Mockito.mock(GitRepoFiles.class);
    when(gitRepoFiles.getPatchSetFileTree(config, change, null)).thenReturn(List.of());
    RecordingMetrics metrics = new RecordingMetrics();
    RecordingChatModel model =
        new RecordingChatModel(
            new TokenUsage(10, 2),
            AiMessage.from(List.of(toolRequest("call_1"))),
            AiMessage.from("done"));
    ChatMemory memory =
        TokenWindowChatMemory.builder()
            .id("review")
            .maxTokens(1000, new TestTokenCountEstimator())
            .build();
    memory.add(UserMessage.from("review"));

    new LangChainExecutor(
            config,
            null,
            List.of(treeToolSpecification()),
            true,
            gitRepoFiles,
            new AiCostTracker(config, metrics))
        .execute(model, change, memory);

    assertEquals(72_000L, metrics.nanoUsd);
  }

  @Test
  public void disablesToolsForContinuationAfterLastAllowedToolRound() {
    Configuration config = Mockito.mock(Configuration.class);
    when(config.getAiMaxToolResponseRounds()).thenReturn(3);

    GerritChange change = Mockito.mock(GerritChange.class);
    when(change.getFullChangeId()).thenReturn("project~branch~change");
    GitRepoFiles gitRepoFiles = Mockito.mock(GitRepoFiles.class);
    when(gitRepoFiles.getPatchSetFileTree(config, change, null)).thenReturn(List.of());
    RecordingChatModel model =
        new RecordingChatModel(
            AiMessage.from(List.of(toolRequest("call_1"))),
            AiMessage.from(List.of(toolRequest("call_2"))),
            AiMessage.from(List.of(toolRequest("call_3"))),
            AiMessage.from("done"));
    ChatMemory memory =
        TokenWindowChatMemory.builder()
            .id("review")
            .maxTokens(1000, new TestTokenCountEstimator())
            .build();
    memory.add(UserMessage.from("review"));

    AiMessage result =
        new LangChainExecutor(
                config, null, List.of(treeToolSpecification()), true, gitRepoFiles, null)
            .execute(model, change, memory);

    assertEquals("done", result.text());
    assertEquals(4, model.requests.size());
    assertEquals(ToolChoice.AUTO, model.requests.get(1).toolChoice());
    assertEquals(ToolChoice.AUTO, model.requests.get(2).toolChoice());
    assertEquals(ToolChoice.AUTO, model.requests.get(3).toolChoice());
    assertTrue(hasToolResult(model.requests.get(3).messages(), "call_3"));
  }

  @Test
  public void rejectsToolCallsPastTheBudgetAndAsksForTheFinalAnswer() {
    Configuration config = Mockito.mock(Configuration.class);
    when(config.getAiMaxToolResponseRounds()).thenReturn(2);
    GerritChange change = Mockito.mock(GerritChange.class);
    when(change.getFullChangeId()).thenReturn("project~branch~change");
    GitRepoFiles gitRepoFiles = Mockito.mock(GitRepoFiles.class);
    when(gitRepoFiles.getPatchSetFileTree(config, change, null)).thenReturn(List.of());
    // call_3 comes back although the budget note of the last round asked for the answer
    RecordingChatModel model =
        new RecordingChatModel(
            AiMessage.from(List.of(toolRequest("call_1"))),
            AiMessage.from(List.of(toolRequest("call_2"))),
            AiMessage.from(List.of(toolRequest("call_3"))),
            AiMessage.from("done"));

    AiMessage result =
        new LangChainExecutor(
                config, null, List.of(treeToolSpecification()), true, gitRepoFiles, null)
            .execute(model, change, memory());

    assertEquals("done", result.text());
    assertEquals(4, model.requests.size());
    assertTrue(
        toolResultText(model.requests.get(1).messages(), "call_1")
            .contains("round 1 of 2 used, 1 left"));
    assertTrue(
        toolResultText(model.requests.get(2).messages(), "call_2").contains("last tool round"));
    assertEquals(ToolChoice.AUTO, model.requests.get(3).toolChoice());
    assertTrue(toolResultText(model.requests.get(3).messages(), "call_3").startsWith("REJECTED"));
  }

  @Test
  public void addsTheBudgetNoteOnceAfterTheLastResultOfARound() {
    Configuration config = Mockito.mock(Configuration.class);
    when(config.getAiMaxToolResponseRounds()).thenReturn(3);
    GerritChange change = Mockito.mock(GerritChange.class);
    when(change.getFullChangeId()).thenReturn("project~branch~change");
    GitRepoFiles gitRepoFiles = Mockito.mock(GitRepoFiles.class);
    when(gitRepoFiles.getPatchSetFileTree(config, change, null)).thenReturn(List.of());
    RecordingChatModel model =
        new RecordingChatModel(
            AiMessage.from(List.of(toolRequest("call_1"), toolRequest("call_2"))),
            AiMessage.from("done"));

    AiMessage result =
        new LangChainExecutor(
                config, null, List.of(treeToolSpecification()), true, gitRepoFiles, null)
            .execute(model, change, memory());

    assertEquals("done", result.text());
    List<ChatMessage> continuation = model.requests.get(1).messages();
    assertFalse(toolResultText(continuation, "call_1").contains("ReviewAI tool budget"));
    assertTrue(toolResultText(continuation, "call_2").contains("round 1 of 3 used, 2 left"));
  }

  @Test
  public void limitsTheOutputOfTheFinalAnswerRequestsOnly() {
    Configuration config = Mockito.mock(Configuration.class);
    when(config.getAiMaxToolResponseRounds()).thenReturn(2);
    when(config.getAiFinalAnswerMaxOutputTokens()).thenReturn(8192);
    GerritChange change = Mockito.mock(GerritChange.class);
    when(change.getFullChangeId()).thenReturn("project~branch~change");
    GitRepoFiles gitRepoFiles = Mockito.mock(GitRepoFiles.class);
    when(gitRepoFiles.getPatchSetFileTree(config, change, null)).thenReturn(List.of());
    RecordingChatModel model =
        new RecordingChatModel(
            AiMessage.from(List.of(toolRequest("call_1"))),
            AiMessage.from(List.of(toolRequest("call_2"))),
            AiMessage.from(List.of(toolRequest("call_3"))),
            AiMessage.from("done"));

    AiMessage result =
        new LangChainExecutor(
                config, null, List.of(treeToolSpecification()), true, gitRepoFiles, null)
            .execute(model, change, memory());

    assertEquals("done", result.text());
    assertEquals(4, model.requests.size());
    assertNull(model.requests.get(0).maxOutputTokens());
    assertNull(model.requests.get(1).maxOutputTokens());
    // the request after the last tool round and the rejection round ask for the final answer
    assertEquals(Integer.valueOf(8192), model.requests.get(2).maxOutputTokens());
    assertEquals(Integer.valueOf(8192), model.requests.get(3).maxOutputTokens());
    // they keep the tools, so that the conversation stays cached
    assertEquals(ToolChoice.AUTO, model.requests.get(3).toolChoice());
    assertEquals(1, model.requests.get(3).toolSpecifications().size());
  }

  @Test
  public void asksAgainForAFinalAnswerCutAtTheOutputLimit() {
    Configuration config = Mockito.mock(Configuration.class);
    when(config.getAiMaxToolResponseRounds()).thenReturn(1);
    when(config.getAiFinalAnswerMaxOutputTokens()).thenReturn(100);
    GerritChange change = Mockito.mock(GerritChange.class);
    when(change.getFullChangeId()).thenReturn("project~branch~change");
    GitRepoFiles gitRepoFiles = Mockito.mock(GitRepoFiles.class);
    when(gitRepoFiles.getPatchSetFileTree(config, change, null)).thenReturn(List.of());
    String cutAnswer = "Let me think about every file again. {\"replies\": [{\"reply\": \"The ";
    RecordingChatModel model =
        new RecordingChatModel(
            AiMessage.from(List.of(toolRequest("call_1"))), AiMessage.from(cutAnswer));
    model.truncated.add(1);
    String answer = "{\"replies\": []}";
    RecordingChatModel answerModel = new RecordingChatModel(AiMessage.from(answer));

    // No answer format: the request carries a response format (OpenAI), yet the cut JSON is redone
    AiMessage result =
        new LangChainExecutor(
                config, null, List.of(treeToolSpecification()), true, gitRepoFiles, null)
            .execute(model, answerModel, change, new ChangeSetData(0), memory());

    assertEquals(answer, result.text());
    assertEquals(1, answerModel.requests.size());
    ChatRequest reformat = answerModel.requests.getFirst();
    assertEquals(Integer.valueOf(100), reformat.maxOutputTokens());
    String reformatText = ((UserMessage) reformat.messages().getLast()).singleText();
    assertTrue(reformatText.startsWith(LangChainExecutor.REFORMAT_INSTRUCTION));
    assertTrue(reformatText.contains(cutAnswer));
  }

  @Test
  public void keepsAFinalAnswerCutAfterItsJsonObject() {
    Configuration config = Mockito.mock(Configuration.class);
    when(config.getAiMaxToolResponseRounds()).thenReturn(1);
    when(config.getAiFinalAnswerMaxOutputTokens()).thenReturn(100);
    GerritChange change = Mockito.mock(GerritChange.class);
    when(change.getFullChangeId()).thenReturn("project~branch~change");
    GitRepoFiles gitRepoFiles = Mockito.mock(GitRepoFiles.class);
    when(gitRepoFiles.getPatchSetFileTree(config, change, null)).thenReturn(List.of());
    String answer = "{\"replies\": []} And one more remark that was cut";
    RecordingChatModel model =
        new RecordingChatModel(
            AiMessage.from(List.of(toolRequest("call_1"))), AiMessage.from(answer));
    model.truncated.add(1);

    AiMessage result =
        new LangChainExecutor(
                config, null, List.of(treeToolSpecification()), true, gitRepoFiles, null)
            .execute(model, change, memory());

    assertEquals(answer, result.text());
    assertEquals(2, model.requests.size());
  }

  @Test
  public void givesUpAfterTheFinalAnswerAttempts() {
    Configuration config = Mockito.mock(Configuration.class);
    when(config.getAiMaxToolResponseRounds()).thenReturn(1);
    GerritChange change = Mockito.mock(GerritChange.class);
    when(change.getFullChangeId()).thenReturn("project~branch~change");
    GitRepoFiles gitRepoFiles = Mockito.mock(GitRepoFiles.class);
    when(gitRepoFiles.getPatchSetFileTree(config, change, null)).thenReturn(List.of());
    RecordingChatModel model =
        new RecordingChatModel(
            AiMessage.from(List.of(toolRequest("call_1"))),
            AiMessage.from(List.of(toolRequest("call_2"))),
            AiMessage.from(List.of(toolRequest("call_3"))),
            AiMessage.from(List.of(toolRequest("call_4"))),
            AiMessage.from(List.of(toolRequest("call_5"))));

    AiMessage result =
        new LangChainExecutor(
                config, null, List.of(treeToolSpecification()), true, gitRepoFiles, null)
            .execute(model, change, memory());

    assertTrue(result.hasToolExecutionRequests());
    assertEquals(
        2 + LangChainExecutor.MAX_FINAL_ANSWER_ATTEMPTS + LangChainExecutor.MAX_DIGEST_ATTEMPTS,
        model.requests.size());
  }

  @Test
  public void asksWithoutToolsAndWithTheToolResultsWhenTheRejectionRoundCallsToolsAgain() {
    Configuration config = Mockito.mock(Configuration.class);
    when(config.getAiMaxToolResponseRounds()).thenReturn(1);
    GerritChange change = Mockito.mock(GerritChange.class);
    when(change.getFullChangeId()).thenReturn("project~branch~change");
    GitRepoFiles gitRepoFiles = Mockito.mock(GitRepoFiles.class);
    when(gitRepoFiles.getPatchSetFileTree(config, change, null)).thenReturn(List.of());
    RecordingChatModel model =
        new RecordingChatModel(
            AiMessage.from(List.of(toolRequest("call_1"))),
            AiMessage.from(List.of(toolRequest("call_2"))),
            AiMessage.from(List.of(toolRequest("call_3"))));
    RecordingChatModel answerModel = new RecordingChatModel(AiMessage.from("done"));

    AiMessage result =
        new LangChainExecutor(
                config, null, List.of(treeToolSpecification()), true, gitRepoFiles, null)
            .execute(model, answerModel, change, new ChangeSetData(0), memory());

    assertEquals("done", result.text());
    // the rejection round stays on the review model and its tool choice, so it is cached
    assertEquals(3, model.requests.size());
    assertEquals(ToolChoice.AUTO, model.requests.get(2).toolChoice());
    assertTrue(toolResultText(model.requests.get(2).messages(), "call_2").startsWith("REJECTED"));
    // only the digest, a new conversation without tools, goes to the quick-answer model
    assertEquals(1, answerModel.requests.size());
    ChatRequest digest = answerModel.requests.get(0);
    assertTrue(digest.toolSpecifications() == null || digest.toolSpecifications().isEmpty());
    assertTrue(digest.messages().stream().noneMatch(ToolExecutionResultMessage.class::isInstance));
    assertEquals(UserMessage.from("review"), digest.messages().getFirst());
    String digestText = ((UserMessage) digest.messages().getLast()).singleText();
    assertTrue(digestText.startsWith(LangChainExecutor.DIGEST_INSTRUCTION));
    assertTrue(digestText.contains("### tree {}"));
  }

  @Test
  public void fallsBackToTheReviewModelWhenTheQuickModelFails() {
    Configuration config = Mockito.mock(Configuration.class);
    when(config.getAiMaxToolResponseRounds()).thenReturn(1);
    GerritChange change = Mockito.mock(GerritChange.class);
    when(change.getFullChangeId()).thenReturn("project~branch~change");
    GitRepoFiles gitRepoFiles = Mockito.mock(GitRepoFiles.class);
    when(gitRepoFiles.getPatchSetFileTree(config, change, null)).thenReturn(List.of());
    RecordingChatModel model =
        new RecordingChatModel(
            AiMessage.from(List.of(toolRequest("call_1"))),
            AiMessage.from(List.of(toolRequest("call_2"))),
            AiMessage.from(List.of(toolRequest("call_3"))),
            AiMessage.from("done"));
    ChatModel failingModel =
        new ChatModel() {
          @Override
          public ChatResponse chat(ChatRequest request) {
            throw new IllegalArgumentException("thinking level not supported");
          }
        };

    AiMessage result =
        new LangChainExecutor(
                config, null, List.of(treeToolSpecification()), true, gitRepoFiles, null)
            .execute(model, failingModel, change, new ChangeSetData(0), memory());

    assertEquals("done", result.text());
    // tool round, rejection round, then the digest that the quick model failed to answer
    assertEquals(4, model.requests.size());
  }

  @Test
  public void asksAgainWhenTheReplyAfterToolRoundsIsEmpty() {
    Configuration config = Mockito.mock(Configuration.class);
    when(config.getAiMaxToolResponseRounds()).thenReturn(5);
    GerritChange change = Mockito.mock(GerritChange.class);
    when(change.getFullChangeId()).thenReturn("project~branch~change");
    GitRepoFiles gitRepoFiles = Mockito.mock(GitRepoFiles.class);
    when(gitRepoFiles.getPatchSetFileTree(config, change, null)).thenReturn(List.of());
    RecordingChatModel model =
        new RecordingChatModel(
            AiMessage.from(List.of(toolRequest("call_1"))),
            AiMessage.from(" "),
            AiMessage.from("done"));

    AiMessage result =
        new LangChainExecutor(
                config, null, List.of(treeToolSpecification()), true, gitRepoFiles, null)
            .execute(model, change, memory());

    assertEquals("done", result.text());
    assertEquals(3, model.requests.size());
    assertTrue(
        ((UserMessage) model.requests.get(2).messages().getLast())
            .singleText()
            .startsWith(LangChainExecutor.DIGEST_INSTRUCTION));
  }

  @Test
  public void asksAgainWhenTheReplyAfterToolRoundsIsAnEmptyJsonObject() {
    Configuration config = Mockito.mock(Configuration.class);
    when(config.getAiMaxToolResponseRounds()).thenReturn(10);
    GerritChange change = Mockito.mock(GerritChange.class);
    when(change.getFullChangeId()).thenReturn("project~branch~change");
    GitRepoFiles gitRepoFiles = Mockito.mock(GitRepoFiles.class);
    when(gitRepoFiles.getPatchSetFileTree(config, change, null)).thenReturn(List.of());
    RecordingChatModel model =
        new RecordingChatModel(
            AiMessage.from(List.of(toolRequest("call_1"))),
            AiMessage.from("```json\n{}\n```"),
            AiMessage.from("{\"replies\":[]}"));

    AiMessage result =
        new LangChainExecutor(
                config, null, List.of(treeToolSpecification()), true, gitRepoFiles, null)
            .execute(model, change, memory());

    assertEquals("{\"replies\":[]}", result.text());
    assertEquals(3, model.requests.size());
  }

  @Test
  public void asksForTheJsonAnswerAgainWithTheAnswerFormatWhenTheAnswerHasNone() {
    Configuration config = Mockito.mock(Configuration.class);
    when(config.getAiMaxToolResponseRounds()).thenReturn(10);
    GerritChange change = Mockito.mock(GerritChange.class);
    when(change.getFullChangeId()).thenReturn("project~branch~change");
    GitRepoFiles gitRepoFiles = Mockito.mock(GitRepoFiles.class);
    when(gitRepoFiles.getPatchSetFileTree(config, change, null)).thenReturn(List.of());
    String prose = "No tool rounds left, but that's fine. In `f()` `if (p) { return; }` leaks.";
    RecordingChatModel model =
        new RecordingChatModel(
            AiMessage.from(List.of(toolRequest("call_1"))), AiMessage.from(prose));
    RecordingChatModel answerModel =
        new RecordingChatModel(AiMessage.from("{\"replies\":[{\"reply\":\"leak\"}]}"));

    AiMessage result =
        new LangChainExecutor(
                config, null, List.of(treeToolSpecification()), true, gitRepoFiles, null)
            .expectingAnswerFormat(ResponseFormat.JSON)
            .execute(model, answerModel, change, new ChangeSetData(0), memory());

    assertEquals("{\"replies\":[{\"reply\":\"leak\"}]}", result.text());
    assertEquals(1, answerModel.requests.size());
    ChatRequest reformat = answerModel.requests.get(0);
    assertEquals(ResponseFormat.JSON, reformat.responseFormat());
    assertTrue(reformat.toolSpecifications() == null || reformat.toolSpecifications().isEmpty());
    String reformatText = ((UserMessage) reformat.messages().getLast()).singleText();
    assertTrue(reformatText.startsWith(LangChainExecutor.REFORMAT_INSTRUCTION));
    assertTrue(reformatText.contains(prose));
    assertTrue(reformatText.contains("### tree {}"));
  }

  @Test
  public void asksAgainWhenOnlyAnObjectInsideTheBrokenAnswerReads() {
    Configuration config = Mockito.mock(Configuration.class);
    when(config.getAiMaxToolResponseRounds()).thenReturn(10);
    GerritChange change = Mockito.mock(GerritChange.class);
    when(change.getFullChangeId()).thenReturn("project~branch~change");
    GitRepoFiles gitRepoFiles = Mockito.mock(GitRepoFiles.class);
    when(gitRepoFiles.getPatchSetFileTree(config, change, null)).thenReturn(List.of());
    // an unescaped quote breaks the first reply; the second reply object reads on its own
    String broken =
        "{\"replies\":[{\"reply\":\"use \"x\" here\",\"lineNumber\":3},"
            + "{\"reply\":\"ok\",\"lineNumber\":5}],\"changeId\":\"I1\"}";
    String fixed = "{\"replies\":[{\"reply\":\"use 'x' here\"}],\"changeId\":\"I1\"}";
    RecordingChatModel model =
        new RecordingChatModel(
            AiMessage.from(List.of(toolRequest("call_1"))), AiMessage.from(broken));
    RecordingChatModel answerModel = new RecordingChatModel(AiMessage.from(fixed));
    ResponseFormat format =
        ResponseFormat.builder()
            .type(ResponseFormatType.JSON)
            .jsonSchema(
                JsonSchema.builder()
                    .name("replies")
                    .rootElement(
                        JsonObjectSchema.builder()
                            .addProperty(
                                "replies",
                                JsonArraySchema.builder()
                                    .items(
                                        JsonObjectSchema
                                            .builder()
                                            .addStringProperty("reply")
                                            .build())
                                    .build())
                            .addStringProperty("changeId")
                            .required("replies", "changeId")
                            .build())
                    .build())
            .build();

    AiMessage result =
        new LangChainExecutor(
                config, null, List.of(treeToolSpecification()), true, gitRepoFiles, null)
            .expectingAnswerFormat(format)
            .execute(model, answerModel, change, new ChangeSetData(0), memory());

    assertEquals(fixed, result.text());
    assertEquals(1, answerModel.requests.size());
    assertEquals(format, answerModel.requests.get(0).responseFormat());
  }

  @Test
  public void keepsAnAnswerWithAJsonObjectInsideText() {
    Configuration config = Mockito.mock(Configuration.class);
    when(config.getAiMaxToolResponseRounds()).thenReturn(10);
    GerritChange change = Mockito.mock(GerritChange.class);
    when(change.getFullChangeId()).thenReturn("project~branch~change");
    GitRepoFiles gitRepoFiles = Mockito.mock(GitRepoFiles.class);
    when(gitRepoFiles.getPatchSetFileTree(config, change, null)).thenReturn(List.of());
    String answer = "Reasoning first.\n{\"replies\":[{\"reply\":\"leak\"}]}";
    RecordingChatModel model =
        new RecordingChatModel(
            AiMessage.from(List.of(toolRequest("call_1"))), AiMessage.from(answer));

    AiMessage result =
        new LangChainExecutor(
                config, null, List.of(treeToolSpecification()), true, gitRepoFiles, null)
            .expectingAnswerFormat(ResponseFormat.JSON)
            .execute(model, change, memory());

    // the client reads the JSON object out of the text; no second request
    assertEquals(answer, result.text());
    assertEquals(2, model.requests.size());
  }

  @Test
  public void keepsATextAnswerWhenNoAnswerFormatIsExpected() {
    Configuration config = Mockito.mock(Configuration.class);
    when(config.getAiMaxToolResponseRounds()).thenReturn(5);
    RecordingChatModel model = new RecordingChatModel(AiMessage.from("plain text"));

    // the requests carry the response format, so the provider enforces it
    AiMessage result =
        new LangChainExecutor(
                config, ResponseFormat.JSON, List.of(treeToolSpecification()), true, null, null)
            .expectingAnswerFormat(ResponseFormat.JSON)
            .execute(model, Mockito.mock(GerritChange.class), memory());

    assertEquals("plain text", result.text());
    assertEquals(1, model.requests.size());
  }

  @Test
  public void asksAgainWithoutTheAnswerFormatWhenTheProviderRefusesIt() {
    Configuration config = Mockito.mock(Configuration.class);
    when(config.getAiMaxToolResponseRounds()).thenReturn(5);
    List<ChatRequest> answerRequests = new ArrayList<>();
    ChatModel answerModel =
        new ChatModel() {
          @Override
          public ChatResponse chat(ChatRequest request) {
            answerRequests.add(request);
            if (request.responseFormat() != null) {
              throw new IllegalArgumentException("response schema not supported");
            }
            return ChatResponse.builder().aiMessage(AiMessage.from("{\"replies\":[]}")).build();
          }
        };
    RecordingChatModel model = new RecordingChatModel(AiMessage.from("Only prose."));

    AiMessage result =
        new LangChainExecutor(config, null, List.of(treeToolSpecification()), true, null, null)
            .expectingAnswerFormat(ResponseFormat.JSON)
            .execute(
                model,
                answerModel,
                Mockito.mock(GerritChange.class),
                new ChangeSetData(0),
                memory());

    assertEquals("{\"replies\":[]}", result.text());
    assertEquals(2, answerRequests.size());
    assertEquals(1, model.requests.size());
  }

  @Test
  public void keepsAnEmptyReplyWithoutToolRounds() {
    Configuration config = Mockito.mock(Configuration.class);
    when(config.getAiMaxToolResponseRounds()).thenReturn(5);
    RecordingChatModel model = new RecordingChatModel(AiMessage.from(" "));

    AiMessage result =
        new LangChainExecutor(config, null, List.of(treeToolSpecification()), true, null, null)
            .execute(model, Mockito.mock(GerritChange.class), memory());

    assertEquals(" ", result.text());
    assertEquals(1, model.requests.size());
  }

  @Test
  public void asksAgainWhenTheFirstReplyEndedWithoutAnAnswer() {
    Configuration config = Mockito.mock(Configuration.class);
    when(config.getAiMaxToolResponseRounds()).thenReturn(5);
    RecordingChatModel model =
        new RecordingChatModel(AiMessage.builder().build(), AiMessage.from("{\"replies\":[]}"));
    model.endedOther.add(0);

    AiMessage result =
        new LangChainExecutor(config, null, List.of(treeToolSpecification()), true, null, null)
            .execute(model, Mockito.mock(GerritChange.class), memory());

    assertEquals("{\"replies\":[]}", result.text());
    assertEquals(2, model.requests.size());
    assertTrue(
        ((UserMessage) model.requests.get(1).messages().getLast())
            .singleText()
            .startsWith(LangChainExecutor.EMPTY_REPLY_INSTRUCTION));
    assertTrue(model.requests.get(1).toolSpecifications().isEmpty());
  }

  @Test
  public void digestCutsLargeToolResults() {
    String large = "x".repeat(LangChainExecutor.DIGEST_MAX_TOTAL_CHARS);
    List<String> transcript = new ArrayList<>();
    for (int i = 0; i < 10; i++) {
      transcript.add(
          "### grep {}\n" + large.substring(0, LangChainExecutor.DIGEST_MAX_RESULT_CHARS));
    }

    ChatRequest digest =
        LangChainExecutor.buildDigestRequest(List.of(UserMessage.from("review")), transcript);

    String text = ((UserMessage) digest.messages().getLast()).singleText();
    assertTrue(text.length() <= LangChainExecutor.DIGEST_MAX_TOTAL_CHARS + 100);
    assertTrue(text.endsWith("more tool results omitted for size.]"));
  }

  private static ChatMemory memory() {
    ChatMemory memory =
        TokenWindowChatMemory.builder()
            .id("review")
            .maxTokens(100000, new TestTokenCountEstimator())
            .build();
    memory.add(UserMessage.from("review"));
    return memory;
  }

  private static String toolResultText(List<ChatMessage> messages, String id) {
    return messages.stream()
        .filter(ToolExecutionResultMessage.class::isInstance)
        .map(ToolExecutionResultMessage.class::cast)
        .filter(message -> id.equals(message.id()))
        .map(ToolExecutionResultMessage::text)
        .findFirst()
        .orElseThrow();
  }

  @Test
  public void completesToolExchangeAfterReviewIsSuperseded() {
    Configuration config = Mockito.mock(Configuration.class);
    when(config.getAiMaxToolResponseRounds()).thenReturn(3);
    GerritChange change = Mockito.mock(GerritChange.class);
    GitRepoFiles gitRepoFiles = Mockito.mock(GitRepoFiles.class);
    AiRequestCancellation cancellation = new AiRequestCancellation();
    ChangeSetData changeSetData = new ChangeSetData(1);
    changeSetData.setAiRequestCancellation(cancellation);
    RecordingChatModel model =
        new RecordingChatModel(
            AiMessage.from(List.of(toolRequest("call_1"))), AiMessage.from("done")) {
          @Override
          public ChatResponse chat(ChatRequest request) {
            ChatResponse response = super.chat(request);
            cancellation.requestSupersession("Superseded by patch set 2");
            return response;
          }
        };
    ChatMemory memory =
        TokenWindowChatMemory.builder()
            .id("review")
            .maxTokens(1000, new TestTokenCountEstimator())
            .build();
    memory.add(UserMessage.from("review"));

    AiMessage result =
        new LangChainExecutor(
                config, null, List.of(treeToolSpecification()), true, gitRepoFiles, null)
            .execute(model, change, changeSetData, memory);

    assertEquals("done", result.text());
    assertEquals(2, model.requests.size());
    assertTrue(hasToolResult(model.requests.get(1).messages(), "call_1"));
    assertTrue(cancellation.isSupersessionRequested());
  }

  private static ToolExecutionRequest toolRequest(String id) {
    return ToolExecutionRequest.builder().id(id).name("tree").arguments("{}").build();
  }

  private static ToolSpecification treeToolSpecification() {
    return ToolSpecification.builder()
        .name("tree")
        .parameters(JsonObjectSchema.builder().build())
        .build();
  }

  private static boolean hasToolRequest(List<ChatMessage> messages, String id) {
    return messages.stream()
        .filter(AiMessage.class::isInstance)
        .map(AiMessage.class::cast)
        .filter(AiMessage::hasToolExecutionRequests)
        .flatMap(message -> message.toolExecutionRequests().stream())
        .anyMatch(request -> id.equals(request.id()));
  }

  private static boolean hasToolResult(List<ChatMessage> messages, String id, String output) {
    return messages.stream()
        .filter(ToolExecutionResultMessage.class::isInstance)
        .map(ToolExecutionResultMessage.class::cast)
        // the executor appends the tool budget note to the last tool output of a round
        .anyMatch(
            message ->
                id.equals(message.id())
                    && (message.text().equals(output)
                        || message.text().startsWith(output + "\n\n")));
  }

  private static boolean hasToolResult(List<ChatMessage> messages, String id) {
    return messages.stream()
        .filter(ToolExecutionResultMessage.class::isInstance)
        .map(ToolExecutionResultMessage.class::cast)
        .anyMatch(message -> id.equals(message.id()));
  }

  private String readTestResource(String resourceName) throws Exception {
    try (InputStream resource = getClass().getClassLoader().getResourceAsStream(resourceName)) {
      assertNotNull("Test resource should exist: " + resourceName, resource);
      return new String(resource.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static class RecordingChatModel implements ChatModel {
    private final List<AiMessage> responses;
    private final List<ChatRequest> requests = new ArrayList<>();
    private final TokenUsage tokenUsage;
    // Responses (by index) cut at the output limit
    private final java.util.Set<Integer> truncated = new java.util.HashSet<>();
    // Responses (by index) that ended for another reason (Gemini's answer without candidates)
    private final java.util.Set<Integer> endedOther = new java.util.HashSet<>();

    private RecordingChatModel(AiMessage... responses) {
      this(null, responses);
    }

    private RecordingChatModel(TokenUsage tokenUsage, AiMessage... responses) {
      this.responses = List.of(responses);
      this.tokenUsage = tokenUsage;
    }

    @Override
    public ChatResponse chat(ChatRequest request) {
      requests.add(request);
      return ChatResponse.builder()
          .aiMessage(responses.get(requests.size() - 1))
          .tokenUsage(tokenUsage)
          .finishReason(
              truncated.contains(requests.size() - 1)
                  ? dev.langchain4j.model.output.FinishReason.LENGTH
                  : endedOther.contains(requests.size() - 1)
                      ? dev.langchain4j.model.output.FinishReason.OTHER
                      : dev.langchain4j.model.output.FinishReason.STOP)
          .build();
    }
  }

  private static class RecordingMetrics extends ReviewAiMetrics {
    private long nanoUsd;

    @Override
    public void recordAiEstimatedCostNanoUsd(
        String provider, String model, String project, long nanoUsd) {
      this.nanoUsd += nanoUsd;
    }
  }

  private static class TestTokenCountEstimator implements TokenCountEstimator {
    @Override
    public int estimateTokenCountInText(String text) {
      return text == null ? 0 : Math.max(1, text.length());
    }

    @Override
    public int estimateTokenCountInMessage(ChatMessage message) {
      if (message instanceof UserMessage userMessage) {
        return estimateTokenCountInText(userMessage.singleText());
      }
      if (message instanceof AiMessage aiMessage) {
        return estimateTokenCountInText(String.valueOf(aiMessage.toolExecutionRequests()));
      }
      if (message instanceof ToolExecutionResultMessage toolResult) {
        return estimateTokenCountInText(toolResult.text());
      }
      return 1;
    }

    @Override
    public int estimateTokenCountInMessages(Iterable<ChatMessage> messages) {
      int count = 0;
      for (ChatMessage message : messages) {
        count += estimateTokenCountInMessage(message);
      }
      return count;
    }
  }
}
