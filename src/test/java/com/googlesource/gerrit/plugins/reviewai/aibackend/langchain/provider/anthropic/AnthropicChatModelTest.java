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

package com.googlesource.gerrit.plugins.reviewai.aibackend.langchain.provider.anthropic;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.github.tomakehurst.wiremock.junit.WireMockRule;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.googlesource.gerrit.plugins.reviewai.errors.exceptions.AiCreditsExhaustedException;
import com.googlesource.gerrit.plugins.reviewai.localization.SystemMessageFormatter;
import com.googlesource.gerrit.plugins.reviewai.metrics.cost.DetailedTokenUsage;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageDeserializer;
import dev.langchain4j.data.message.ChatMessageSerializer;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.exception.InternalServerException;
import dev.langchain4j.exception.RateLimitException;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.request.ResponseFormat;
import dev.langchain4j.model.chat.request.ResponseFormatType;
import dev.langchain4j.model.chat.request.ToolChoice;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;

public class AnthropicChatModelTest {
  private static final String MESSAGES = "/v1/messages";
  private static final String SYSTEM = "You review code.";
  private static final ToolSpecification GET_CONTENT =
      ToolSpecification.builder()
          .name("get_content")
          .description("Returns a file")
          .parameters(
              JsonObjectSchema.builder()
                  .addStringProperty("path", "The file path")
                  .required("path")
                  .build())
          .build();
  private static final String TOOL_USE_RESPONSE =
      """
      {"id":"msg_1","type":"message","role":"assistant","model":"claude-sonnet-5-5",
       "content":[
         {"type":"thinking","thinking":"","signature":"sig-1"},
         {"type":"text","text":"Reading the file."},
         {"type":"redacted_thinking","data":"redacted-1"},
         {"type":"tool_use","id":"toolu_1","name":"get_content","input":{"path":"src/a.c"}}],
       "stop_reason":"tool_use","stop_sequence":null,
       "usage":{"input_tokens":12,"cache_creation_input_tokens":1000,
                "cache_read_input_tokens":3000,"output_tokens":50}}
      """;
  private static final String ANSWER_RESPONSE =
      """
      {"id":"msg_2","type":"message","role":"assistant","model":"claude-sonnet-5-5",
       "content":[{"type":"thinking","thinking":"","signature":"sig-2"},
                  {"type":"text","text":"{\\"replies\\":[]}"}],
       "stop_reason":"end_turn","stop_sequence":null,
       "usage":{"input_tokens":20,"cache_creation_input_tokens":80,
                "cache_read_input_tokens":4000,"output_tokens":30}}
      """;

  @Rule public WireMockRule wireMock = new WireMockRule(0);

  @Test
  public void endsTheSystemPromptWithTheThinkFirstInstructionWhenEnabled() {
    stub(200, ANSWER_RESPONSE);

    AnthropicChatModel.builder()
        .apiKey("test-key")
        .baseUrl(wireMock.baseUrl())
        .modelName("claude-sonnet-5-5")
        .effort(BetaOutputConfig.Effort.HIGH)
        .maxTokens(32000)
        .thinkFirst(true)
        .timeout(Duration.ofSeconds(10))
        .maxRetries(0)
        .build()
        .chat(toolRequest(ToolChoice.AUTO, conversation()));

    JsonArray system = lastBody().getAsJsonArray("system");
    assertEquals(2, system.size());
    assertEquals(SYSTEM, system.get(0).getAsJsonObject().get("text").getAsString());
    JsonObject last = system.get(1).getAsJsonObject();
    assertEquals(AnthropicChatModel.THINK_FIRST_INSTRUCTION, last.get("text").getAsString());
    assertEquals("ephemeral", last.getAsJsonObject("cache_control").get("type").getAsString());
  }

