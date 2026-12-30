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

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.core.JsonValue;
import com.anthropic.core.ObjectMappers;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.BetaCacheControlEphemeral;
import com.anthropic.models.beta.messages.BetaContentBlock;
import com.anthropic.models.beta.messages.BetaContentBlockParam;
import com.anthropic.models.beta.messages.BetaJsonOutputFormat;
import com.anthropic.models.beta.messages.BetaMessage;
import com.anthropic.models.beta.messages.BetaMessageParam;
import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.anthropic.models.beta.messages.BetaRefusalStopDetails;
import com.anthropic.models.beta.messages.BetaStopReason;
import com.anthropic.models.beta.messages.BetaTextBlockParam;
import com.anthropic.models.beta.messages.BetaTool;
import com.anthropic.models.beta.messages.BetaToolChoiceAuto;
import com.anthropic.models.beta.messages.BetaToolChoiceNone;
import com.anthropic.models.beta.messages.BetaToolResultBlockParam;
import com.anthropic.models.beta.messages.BetaToolUseBlock;
import com.anthropic.models.beta.messages.BetaToolUseBlockParam;
import com.anthropic.models.beta.messages.BetaUsage;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.googlesource.gerrit.plugins.reviewai.metrics.cost.DetailedTokenUsage;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.internal.JsonSchemaElementUtils;
import dev.langchain4j.model.ModelProvider;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.request.DefaultChatRequestParameters;
import dev.langchain4j.model.chat.request.ResponseFormat;
import dev.langchain4j.model.chat.request.ResponseFormatType;
import dev.langchain4j.model.chat.request.ToolChoice;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;

/**
 * A LangChain4j {@link ChatModel} on the official Anthropic Java SDK (Messages API, beta namespace
 * for the server-side refusal fallback), so the plugin's tool loop runs unchanged on Claude.
 *
 * <p>What the adapter does for the plugin's requests:
 *
 * <ul>
 *   <li>Never sends temperature, top_p or top_k (Claude 5.5 models reject them) nor {@code
 *       thinking} (adaptive thinking is the default); the depth is {@code output_config.effort}.
 *   <li>{@code tool_choice} is {@code auto} or {@code none}: forced tool use ({@code any}/{@code
 *       tool}) is a 400 on Opus 5.5 and Sonnet 5.5, so LangChain4j's REQUIRED maps to auto.
 *   <li>Each assistant turn keeps its content blocks (thinking with signature, redacted thinking,
 *       text, tool calls) in the {@link AiMessage} attribute {@value #CONTENT_ATTRIBUTE} and sends
 *       them back unchanged in the tool loop. Thinking blocks of turns before the last user message
 *       are left out (a leading run of thinking blocks may be removed; edits elsewhere invalidate
 *       them), so the plugin's history eviction cannot make the API reject a request.
 *   <li>Prompt caching: an explicit breakpoint on the system prompt plus top-level automatic
 *       caching for the growing conversation; the tool definitions are rendered in the order given.
 *   <li>A JSON schema response format becomes {@code output_config.format} on requests without
 *       tools; with tools the answer is read from the text.
 * </ul>
 */
@Slf4j
public class AnthropicChatModel implements ChatModel {
  /** Not yet a constant of the SDK. */
  private static final String SCHEMA_ENFORCEMENT_FAILED = "schema_enforcement_failed";

  static final String CONTENT_ATTRIBUTE = "anthropic.content";
  private static final JsonMapper JSON_MAPPER = ObjectMappers.jsonMapper();
  private static final String EMPTY_TOOL_RESULT = "(no output)";

  static final String THINK_FIRST_INSTRUCTION = "Think the problem through before you answer.";

  private final String apiKey;
  private final String baseUrl;
  private final String modelName;
  private final BetaOutputConfig.Effort effort;
  private final long maxTokens;
  private final boolean serverSideFallback;
  private final boolean thinkFirst;
  private final Duration timeout;
  private final int maxRetries;
  private final ChatRequestParameters defaultRequestParameters;

  private AnthropicChatModel(Builder builder) {
    this.apiKey = builder.apiKey;
    this.baseUrl = builder.baseUrl;
    this.modelName = builder.modelName;
    this.effort = builder.effort;
    this.thinkFirst = builder.thinkFirst;
    this.maxTokens = builder.maxTokens;
    this.serverSideFallback = builder.serverSideFallback;
    this.timeout = builder.timeout;
    this.maxRetries = builder.maxRetries;
    this.defaultRequestParameters =
        DefaultChatRequestParameters.builder()
            .modelName(modelName)
            .maxOutputTokens((int) Math.min(Integer.MAX_VALUE, maxTokens))
            .build();
  }