  @Test
  public void mapsSystemUserToolsAndCachingWithoutSamplingParameters() {
    stub(200, ANSWER_RESPONSE);

    model("claude-sonnet-5-5").chat(toolRequest(ToolChoice.AUTO, conversation()));

    JsonObject body = lastBody();
    assertEquals("claude-sonnet-5-5", body.get("model").getAsString());
    assertEquals(16000, body.get("max_tokens").getAsInt());
    assertFalse(body.has("temperature"));
    assertFalse(body.has("top_p"));
    assertFalse(body.has("top_k"));
    assertFalse(body.has("thinking"));
    assertEquals("ephemeral", body.getAsJsonObject("cache_control").get("type").getAsString());

    JsonArray system = body.getAsJsonArray("system");
    assertEquals(1, system.size());
    assertEquals(SYSTEM, system.get(0).getAsJsonObject().get("text").getAsString());
    assertEquals(
        "ephemeral",
        system.get(0).getAsJsonObject().getAsJsonObject("cache_control").get("type").getAsString());

    JsonObject tool = body.getAsJsonArray("tools").get(0).getAsJsonObject();
    assertEquals("get_content", tool.get("name").getAsString());
    assertEquals("Returns a file", tool.get("description").getAsString());
    JsonObject schema = tool.getAsJsonObject("input_schema");
    assertEquals("object", schema.get("type").getAsString());
    assertEquals(
        "string",
        schema.getAsJsonObject("properties").getAsJsonObject("path").get("type").getAsString());
    assertEquals("path", schema.getAsJsonArray("required").get(0).getAsString());
    assertEquals("auto", body.getAsJsonObject("tool_choice").get("type").getAsString());
    assertEquals("medium", body.getAsJsonObject("output_config").get("effort").getAsString());
    assertFalse(body.getAsJsonObject("output_config").has("format"));

    JsonArray messages = body.getAsJsonArray("messages");
    assertEquals(3, messages.size());
    assertEquals("user", role(messages, 0));
    assertEquals(
        "Review this.", content(messages, 0).get(0).getAsJsonObject().get("text").getAsString());
    assertEquals("assistant", role(messages, 1));
    JsonArray assistant = content(messages, 1);
    assertEquals("text", type(assistant, 0));
    assertEquals("tool_use", type(assistant, 1));
    assertEquals("toolu_0", assistant.get(1).getAsJsonObject().get("id").getAsString());
    assertEquals(
        "README",
        assistant.get(1).getAsJsonObject().getAsJsonObject("input").get("path").getAsString());
    // the two tool results of one round go into one user message
    assertEquals("user", role(messages, 2));
    JsonArray results = content(messages, 2);
    assertEquals(2, results.size());
    assertEquals("tool_result", type(results, 0));
    assertEquals("toolu_0", results.get(0).getAsJsonObject().get("tool_use_id").getAsString());
    assertEquals("readme text", results.get(0).getAsJsonObject().get("content").getAsString());
    assertEquals("(no output)", results.get(1).getAsJsonObject().get("content").getAsString());
  }

  @Test
  public void sendsASingleShotRequestWithoutCacheBreakpoints() {
    stub(200, ANSWER_RESPONSE);

    model("claude-sonnet-5-5")
        .chat(
            ChatRequest.builder()
                .messages(SystemMessage.from(SYSTEM), UserMessage.from("Classify this."))
                .build());

    JsonObject body = lastBody();
    assertFalse(body.has("cache_control"));
    JsonObject system = body.getAsJsonArray("system").get(0).getAsJsonObject();
    assertEquals(SYSTEM, system.get("text").getAsString());
    assertFalse(system.has("cache_control"));
  }

  @Test
  public void cachesALaterChatTurnWithoutTools() {
    stub(200, ANSWER_RESPONSE);

    model("claude-sonnet-5-5")
        .chat(
            ChatRequest.builder()
                .messages(
                    SystemMessage.from(SYSTEM),
                    UserMessage.from("First question"),
                    AiMessage.from("First answer"),
                    UserMessage.from("Second question"))
                .build());

    JsonObject body = lastBody();
    assertEquals("ephemeral", body.getAsJsonObject("cache_control").get("type").getAsString());
    assertTrue(body.getAsJsonArray("system").get(0).getAsJsonObject().has("cache_control"));
  }