  public static Builder builder() {
    return new Builder();
  }

  String modelName() {
    return modelName;
  }

  BetaOutputConfig.Effort effort() {
    return effort;
  }

  @Override
  public ChatResponse doChat(ChatRequest chatRequest) {
    MessageCreateParams params = toParams(chatRequest);
    if (log.isDebugEnabled()) {
      log.debug("Anthropic LangChain request: {}", toJson(params._body()));
    }
    AnthropicClient client = createClient();
    try {
      return toChatResponse(client.beta().messages().create(params));
    } catch (RuntimeException e) {
      throw AnthropicErrors.translate(e, params.model().asString(), baseUrl);
    } finally {
      client.close();
    }
  }

  @Override
  public ChatRequestParameters defaultRequestParameters() {
    return defaultRequestParameters;
  }

  @Override
  public ModelProvider provider() {
    return ModelProvider.ANTHROPIC;
  }

  private AnthropicClient createClient() {
    return AnthropicOkHttpClient.builder()
        .apiKey(apiKey)
        .baseUrl(baseUrl)
        .timeout(timeout)
        .maxRetries(maxRetries)
        .build();
  }

  MessageCreateParams toParams(ChatRequest chatRequest) {
    String model = chatRequest.modelName() != null ? chatRequest.modelName() : modelName;
    long requestMaxTokens =
        chatRequest.maxOutputTokens() != null ? chatRequest.maxOutputTokens() : maxTokens;
    MessageCreateParams.Builder builder =
        MessageCreateParams.builder().model(model).maxTokens(requestMaxTokens);
    List<ToolSpecification> tools = chatRequest.toolSpecifications();
    boolean hasTools = tools != null && !tools.isEmpty();
    // A cache write costs 1.25x the input price and pays off only when a later request reads it:
    // a tool round or a later chat turn. A single-shot request (no tools, no earlier answer) is
    // never continued, so it is sent without breakpoints.
    boolean cached = hasTools || continuesConversation(chatRequest.messages());
    if (cached) {
      // Automatic caching: the breakpoint moves to the last cacheable block, so each tool round
      // reads the prefix the previous one wrote.
      builder.cacheControl(BetaCacheControlEphemeral.builder().build());
    }

    List<BetaTextBlockParam> system = new ArrayList<>();
    builder.messages(toMessageParams(chatRequest.messages(), system));
    if (thinkFirst && !system.isEmpty()) {
      // Anthropic's advice for JSON answers that need working out: without it Sonnet 5.5 at
      // medium effort answered reviews with no thinking and no tool calls.
      system.add(BetaTextBlockParam.builder().text(THINK_FIRST_INSTRUCTION).build());
    }
    if (!system.isEmpty()) {
      if (cached) {
        // A breakpoint of its own on the system prompt (with the tools before it), which stays a
        // read point whatever happens later in the conversation.
        int last = system.size() - 1;
        system.set(
            last,
            system.get(last).toBuilder()
                .cacheControl(BetaCacheControlEphemeral.builder().build())
                .build());
      }
      builder.systemOfBetaTextBlockParams(system);
    }

    if (hasTools) {
      for (ToolSpecification tool : tools) {
        builder.addTool(toTool(tool));
      }
      if (chatRequest.toolChoice() == ToolChoice.NONE) {
        builder.toolChoice(BetaToolChoiceNone.builder().build());
      } else {
        // REQUIRED included: forced tool use is a 400 on Opus 5.5 and Sonnet 5.5.
        builder.toolChoice(BetaToolChoiceAuto.builder().build());
      }
    }

    BetaOutputConfig.Builder outputConfig = BetaOutputConfig.builder();
    boolean outputConfigUsed = false;
    if (effort != null) {
      outputConfig.effort(effort);
      outputConfigUsed = true;
    }
    if (!hasTools) {
      BetaJsonOutputFormat format = toOutputFormat(chatRequest.responseFormat());
      if (format != null) {
        outputConfig.format(format);
        outputConfigUsed = true;
      }
    }
    if (outputConfigUsed) {
      builder.outputConfig(outputConfig.build());
    }

    if (serverSideFallback && supportsServerSideFallback(model)) {
      builder.fallbacksDefault().addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01);
    }
    return builder.build();
  }

  /** Whether the messages hold an earlier answer: a tool round or a later turn of a chat. */
  static boolean continuesConversation(List<ChatMessage> messages) {
    return messages != null && messages.stream().anyMatch(AiMessage.class::isInstance);
  }

  /**
   * Opus 5.x, Sonnet 5.5 and later, and Fable 5.x have a server-side refusal fallback; Haiku has
   * none, and neither has the first Sonnet 5.
   */
  static boolean supportsServerSideFallback(String model) {
    return model != null
        && (model.startsWith("claude-opus-5")
            || model.startsWith("claude-sonnet-5-")
            || model.startsWith("claude-fable-5"));
  }

  /**
   * The messages in Anthropic's shape: system messages go to {@code system}, consecutive messages
   * of the same role are merged (tool results of one round, a digest request after the review
   * request) and the conversation starts with the first user message.
   */
  private List<BetaMessageParam> toMessageParams(
      List<ChatMessage> messages, List<BetaTextBlockParam> system) {
    int lastUserMessage = -1;
    for (int i = 0; i < messages.size(); i++) {
      if (messages.get(i) instanceof UserMessage) {
        lastUserMessage = i;
      }
    }

    List<BetaMessageParam> params = new ArrayList<>();
    BetaMessageParam.Role currentRole = null;
    List<BetaContentBlockParam> currentBlocks = new ArrayList<>();
    boolean started = false;
    for (int i = 0; i < messages.size(); i++) {
      ChatMessage message = messages.get(i);
      if (message instanceof SystemMessage systemMessage) {
        if (systemMessage.text() != null && !systemMessage.text().isBlank()) {
          system.add(BetaTextBlockParam.builder().text(systemMessage.text()).build());
        }
        continue;
      }
      if (!started && !(message instanceof UserMessage)) {
        // A history whose oldest turns were evicted can start with an answer or tool results.
        log.debug("Skipping {} before the first user message", message.type());
        continue;
      }
      started = true;

      BetaMessageParam.Role role;
      List<BetaContentBlockParam> blocks;
      if (message instanceof UserMessage userMessage) {
        role = BetaMessageParam.Role.USER;
        blocks = userBlocks(userMessage);
      } else if (message instanceof ToolExecutionResultMessage toolResult) {
        role = BetaMessageParam.Role.USER;
        blocks = List.of(toolResultBlock(toolResult));
      } else if (message instanceof AiMessage aiMessage) {
        role = BetaMessageParam.Role.ASSISTANT;
        blocks = assistantBlocks(aiMessage, i > lastUserMessage);
      } else {
        throw new IllegalArgumentException(
            "Unsupported LangChain message type for the Anthropic API: "
                + message.getClass().getName());
      }
      if (blocks.isEmpty()) {
        continue;
      }
      if (role.equals(currentRole)) {
        currentBlocks.addAll(blocks);
      } else {
        addMessage(params, currentRole, currentBlocks);
        currentRole = role;
        currentBlocks = new ArrayList<>(blocks);
      }
    }
    addMessage(params, currentRole, currentBlocks);
    return params;
  }

  private static void addMessage(
      List<BetaMessageParam> params,
      BetaMessageParam.Role role,
      List<BetaContentBlockParam> blocks) {
    if (role == null || blocks.isEmpty()) {
      return;
    }
    params.add(
        BetaMessageParam.Role.USER.equals(role)
            ? BetaMessageParam.ofUserOfContentBlockParams(List.copyOf(blocks))
            : BetaMessageParam.ofAssistantOfContentBlockParams(List.copyOf(blocks)));
  }

  private static List<BetaContentBlockParam> userBlocks(UserMessage userMessage) {
    List<BetaContentBlockParam> blocks = new ArrayList<>();
    for (var content : userMessage.contents()) {
      if (content instanceof TextContent textContent) {
        if (textContent.text() != null && !textContent.text().isBlank()) {
          blocks.add(BetaContentBlockParam.ofText(textContent.text()));
        }
      } else {
        throw new IllegalArgumentException(
            "Unsupported user content type for the Anthropic API: " + content.getClass().getName());
      }
    }
    return blocks;
  }

  private static BetaContentBlockParam toolResultBlock(ToolExecutionResultMessage toolResult) {
    String text = toolResult.text();
    return BetaContentBlockParam.ofToolResult(
        BetaToolResultBlockParam.builder()
            .toolUseId(toolResult.id())
            .content(text == null || text.isBlank() ? EMPTY_TOOL_RESULT : text)
            .build());
  }

  /**
   * The assistant turn as Claude returned it, when the message holds its content blocks; otherwise
   * (history from Gerrit or another provider) its text and tool calls. Thinking blocks and fallback
   * markers are kept only for the current turn, after the last user message.
   */
  private static List<BetaContentBlockParam> assistantBlocks(
      AiMessage aiMessage, boolean currentTurn) {
    Optional<List<BetaContentBlockParam>> stored = storedContent(aiMessage);
    if (stored.isPresent()) {
      return stored.get().stream()
          .filter(
              block ->
                  currentTurn
                      || !(block.isThinking() || block.isRedactedThinking() || block.isFallback()))
          .toList();
    }
    List<BetaContentBlockParam> blocks = new ArrayList<>();
    if (aiMessage.text() != null && !aiMessage.text().isBlank()) {
      blocks.add(BetaContentBlockParam.ofText(aiMessage.text()));
    }
    if (aiMessage.hasToolExecutionRequests()) {
      for (ToolExecutionRequest request : aiMessage.toolExecutionRequests()) {
        blocks.add(
            BetaContentBlockParam.ofToolUse(
                BetaToolUseBlockParam.builder()
                    .id(request.id())
                    .name(request.name())
                    .input(toToolInput(request.arguments()))
                    .build()));
      }
    }
    return blocks;
  }

  private static Optional<List<BetaContentBlockParam>> storedContent(AiMessage aiMessage) {
    Object attribute =
        aiMessage.attributes() == null ? null : aiMessage.attributes().get(CONTENT_ATTRIBUTE);
    if (!(attribute instanceof List<?> serializedBlocks) || serializedBlocks.isEmpty()) {
      return Optional.empty();
    }
    List<BetaContentBlockParam> blocks = new ArrayList<>();
    try {
      for (Object serializedBlock : serializedBlocks) {
        if (!(serializedBlock instanceof String json)) {
          return Optional.empty();
        }
        blocks.add(JSON_MAPPER.readValue(json, BetaContentBlockParam.class));
      }
    } catch (JsonProcessingException e) {
      log.warn("Unable to restore the content blocks of a Claude answer; sending its text", e);
      return Optional.empty();
    }
    return Optional.of(blocks);
  }

  private static BetaToolUseBlockParam.Input toToolInput(String arguments) {
    BetaToolUseBlockParam.Input.Builder input = BetaToolUseBlockParam.Input.builder();
    if (arguments == null || arguments.isBlank()) {
      return input.build();
    }
    try {
      Map<String, Object> values =
          JSON_MAPPER.readValue(arguments, new TypeReference<LinkedHashMap<String, Object>>() {});
      values.forEach((key, value) -> input.putAdditionalProperty(key, JsonValue.from(value)));
    } catch (JsonProcessingException e) {
      log.warn("Tool call arguments are not a JSON object, sending them empty: {}", arguments);
    }
    return input.build();
  }

  private static BetaTool toTool(ToolSpecification tool) {
    BetaTool.Builder builder = BetaTool.builder().name(tool.name());
    if (tool.description() != null) {
      builder.description(tool.description());
    }
    BetaTool.InputSchema.Builder schema = BetaTool.InputSchema.builder();
    BetaTool.InputSchema.Properties.Builder properties = BetaTool.InputSchema.Properties.builder();
    if (tool.parameters() != null) {
      Map<String, Object> parameters = JsonSchemaElementUtils.toMap(tool.parameters(), false);
      for (Map.Entry<String, Object> entry : parameters.entrySet()) {
        switch (entry.getKey()) {
          case "type" -> {}
          case "properties" -> {
            if (entry.getValue() instanceof Map<?, ?> map) {
              map.forEach(
                  (key, value) ->
                      properties.putAdditionalProperty(String.valueOf(key), JsonValue.from(value)));
            }
          }
          case "required" -> {
            if (entry.getValue() instanceof List<?> required) {
              schema.required(required.stream().map(String::valueOf).toList());
            }
          }
          default -> schema.putAdditionalProperty(entry.getKey(), JsonValue.from(entry.getValue()));
        }
      }
    }
    return builder.inputSchema(schema.properties(properties.build()).build()).build();
  }

  private static BetaJsonOutputFormat toOutputFormat(ResponseFormat responseFormat) {
    if (responseFormat == null
        || responseFormat.type() != ResponseFormatType.JSON
        || responseFormat.jsonSchema() == null) {
      return null;
    }
    Map<String, Object> schemaMap =
        JsonSchemaElementUtils.toMap(responseFormat.jsonSchema().rootElement(), true);
    BetaJsonOutputFormat.Schema.Builder schema = BetaJsonOutputFormat.Schema.builder();
    schemaMap.forEach((key, value) -> schema.putAdditionalProperty(key, JsonValue.from(value)));
    return BetaJsonOutputFormat.builder().schema(schema.build()).build();
  }

  ChatResponse toChatResponse(BetaMessage message) {
    String model = message.model().asString();
    DetailedTokenUsage tokenUsage = toTokenUsage(message.usage());
    logFallback(message);
    Optional<BetaStopReason> stopReason = message.stopReason();

    if (stopReason.isPresent() && BetaStopReason.REFUSAL.equals(stopReason.get())) {
      // Empty or partial content; either way not an answer.
      BetaRefusalStopDetails details = message.stopDetails().orElse(null);
      log.warn(
          "Claude declined the request (stop_reason=refusal, model={}, category={},"
              + " explanation={}, recommendedModel={}); returning no answer",
          model,
          details == null ? null : details.category().map(c -> c.asString()).orElse(null),
          details == null ? null : details.explanation().orElse(null),
          details == null ? null : details.recommendedModel().orElse(null));
      return ChatResponse.builder()
          .aiMessage(AiMessage.builder().build())
          .id(message.id())
          .modelName(model)
          .tokenUsage(tokenUsage)
          .finishReason(FinishReason.CONTENT_FILTER)
          .build();
    }

    if (stopReason.isPresent() && SCHEMA_ENFORCEMENT_FAILED.equals(stopReason.get().asString())) {
      // Opus 5.6 and Sonnet 5.6: HTTP 200 with JSON that was cut off because it never matched the
      // schema. No answer, so that the callers ask again or fall back.
      log.warn(
          "Claude's answer did not match the response schema (stop_reason={}, model={});"
              + " returning no answer",
          SCHEMA_ENFORCEMENT_FAILED,
          model);
      return ChatResponse.builder()
          .aiMessage(AiMessage.builder().build())
          .id(message.id())
          .modelName(model)
          .tokenUsage(tokenUsage)
          .finishReason(FinishReason.OTHER)
          .build();
    }

    boolean truncated =
        stopReason.isPresent() && BetaStopReason.MAX_TOKENS.equals(stopReason.get());
    List<BetaContentBlock> content = new ArrayList<>(message.content());
    if (truncated && !content.isEmpty() && content.getLast().isToolUse()) {
      // A tool call cut off by max_tokens has incomplete arguments.
      log.warn("Dropping the tool call that max_tokens cut off: {}", content.getLast().asToolUse());
      content.removeLast();
    }

    List<String> texts = new ArrayList<>();
    List<String> thinking = new ArrayList<>();
    List<ToolExecutionRequest> toolRequests = new ArrayList<>();
    List<String> storedBlocks = new ArrayList<>();
    for (BetaContentBlock block : content) {
      if (block.isText()) {
        texts.add(block.asText().text());
      } else if (block.isThinking()) {
        thinking.add(block.asThinking().thinking());
      } else if (block.isToolUse()) {
        BetaToolUseBlock toolUse = block.asToolUse();
        toolRequests.add(
            ToolExecutionRequest.builder()
                .id(toolUse.id())
                .name(toolUse.name())
                .arguments(toJson(toolUse._input()))
                .build());
      } else if (!block.isRedactedThinking() && !block.isFallback()) {
        // Server tool blocks are not sent back. A fallback marker is: the 5.6 models check that
        // the history around their thinking blocks is unchanged.
        continue;
      }
      storedBlocks.add(toJson(block.toParam()));
    }
    if (truncated) {
      log.warn(
          "Claude answer reached max_tokens={} (model {}, {} output tokens); the answer may be cut"
              + " off",
          maxTokens,
          model,
          message.usage().outputTokens());
    }

    String text = String.join("\n", texts);
    AiMessage.Builder aiMessage =
        AiMessage.builder()
            .text(text.isBlank() ? null : text)
            .toolExecutionRequests(toolRequests.isEmpty() ? null : toolRequests);
    String thinkingText = String.join("\n", thinking);
    if (!thinkingText.isBlank()) {
      aiMessage.thinking(thinkingText);
    }
    if (!storedBlocks.isEmpty()) {
      aiMessage.attributes(Map.of(CONTENT_ATTRIBUTE, storedBlocks));
    }

    return ChatResponse.builder()
        .aiMessage(aiMessage.build())
        .id(message.id())
        .modelName(model)
        .tokenUsage(tokenUsage)
        .finishReason(finishReason(stopReason.orElse(null), toolRequests))
        .build();
  }

  private static void logFallback(BetaMessage message) {
    message
        .usage()
        .iterations()
        .ifPresent(
            iterations ->
                iterations.stream()
                    .filter(iteration -> iteration.isFallbackMessage())
                    .forEach(
                        iteration ->
                            log.info(
                                "Claude request was declined and answered by the fallback model"
                                    + " {} (stop_reason={})",
                                iteration.asFallbackMessage().model().asString(),
                                message.stopReason().map(BetaStopReason::asString).orElse(""))));
  }

  /**
   * Anthropic's {@code input_tokens} counts only the input after the last cache breakpoint; the
   * plugin's input count is the whole prompt, with the cache reads and writes as its parts.
   */
  static DetailedTokenUsage toTokenUsage(BetaUsage usage) {
    long cacheRead = usage.cacheReadInputTokens().orElse(0L);
    long cacheWrite = usage.cacheCreationInputTokens().orElse(0L);
    long input = usage.inputTokens() + cacheRead + cacheWrite;
    long output = usage.outputTokens();
    return new DetailedTokenUsage(
        toInt(input), toInt(output), toInt(input + output), toInt(cacheRead), toInt(cacheWrite));
  }

  private static FinishReason finishReason(
      BetaStopReason stopReason, List<ToolExecutionRequest> toolRequests) {
    if (!toolRequests.isEmpty()) {
      return FinishReason.TOOL_EXECUTION;
    }
    if (stopReason == null) {
      return FinishReason.OTHER;
    }
    if (BetaStopReason.END_TURN.equals(stopReason)
        || BetaStopReason.STOP_SEQUENCE.equals(stopReason)) {
      return FinishReason.STOP;
    }
    if (BetaStopReason.MAX_TOKENS.equals(stopReason)
        || BetaStopReason.MODEL_CONTEXT_WINDOW_EXCEEDED.equals(stopReason)) {
      return FinishReason.LENGTH;
    }
    return FinishReason.OTHER;
  }

  private static int toInt(long value) {
    return value > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) Math.max(0, value);
  }

  private static String toJson(Object value) {
    try {
      return JSON_MAPPER.writeValueAsString(value);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Unable to serialize an Anthropic request part", e);
    }
  }

  public static class Builder {
    private String apiKey;
    private String baseUrl;
    private String modelName;
    private BetaOutputConfig.Effort effort;
    private long maxTokens = 16000;
    private boolean serverSideFallback = true;
    private boolean thinkFirst;
    private Duration timeout = Duration.ofSeconds(180);
    private int maxRetries = 2;

    public Builder apiKey(String apiKey) {
      this.apiKey = apiKey;
      return this;
    }

    public Builder baseUrl(String baseUrl) {
      this.baseUrl = baseUrl;
      return this;
    }

    public Builder modelName(String modelName) {
      this.modelName = modelName;
      return this;
    }

    public Builder thinkFirst(boolean thinkFirst) {
      this.thinkFirst = thinkFirst;
      return this;
    }

    public Builder effort(BetaOutputConfig.Effort effort) {
      this.effort = effort;
      return this;
    }

    public Builder maxTokens(long maxTokens) {
      this.maxTokens = maxTokens;
      return this;
    }

    public Builder serverSideFallback(boolean serverSideFallback) {
      this.serverSideFallback = serverSideFallback;
      return this;
    }

    public Builder timeout(Duration timeout) {
      this.timeout = timeout;
      return this;
    }

    public Builder maxRetries(int maxRetries) {
      this.maxRetries = maxRetries;
      return this;
    }

    public AnthropicChatModel build() {
      return new AnthropicChatModel(this);
    }
  }
}