  @Test
  public void mapsRequiredToolChoiceToAutoAndNoneToNone() {
    stub(200, ANSWER_RESPONSE);

    model("claude-opus-5-5").chat(toolRequest(ToolChoice.REQUIRED, conversation()));
    assertEquals("auto", lastBody().getAsJsonObject("tool_choice").get("type").getAsString());

    model("claude-opus-5-5").chat(toolRequest(ToolChoice.NONE, conversation()));
    assertEquals("none", lastBody().getAsJsonObject("tool_choice").get("type").getAsString());
  }

  @Test
  public void sendsTheConfiguredEffort() {
    stub(200, ANSWER_RESPONSE);

    AnthropicChatModel.builder()
        .apiKey("test-key")
        .baseUrl(wireMock.baseUrl())
        .modelName("claude-opus-5-5")
        .effort(BetaOutputConfig.Effort.XHIGH)
        .maxTokens(32000)
        .maxRetries(0)
        .build()
        .chat(UserMessage.from("Hi"));

    JsonObject body = lastBody();
    assertEquals("xhigh", body.getAsJsonObject("output_config").get("effort").getAsString());
    assertEquals(32000, body.get("max_tokens").getAsInt());
    assertFalse(body.has("tools"));
    assertFalse(body.has("tool_choice"));
  }

  @Test
  public void enablesTheServerSideFallbackOnOpusAndSonnetOnly() {
    stub(200, ANSWER_RESPONSE);

    model("claude-sonnet-5-5").chat(UserMessage.from("Hi"));
    LoggedRequest sonnet = lastRequest();
    assertEquals(
        "default",
        JsonParser.parseString(sonnet.getBodyAsString())
            .getAsJsonObject()
            .get("fallbacks")
            .getAsString());
    assertTrue(sonnet.getHeader("anthropic-beta").contains("server-side-fallback-2026-07-01"));

    model("claude-sonnet-5-6").chat(UserMessage.from("Hi"));
    assertTrue(lastBody().has("fallbacks"));

    model("claude-haiku-5-5").chat(UserMessage.from("Hi"));
    LoggedRequest haiku = lastRequest();
    assertFalse(JsonParser.parseString(haiku.getBodyAsString()).getAsJsonObject().has("fallbacks"));
    assertFalse(haiku.containsHeader("anthropic-beta"));

    AnthropicChatModel.builder()
        .apiKey("test-key")
        .baseUrl(wireMock.baseUrl())
        .modelName("claude-opus-5-5")
        .serverSideFallback(false)
        .maxRetries(0)
        .build()
        .chat(UserMessage.from("Hi"));
    assertFalse(lastBody().has("fallbacks"));
  }

  @Test
  public void mapsTextToolCallsThinkingAndUsage() {
    stub(200, TOOL_USE_RESPONSE);

    ChatResponse response =
        model("claude-sonnet-5-5")
            .chat(toolRequest(ToolChoice.AUTO, List.of(UserMessage.from("Review this."))));

    AiMessage ai = response.aiMessage();
    assertEquals("Reading the file.", ai.text());
    assertEquals(1, ai.toolExecutionRequests().size());
    ToolExecutionRequest call = ai.toolExecutionRequests().getFirst();
    assertEquals("toolu_1", call.id());
    assertEquals("get_content", call.name());
    assertEquals("{\"path\":\"src/a.c\"}", call.arguments());
    assertEquals(FinishReason.TOOL_EXECUTION, response.finishReason());
    assertEquals("claude-sonnet-5-5", response.modelName());

    DetailedTokenUsage usage = (DetailedTokenUsage) response.tokenUsage();
    assertEquals(Integer.valueOf(4012), usage.inputTokenCount());
    assertEquals(Integer.valueOf(50), usage.outputTokenCount());
    assertEquals(Integer.valueOf(4062), usage.totalTokenCount());
    assertEquals(Integer.valueOf(3000), usage.cachedInputTokenCount());
    assertEquals(Integer.valueOf(1000), usage.cacheWriteTokenCount());
  }

  @Test
  public void sendsThinkingBlocksBackUnchangedInTheToolLoop() {
    wireMock.stubFor(
        post(urlEqualTo(MESSAGES))
            .inScenario("loop")
            .whenScenarioStateIs(Scenario.STARTED)
            .willReturn(json(200, TOOL_USE_RESPONSE))
            .willSetStateTo("answer"));
    wireMock.stubFor(
        post(urlEqualTo(MESSAGES))
            .inScenario("loop")
            .whenScenarioStateIs("answer")
            .willReturn(json(200, ANSWER_RESPONSE)));
    AnthropicChatModel model = model("claude-sonnet-5-5");

    List<ChatMessage> messages = new ArrayList<>();
    messages.add(SystemMessage.from(SYSTEM));
    messages.add(UserMessage.from("Review this."));
    AiMessage first = model.chat(toolRequest(ToolChoice.AUTO, messages)).aiMessage();
    // the plugin's chat memory stores the messages as JSON
    AiMessage stored =
        (AiMessage)
            ChatMessageDeserializer.messageFromJson(ChatMessageSerializer.messageToJson(first));
    messages.add(stored);
    messages.add(
        ToolExecutionResultMessage.from(stored.toolExecutionRequests().getFirst(), "int a;"));
    model.chat(toolRequest(ToolChoice.AUTO, messages));

    JsonObject second = lastBody();
    // byte-stable prefix: the same system prompt and tools as the first request
    JsonObject firstBody = bodies().getFirst();
    assertEquals(firstBody.get("system"), second.get("system"));
    assertEquals(firstBody.get("tools"), second.get("tools"));

    JsonArray assistant = content(second.getAsJsonArray("messages"), 1);
    assertEquals(4, assistant.size());
    assertEquals("thinking", type(assistant, 0));
    assertEquals("sig-1", assistant.get(0).getAsJsonObject().get("signature").getAsString());
    assertEquals("", assistant.get(0).getAsJsonObject().get("thinking").getAsString());
    assertEquals("text", type(assistant, 1));
    assertEquals("redacted_thinking", type(assistant, 2));
    assertEquals("redacted-1", assistant.get(2).getAsJsonObject().get("data").getAsString());
    assertEquals("tool_use", type(assistant, 3));
    assertEquals("toolu_1", assistant.get(3).getAsJsonObject().get("id").getAsString());
  }

  @Test
  public void leavesOutTheThinkingOfEarlierTurnsOnly() {
    stub(200, TOOL_USE_RESPONSE);
    AnthropicChatModel model = model("claude-sonnet-5-5");
    AiMessage earlier = model.chat(UserMessage.from("First question")).aiMessage();
    AiMessage current = model.chat(UserMessage.from("Second question")).aiMessage();
    stub(200, ANSWER_RESPONSE);

    List<ChatMessage> messages =
        List.of(
            SystemMessage.from(SYSTEM),
            UserMessage.from("First question"),
            earlier,
            ToolExecutionResultMessage.from(earlier.toolExecutionRequests().getFirst(), "x"),
            AiMessage.from("Earlier answer"),
            UserMessage.from("Second question"),
            current,
            ToolExecutionResultMessage.from(current.toolExecutionRequests().getFirst(), "y"));
    model.chat(toolRequest(ToolChoice.AUTO, messages));

    JsonArray sent = lastBody().getAsJsonArray("messages");
    JsonArray earlierTurn = content(sent, 1);
    assertEquals(List.of("text", "tool_use"), types(earlierTurn));
    JsonArray currentTurn = content(sent, 5);
    assertEquals(List.of("thinking", "text", "redacted_thinking", "tool_use"), types(currentTurn));
  }

  @Test
  public void startsTheConversationAtTheFirstUserMessage() {
    stub(200, ANSWER_RESPONSE);

    model("claude-sonnet-5-5")
        .chat(
            List.of(
                SystemMessage.from(SYSTEM),
                AiMessage.from("An answer whose question was evicted"),
                UserMessage.from("Question"),
                UserMessage.from("[digest] tool results")));

    JsonArray messages = lastBody().getAsJsonArray("messages");
    assertEquals(1, messages.size());
    assertEquals("user", role(messages, 0));
    assertEquals(2, content(messages, 0).size());
  }

  @Test
  public void usesTheJsonSchemaFormatOnlyWithoutTools() {
    stub(200, ANSWER_RESPONSE);
    ResponseFormat format =
        ResponseFormat.builder()
            .type(ResponseFormatType.JSON)
            .jsonSchema(
                JsonSchema.builder()
                    .name("replies")
                    .rootElement(
                        JsonObjectSchema.builder()
                            .addStringProperty("reply")
                            .required("reply")
                            .build())
                    .build())
            .build();

    model("claude-sonnet-5-5")
        .chat(
            ChatRequest.builder()
                .messages(UserMessage.from("Answer"))
                .responseFormat(format)
                .build());
    JsonObject outputFormat = lastBody().getAsJsonObject("output_config").getAsJsonObject("format");
    assertEquals("json_schema", outputFormat.get("type").getAsString());
    JsonObject schema = outputFormat.getAsJsonObject("schema");
    assertEquals("object", schema.get("type").getAsString());
    assertEquals(false, schema.get("additionalProperties").getAsBoolean());
    assertTrue(schema.getAsJsonObject("properties").has("reply"));

    model("claude-sonnet-5-5")
        .chat(
            ChatRequest.builder()
                .messages(UserMessage.from("Answer"))
                .parameters(
                    ChatRequestParameters.builder()
                        .toolSpecifications(GET_CONTENT)
                        .responseFormat(format)
                        .build())
                .build());
    assertFalse(lastBody().getAsJsonObject("output_config").has("format"));
  }

  @Test
  public void returnsNoAnswerOnARefusal() {
    stub(
        200,
        """
        {"id":"msg_3","type":"message","role":"assistant","model":"claude-opus-5-5",
         "content":[{"type":"text","text":"partial"}],
         "stop_reason":"refusal","stop_sequence":null,
         "stop_details":{"type":"refusal","category":"cyber","explanation":"declined"},
         "usage":{"input_tokens":100,"output_tokens":3}}
        """);

    ChatResponse response = model("claude-opus-5-5").chat(UserMessage.from("Hi"));

    assertNull(response.aiMessage().text());
    assertFalse(response.aiMessage().hasToolExecutionRequests());
    assertEquals(FinishReason.CONTENT_FILTER, response.finishReason());
    assertEquals(Integer.valueOf(100), response.tokenUsage().inputTokenCount());
  }

  @Test
  public void returnsNoAnswerWhenTheSchemaWasNotMatched() {
    stub(
        200,
        """
        {"id":"msg_6","type":"message","role":"assistant","model":"claude-sonnet-5-6",
         "content":[{"type":"text","text":"{\\"replies\\":[{\\"reply\\":\\"cut"}],
         "stop_reason":"schema_enforcement_failed","stop_sequence":null,
         "usage":{"input_tokens":100,"output_tokens":30}}
        """);

    ChatResponse response = model("claude-sonnet-5-6").chat(UserMessage.from("Hi"));

    assertNull(response.aiMessage().text());
    assertFalse(response.aiMessage().hasToolExecutionRequests());
    assertEquals(Integer.valueOf(30), response.tokenUsage().outputTokenCount());
  }

  @Test
  public void sendsTheFallbackMarkerBackInTheToolLoop() {
    stub(
        200,
        """
        {"id":"msg_7","type":"message","role":"assistant","model":"claude-opus-5-5",
         "content":[{"type":"thinking","thinking":"","signature":"sig-1"},
                    {"type":"fallback","from":{"model":"claude-opus-5-6"},
                     "to":{"model":"claude-opus-5-5"}},
                    {"type":"tool_use","id":"toolu_1","name":"get_content",
                     "input":{"path":"src/a.c"}}],
         "stop_reason":"tool_use","stop_sequence":null,
         "usage":{"input_tokens":10,"output_tokens":2}}
        """);
    AnthropicChatModel model = model("claude-opus-5-6");
    List<ChatMessage> messages = new ArrayList<>(List.of(UserMessage.from("Review this.")));
    AiMessage first = model.chat(toolRequest(ToolChoice.AUTO, messages)).aiMessage();
    messages.add(first);
    messages.add(
        ToolExecutionResultMessage.from(first.toolExecutionRequests().getFirst(), "int a;"));

    model.chat(toolRequest(ToolChoice.AUTO, messages));

    JsonArray assistant = content(lastBody().getAsJsonArray("messages"), 1);
    assertEquals(3, assistant.size());
    assertEquals("thinking", type(assistant, 0));
    assertEquals("fallback", type(assistant, 1));
    assertEquals("tool_use", type(assistant, 2));
  }

  @Test
  public void keepsTheTextAndDropsACutOffToolCallAtMaxTokens() {
    stub(
        200,
        """
        {"id":"msg_4","type":"message","role":"assistant","model":"claude-haiku-5-5",
         "content":[{"type":"text","text":"{\\"replies\\":["},
                    {"type":"tool_use","id":"toolu_9","name":"get_content","input":{}}],
         "stop_reason":"max_tokens","stop_sequence":null,
         "usage":{"input_tokens":100,"output_tokens":16000}}
        """);

    ChatResponse response = model("claude-haiku-5-5").chat(UserMessage.from("Hi"));

    assertEquals("{\"replies\":[", response.aiMessage().text());
    assertFalse(response.aiMessage().hasToolExecutionRequests());
    assertEquals(FinishReason.LENGTH, response.finishReason());
  }

  @Test
  public void readsAnAnswerServedByTheFallbackModel() {
    stub(
        200,
        """
        {"id":"msg_5","type":"message","role":"assistant","model":"claude-opus-4-8",
         "content":[{"type":"fallback","from":{"model":"claude-opus-5-5"},
                     "to":{"model":"claude-opus-4-8"}},
                    {"type":"text","text":"ok"}],
         "stop_reason":"end_turn","stop_sequence":null,
         "usage":{"input_tokens":10,"output_tokens":2,
                  "iterations":[
                    {"type":"message","input_tokens":10,"output_tokens":0,
                     "cache_read_input_tokens":0,"cache_creation_input_tokens":0},
                    {"type":"fallback_message","model":"claude-opus-4-8","input_tokens":10,
                     "output_tokens":2,"cache_read_input_tokens":0,
                     "cache_creation_input_tokens":0}]}}
        """);

    ChatResponse response = model("claude-opus-5-5").chat(UserMessage.from("Hi"));

    assertEquals("ok", response.aiMessage().text());
    assertEquals("claude-opus-4-8", response.modelName());
    assertEquals(FinishReason.STOP, response.finishReason());
  }

  @Test
  public void mapsRateLimitsToTheServiceUnavailableMessage() {
    stub(429, error("rate_limit_error", "Number of request tokens has exceeded your limit."));

    RuntimeException e =
        assertThrows(
            RuntimeException.class, () -> model("claude-sonnet-5-5").chat(UserMessage.from("Hi")));

    assertTrue(e instanceof RateLimitException);
    assertEquals(
        "message.ai.service.unavailable", SystemMessageFormatter.getAiFailureMessageKey(e));
  }

  @Test
  public void mapsOverloadedToTheServiceUnavailableMessage() {
    stub(529, error("overloaded_error", "Overloaded"));

    RuntimeException e =
        assertThrows(
            RuntimeException.class, () -> model("claude-sonnet-5-5").chat(UserMessage.from("Hi")));

    assertTrue(e instanceof InternalServerException);
    assertEquals(
        "message.ai.service.unavailable",
        SystemMessageFormatter.getAiFailureMessageKey(new RuntimeException(e)));
  }

  @Test
  public void mapsALowCreditBalanceToItsOwnMessage() {
    stub(
        400,
        error(
            "invalid_request_error",
            "Your credit balance is too low to access the Anthropic API. Please go to Plans &"
                + " Billing to upgrade or purchase credits."));

    RuntimeException e =
        assertThrows(
            RuntimeException.class, () -> model("claude-sonnet-5-5").chat(UserMessage.from("Hi")));

    assertTrue(e instanceof AiCreditsExhaustedException);
    assertEquals(
        "message.ai.credits.exhausted",
        SystemMessageFormatter.getAiFailureMessageKey(new RuntimeException(e)));
  }

  @Test
  public void keepsOtherBadRequestsGeneric() {
    stub(400, error("invalid_request_error", "messages: roles must alternate"));

    RuntimeException e =
        assertThrows(
            RuntimeException.class, () -> model("claude-sonnet-5-5").chat(UserMessage.from("Hi")));

    assertFalse(e instanceof AiCreditsExhaustedException);
    assertFalse(e instanceof RateLimitException);
    assertTrue(e.getMessage().contains("roles must alternate"));
    assertEquals(
        "message.openai.connection.error", SystemMessageFormatter.getAiFailureMessageKey(e));
  }

  @Test
  public void sendsTheApiKeyToTheConfiguredEndpoint() {
    stub(200, ANSWER_RESPONSE);

    model("claude-sonnet-5-5").chat(UserMessage.from("Hi"));

    // anthropic-java 3.x sends a static API key as a bearer token
    assertEquals("Bearer test-key", lastRequest().getHeader("Authorization"));
    assertNotNull(lastRequest().getHeader("anthropic-version"));
  }

  private AnthropicChatModel model(String modelName) {
    return AnthropicChatModel.builder()
        .apiKey("test-key")
        .baseUrl(wireMock.baseUrl())
        .modelName(modelName)
        .effort(BetaOutputConfig.Effort.MEDIUM)
        .maxTokens(16000)
        .timeout(Duration.ofSeconds(10))
        .maxRetries(0)
        .build();
  }

  private static List<ChatMessage> conversation() {
    ToolExecutionRequest first =
        ToolExecutionRequest.builder()
            .id("toolu_0")
            .name("get_content")
            .arguments("{\"path\":\"README\"}")
            .build();
    ToolExecutionRequest second =
        ToolExecutionRequest.builder()
            .id("toolu_00")
            .name("get_content")
            .arguments("{\"path\":\"empty\"}")
            .build();
    return List.of(
        SystemMessage.from(SYSTEM),
        UserMessage.from("Review this."),
        AiMessage.from("Let me look.", List.of(first, second)),
        ToolExecutionResultMessage.from(first, "readme text"),
        ToolExecutionResultMessage.from(second, ""));
  }

  private static ChatRequest toolRequest(ToolChoice toolChoice, List<ChatMessage> messages) {
    return ChatRequest.builder()
        .messages(messages)
        .parameters(
            ChatRequestParameters.builder()
                .toolSpecifications(GET_CONTENT)
                .toolChoice(toolChoice)
                .build())
        .build();
  }

  private void stub(int status, String body) {
    wireMock.stubFor(post(urlEqualTo(MESSAGES)).willReturn(json(status, body)));
  }

  private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder json(
      int status, String body) {
    return aResponse()
        .withStatus(status)
        .withHeader("Content-Type", "application/json")
        .withBody(body);
  }

  private static String error(String type, String message) {
    JsonObject error = new JsonObject();
    error.addProperty("type", type);
    error.addProperty("message", message);
    JsonObject root = new JsonObject();
    root.addProperty("type", "error");
    root.add("error", error);
    return root.toString();
  }

  private LoggedRequest lastRequest() {
    List<LoggedRequest> requests = wireMock.findAll(postRequestedFor(urlEqualTo(MESSAGES)));
    return requests.getLast();
  }

  private List<JsonObject> bodies() {
    return wireMock.findAll(postRequestedFor(urlEqualTo(MESSAGES))).stream()
        .map(request -> JsonParser.parseString(request.getBodyAsString()).getAsJsonObject())
        .toList();
  }

  private JsonObject lastBody() {
    return JsonParser.parseString(lastRequest().getBodyAsString()).getAsJsonObject();
  }

  private static String role(JsonArray messages, int index) {
    return messages.get(index).getAsJsonObject().get("role").getAsString();
  }

  private static JsonArray content(JsonArray messages, int index) {
    return messages.get(index).getAsJsonObject().getAsJsonArray("content");
  }

  private static String type(JsonArray blocks, int index) {
    return blocks.get(index).getAsJsonObject().get("type").getAsString();
  }

  private static List<String> types(JsonArray blocks) {
    List<String> types = new ArrayList<>();
    blocks.forEach(block -> types.add(block.getAsJsonObject().get("type").getAsString()));
    return types;
  }
}
