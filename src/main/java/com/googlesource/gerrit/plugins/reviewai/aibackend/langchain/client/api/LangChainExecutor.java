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

import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.git.GitRepoFiles;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.code.context.ondemand.OnDemandCodeContextTools;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.code.context.ondemand.WholeFileResults;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.AiRequestCancellation;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.ChangeSetData;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.errors.exceptions.AiRequestSupersededException;
import com.googlesource.gerrit.plugins.reviewai.logging.LogArg;
import com.googlesource.gerrit.plugins.reviewai.metrics.cost.AiCostTracker;
import com.googlesource.gerrit.plugins.reviewai.utils.GsonUtils;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.request.ResponseFormat;
import dev.langchain4j.model.chat.request.ToolChoice;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@RequiredArgsConstructor
class LangChainExecutor {

  // Rounds that answer late tool calls with a rejection, keeping the conversation.
  static final int MAX_FINAL_ANSWER_ATTEMPTS = 1;
  // Fresh requests without tools that carry the tool results as text, after the rejection round
  // did not produce an answer (more tool calls or an empty reply).
  static final int MAX_DIGEST_ATTEMPTS = 2;
  static final int DIGEST_MAX_RESULT_CHARS = 20_000;
  static final int DIGEST_MAX_TOTAL_CHARS = 150_000;
  static final int LOGGED_ANSWER_MAX_CHARS = 300;
  private static final String NO_JSON_ANSWER = "no readable JSON object";
  private static final Pattern EMPTY_JSON_OBJECT =
      Pattern.compile("\\s*(?:```(?:json)?\\s*)?\\{\\s*}\\s*(?:```)?\\s*");
  static final String DIGEST_INSTRUCTION =
      "[ReviewAI: the tool budget is used up and tools are no longer available. Below are the"
          + " results of the lookups you made. Do not ask for more context. Return your final"
          + " answer now, in the required format, based on the review request above and these"
          + " results.]";
  static final String REFORMAT_INSTRUCTION =
      "[ReviewAI: your answer below is not one JSON object in the required format, so it could"
          + " not be used. Tools are no longer available. Return your final answer again as one"
          + " JSON object in the required format, with no text before or after it, based on the"
          + " review request above, your answer and the results of the lookups you made.]";
  static final String EMPTY_REPLY_INSTRUCTION =
      "[ReviewAI: your previous reply to this request was empty. Return your answer now, in the"
          + " required format, based on the request above.]";
  static final int REFORMAT_MAX_ANSWER_CHARS = 30_000;
  static final String TOOL_BUDGET_NOTE =
      "[ReviewAI tool budget: round %d of %d used, %d left. Request all the lookups you still"
          + " need in one round; answer as soon as you have enough context.]";
  static final String TOOL_BUDGET_LAST_ROUND =
      "[ReviewAI tool budget: this was the last tool round. Tool calls are no longer executed;"
          + " return your final answer now: only the JSON object in the required format, with no"
          + " text before or after it.]";
  static final String TOOL_BUDGET_EXHAUSTED =
      "REJECTED: the tool budget of %d rounds is used up and this call was not executed. Do not"
          + " call any tool again. Return your final answer now, only the JSON object in the"
          + " required format, based on the context you already have.";

  private final Configuration config;
  private final ResponseFormat structuredResponseFormat;
  private final List<ToolSpecification> onDemandTools;
  private final boolean requireInitialToolUse;
  private final GitRepoFiles gitRepoFiles;
  private final AiCostTracker costTracker;
  // The format the answer must follow when the requests cannot carry it (Gemini with tools).
  private ResponseFormat answerFormat;

  /**
   * Sets the format the final answer must follow when the requests carry no response format,
   * because the provider takes none together with tools (Gemini). An answer without a readable JSON
   * object is then asked for again, without tools and with this format. No effect when the requests
   * carry a response format.
   */
  LangChainExecutor expectingAnswerFormat(ResponseFormat format) {
    if (structuredResponseFormat == null) {
      answerFormat = format;
    }
    return this;
  }

  AiMessage execute(ChatModel model, GerritChange change, ChatMemory memory) {
    return execute(model, change, new ChangeSetData(0), memory);
  }

  AiMessage execute(
      ChatModel model, GerritChange change, ChangeSetData changeSetData, ChatMemory memory) {
    return execute(model, null, change, changeSetData, memory);
  }

  /**
   * @param finalAnswerModel the same model set up to answer quickly, for the requests that ask for
   *     the final answer after the tool budget; null uses {@code model}
   */
  AiMessage execute(
      ChatModel model,
      ChatModel finalAnswerModel,
      GerritChange change,
      ChangeSetData changeSetData,
      ChatMemory memory) {
    AiRequestCancellation cancellation = changeSetData.getAiRequestCancellation();
    cancellation.throwIfSupersessionRequested();
    log.debug(
        "Starting LangChain execution with {} memory messages, initialToolChoice={}, tools={}, "
            + "structuredResponse={}",
        memory.messages().size(),
        getInitialToolChoice(),
        getToolNames(),
        structuredResponseFormat != null);
    List<ChatMessage> requestMessages = new ArrayList<>(memory.messages());
    List<ChatMessage> initialMessages = List.copyOf(requestMessages);
    List<String> toolTranscript = new ArrayList<>();
    ChatRequest initialRequest = buildChatRequest(requestMessages, getInitialToolChoice());
    log.debug("Sending initial LangChain chat request: {}", LogArg.truncated(initialRequest));
    ChatResponse response = AiModelRequestLimiter.chat(config, model, initialRequest);
    recordCost(response, change, changeSetData);
    AiMessage aiMessage = response != null ? response.aiMessage() : null;
    logAiMessageToolRequests("initial", aiMessage);
    int maxToolResponseRounds = config.getAiMaxToolResponseRounds();
    WholeFileResults wholeFileResults = new WholeFileResults();
    int iteration = 0;
    while (aiMessage != null
        && aiMessage.hasToolExecutionRequests()
        && iteration < maxToolResponseRounds) {
      iteration++;
      requestMessages.add(aiMessage);
      memory.add(aiMessage);
      List<ToolExecutionRequest> requests = aiMessage.toolExecutionRequests();
      if (requests == null || requests.isEmpty()) {
        break;
      }
      log.debug(
          "Processing LangChain tool response round {} of {} with {} tool requests",
          iteration,
          maxToolResponseRounds,
          requests.size());
      ToolExecutionRequest lastRequest = requests.get(requests.size() - 1);
      for (ToolExecutionRequest request : requests) {
        String output =
            executeToolRequest(request, change, changeSetData, wholeFileResults, iteration);
        // The budget note goes once per round, after the last result, not after each of them
        if (request == lastRequest) {
          output = withToolBudgetNote(output, iteration, maxToolResponseRounds);
        }
        log.debug(
            "Adding LangChain tool result for request id={}, name={}, outputLength={}",
            request.id(),
            request.name(),
            output != null ? output.length() : 0);
        toolTranscript.add(transcriptEntry(request, output));
        ToolExecutionResultMessage toolResult = ToolExecutionResultMessage.from(request, output);
        requestMessages.add(toolResult);
        memory.add(toolResult);
      }
      log.debug(
          "Sending LangChain continuation request after tool round {} with {} memory messages "
              + "and {} request messages",
          iteration,
          memory.messages().size(),
          requestMessages.size());
      // The last round keeps ToolChoice.AUTO: Gemini ignores NONE anyway (the budget note asks for
      // the answer), and a request with NONE or another thinking level never hits the implicit
      // cache, so the whole conversation was billed at the full input price.
      // The request after the last round asks for the final answer: it gets the output limit.
      response =
          AiModelRequestLimiter.chat(
              config,
              model,
              buildChatRequest(
                  requestMessages,
                  ToolChoice.AUTO,
                  iteration >= maxToolResponseRounds ? finalAnswerMaxOutputTokens() : null));
      recordCost(response, change, changeSetData);
      aiMessage = response != null ? response.aiMessage() : null;
      logAiMessageToolRequests("tool-continuation-" + iteration, aiMessage);
    }
    log.debug("Received LangChain response message: {}", aiMessage);

    // Calls after the last round are rejected with an explicit tool result that asks for the
    // final answer, instead of ending with nothing.
    ChatModel answerModel = finalAnswerModel != null ? finalAnswerModel : model;
    int finalAnswerAttempts = 0;
    while (aiMessage != null
        && aiMessage.hasToolExecutionRequests()
        && finalAnswerAttempts < MAX_FINAL_ANSWER_ATTEMPTS) {
      finalAnswerAttempts++;
      log.info(
          "Tool budget of {} rounds used up; rejecting {} tool requests and asking for the final"
              + " answer (attempt {} of {})",
          maxToolResponseRounds,
          aiMessage.toolExecutionRequests().size(),
          finalAnswerAttempts,
          MAX_FINAL_ANSWER_ATTEMPTS);
      requestMessages.add(aiMessage);
      memory.add(aiMessage);
      for (ToolExecutionRequest request : aiMessage.toolExecutionRequests()) {
        ToolExecutionResultMessage rejection =
            ToolExecutionResultMessage.from(
                request, String.format(TOOL_BUDGET_EXHAUSTED, maxToolResponseRounds));
        requestMessages.add(rejection);
        memory.add(rejection);
      }
      // Same model and tool choice as the tool rounds, so the conversation stays cached
      response =
          AiModelRequestLimiter.chat(
              config,
              model,
              buildChatRequest(requestMessages, ToolChoice.AUTO, finalAnswerMaxOutputTokens()));
      recordCost(response, change, changeSetData);
      aiMessage = response != null ? response.aiMessage() : null;
      logAiMessageToolRequests("final-answer-" + finalAnswerAttempts, aiMessage);
    }

    // Still no answer: start over without tools and without the function-call history (which
    // needs thought signatures and invites more calls), giving the tool results as text. A review
    // that used up its tool budget is otherwise paid for and lost.
    int digestAttempts = 0;
    String unusableReason;
    while ((unusableReason =
                unusableAnswerReason(
                    aiMessage, iteration, isTruncated(response), endedWithoutAnswer(response)))
            != null
        && digestAttempts < MAX_DIGEST_ATTEMPTS) {
      digestAttempts++;
      log.info(
          "No usable final answer after {} tool rounds ({}); asking without tools, with {} tool"
              + " results as text (attempt {} of {})",
          iteration,
          unusableReason,
          toolTranscript.size(),
          digestAttempts,
          MAX_DIGEST_ATTEMPTS);
      String previousAnswer = NO_JSON_ANSWER.equals(unusableReason) ? aiMessage.text() : null;
      response =
          chatForDigest(
              model,
              answerModel,
              buildDigestRequest(
                  initialMessages,
                  toolTranscript,
                  previousAnswer,
                  answerFormat,
                  finalAnswerMaxOutputTokens()),
              buildDigestRequest(
                  initialMessages,
                  toolTranscript,
                  previousAnswer,
                  null,
                  finalAnswerMaxOutputTokens()));
      recordCost(response, change, changeSetData);
      aiMessage = response != null ? response.aiMessage() : null;
      logAiMessageToolRequests("digest-answer-" + digestAttempts, aiMessage);
    }
    if (iteration > 0) {
      logFinalAnswer(iteration, aiMessage);
    }

    if (aiMessage != null && aiMessage.hasToolExecutionRequests()) {
      log.warn(
          "LangChain tool execution stopped after {} rounds with pending tool requests: {}",
          maxToolResponseRounds,
          aiMessage.toolExecutionRequests());
    }

    log.debug(
        "Finished LangChain execution after {} rounds; responsePresent={}, pendingToolRequests={}",
        iteration,
        aiMessage != null,
        aiMessage != null && aiMessage.hasToolExecutionRequests());
    return aiMessage;
  }

  /** Sends a final-answer request to the quick model, falling back to the review model. */
  private ChatResponse chatForAnswer(ChatModel model, ChatModel answerModel, ChatRequest request) {
    if (answerModel == model) {
      return AiModelRequestLimiter.chat(config, model, request);
    }
    try {
      return AiModelRequestLimiter.chat(config, answerModel, request);
    } catch (AiRequestSupersededException e) {
      throw e;
    } catch (RuntimeException e) {
      log.warn(
          "Final-answer request with the quick-answer model failed, retrying with the review"
              + " model: {}",
          e.getMessage());
      return AiModelRequestLimiter.chat(config, model, request);
    }
  }

  /**
   * Why a reply is no usable answer, or null when it is one. After tool rounds: more tool calls, no
   * text, or an empty JSON object (Gemini 3 Flash answered "{}" after 8 tool rounds, without the
   * required fields). With an expected answer format, also a text without a readable JSON object
   * (Gemini wrote out its reasoning after the last tool round and appended a broken JSON object).
   */
  private String unusableAnswerReason(
      AiMessage aiMessage, int toolRounds, boolean truncated, boolean endedWithoutAnswer) {
    if (aiMessage == null) {
      return null;
    }
    // An answer cut at the output limit is asked for again, in the required format, unless its
    // JSON object is complete.
    if (truncated
        && toolRounds > 0
        && !aiMessage.hasToolExecutionRequests()
        && aiMessage.text() != null
        && !aiMessage.text().isBlank()
        && lacksReadableAnswer(aiMessage.text())) {
      log.info(
          "Final answer of {} characters was cut at the output limit ({} tokens)",
          aiMessage.text().length(),
          finalAnswerMaxOutputTokens());
      return NO_JSON_ANSWER;
    }
    if (toolRounds > 0) {
      if (aiMessage.hasToolExecutionRequests()) {
        return "tool calls pending";
      }
      if (aiMessage.text() == null
          || aiMessage.text().isBlank()
          || EMPTY_JSON_OBJECT.matcher(aiMessage.text()).matches()) {
        return "empty reply";
      }
    } else if (endedWithoutAnswer) {
      // Also without tool rounds: Gemini sometimes answers with no candidates at all.
      return "empty reply";
    }
    if (answerFormat != null
        && !aiMessage.hasToolExecutionRequests()
        && aiMessage.text() != null
        && !aiMessage.text().isBlank()
        && lacksReadableAnswer(aiMessage.text())) {
      return NO_JSON_ANSWER;
    }
    return null;
  }

  /**
   * Whether the text holds no readable JSON object, or names the answer's first required key (for
   * example {@code "replies"}) but no readable object has it: Claude once answered with an object
   * broken in its first reply, whose later reply objects read on their own, and the review failed.
   */
  private boolean lacksReadableAnswer(String text) {
    if (GsonUtils.findLastJsonObject(text, null) == null) {
      return true;
    }
    String key = answerKey();
    return key != null
        && text.contains("\"" + key + "\"")
        && GsonUtils.findLastJsonObject(text, key) == null;
  }

  /** The first required top-level key of the expected answer format, or null. */
  private String answerKey() {
    ResponseFormat format = answerFormat != null ? answerFormat : structuredResponseFormat;
    if (format == null
        || format.jsonSchema() == null
        || !(format.jsonSchema().rootElement() instanceof JsonObjectSchema root)
        || root.required() == null
        || root.required().isEmpty()) {
      return null;
    }
    return root.required().getFirst();
  }

  /**
   * Sends a digest request with the answer format to the quick model, and without the format (with
   * the usual model fallback) when that fails: an answer in free text is still better than none.
   */
  private ChatResponse chatForDigest(
      ChatModel model, ChatModel answerModel, ChatRequest request, ChatRequest unformattedRequest) {
    if (request.responseFormat() == null) {
      return chatForAnswer(model, answerModel, request);
    }
    try {
      return AiModelRequestLimiter.chat(config, answerModel, request);
    } catch (AiRequestSupersededException e) {
      throw e;
    } catch (RuntimeException e) {
      log.warn(
          "Final-answer request with the response format failed, retrying without it: {}",
          e.getMessage());
      return chatForAnswer(model, answerModel, unformattedRequest);
    }
  }

  /** The output limit of the final-answer requests; null for none. */
  private Integer finalAnswerMaxOutputTokens() {
    int limit = config.getAiFinalAnswerMaxOutputTokens();
    return limit > 0 ? limit : null;
  }

  private static boolean isTruncated(ChatResponse response) {
    return response != null && response.finishReason() == FinishReason.LENGTH;
  }

  /**
   * Whether the reply has neither text nor tool calls and ended for another reason than a normal
   * stop (Gemini's answer without candidates is read as one).
   */
  private static boolean endedWithoutAnswer(ChatResponse response) {
    AiMessage aiMessage = response == null ? null : response.aiMessage();
    return aiMessage != null
        && !aiMessage.hasToolExecutionRequests()
        && (aiMessage.text() == null || aiMessage.text().isBlank())
        && response.finishReason() == FinishReason.OTHER;
  }

  private static String transcriptEntry(ToolExecutionRequest request, String output) {
    String text = output == null ? "" : output;
    if (text.length() > DIGEST_MAX_RESULT_CHARS) {
      text = text.substring(0, DIGEST_MAX_RESULT_CHARS) + "\n[... cut]";
    }
    return "### " + request.name() + " " + request.arguments() + "\n" + text;
  }

  /** The original request plus one user message with the tool results, and no tools. */
  static ChatRequest buildDigestRequest(
      List<ChatMessage> initialMessages, List<String> transcript) {
    return buildDigestRequest(initialMessages, transcript, null, null);
  }

  /**
   * The original request plus one user message with the tool results, and no tools. With {@code
   * previousAnswer}, an answer that was not in the required format, the message asks to return it
   * again in that format; {@code answerFormat}, when set, is the response format of the request.
   */
  static ChatRequest buildDigestRequest(
      List<ChatMessage> initialMessages,
      List<String> transcript,
      String previousAnswer,
      ResponseFormat answerFormat) {
    return buildDigestRequest(initialMessages, transcript, previousAnswer, answerFormat, null);
  }

  /** Like {@link #buildDigestRequest(List, List, String, ResponseFormat)}, with an output limit. */
  static ChatRequest buildDigestRequest(
      List<ChatMessage> initialMessages,
      List<String> transcript,
      String previousAnswer,
      ResponseFormat answerFormat,
      Integer maxOutputTokens) {
    StringBuilder digest;
    if (previousAnswer == null && transcript.isEmpty()) {
      digest = new StringBuilder(EMPTY_REPLY_INSTRUCTION);
    } else if (previousAnswer == null) {
      digest = new StringBuilder(DIGEST_INSTRUCTION);
    } else {
      digest = new StringBuilder(REFORMAT_INSTRUCTION).append("\n\n### Your answer\n");
      digest.append(
          previousAnswer.length() > REFORMAT_MAX_ANSWER_CHARS
              ? previousAnswer.substring(0, REFORMAT_MAX_ANSWER_CHARS) + "\n[... cut]"
              : previousAnswer);
    }
    int omitted = 0;
    for (String entry : transcript) {
      if (digest.length() + entry.length() > DIGEST_MAX_TOTAL_CHARS) {
        omitted++;
        continue;
      }
      digest.append("\n\n").append(entry);
    }
    if (omitted > 0) {
      digest.append("\n\n[").append(omitted).append(" more tool results omitted for size.]");
    }
    List<ChatMessage> messages = new ArrayList<>(initialMessages);
    messages.add(UserMessage.from(digest.toString()));
    ChatRequest.Builder request = ChatRequest.builder().messages(messages);
    if (maxOutputTokens != null) {
      var parameters = ChatRequestParameters.builder().maxOutputTokens(maxOutputTokens);
      if (answerFormat != null) {
        parameters.responseFormat(answerFormat);
      }
      request.parameters(parameters.build());
    } else if (answerFormat != null) {
      request.responseFormat(answerFormat);
    }
    return request.build();
  }

  private static void logFinalAnswer(int toolRounds, AiMessage aiMessage) {
    String text = aiMessage == null ? null : aiMessage.text();
    if (text == null) {
      log.info("Final answer after {} tool rounds: none", toolRounds);
    } else if (text.length() <= LOGGED_ANSWER_MAX_CHARS) {
      log.info("Final answer after {} tool rounds: {}", toolRounds, text);
    } else {
      log.info("Final answer after {} tool rounds: {} characters", toolRounds, text.length());
    }
  }

  static String withToolBudgetNote(String output, int round, int maxRounds) {
    String note =
        round < maxRounds
            ? String.format(TOOL_BUDGET_NOTE, round, maxRounds, maxRounds - round)
            : TOOL_BUDGET_LAST_ROUND;
    return (output == null ? "" : output) + "\n\n" + note;
  }

  private void recordCost(ChatResponse response, GerritChange change, ChangeSetData changeSetData) {
    if (costTracker != null) {
      costTracker.record(
          response,
          change == null ? null : change.getProjectName(),
          changeSetData == null ? null : changeSetData.getAiUsageSummary());
    }
  }

  private ChatRequest buildChatRequest(List<ChatMessage> messages, ToolChoice toolChoice) {
    return buildChatRequest(messages, toolChoice, null);
  }

  private ChatRequest buildChatRequest(
      List<ChatMessage> messages, ToolChoice toolChoice, Integer maxOutputTokens) {
    ChatRequest.Builder requestBuilder = ChatRequest.builder().messages(messages);

    var parametersBuilder = ChatRequestParameters.builder();
    boolean parametersUsed = false;

    if (maxOutputTokens != null) {
      parametersBuilder.maxOutputTokens(maxOutputTokens);
      parametersUsed = true;
    }

    if (onDemandTools != null && !onDemandTools.isEmpty()) {
      parametersBuilder.toolSpecifications(onDemandTools).toolChoice(toolChoice);
      parametersUsed = true;
      log.debug(
          "LangChain on-demand tools exposed: names={}, toolChoice={}, structuredResponse={}",
          getToolNames(),
          toolChoice,
          structuredResponseFormat != null);
    }

    if (structuredResponseFormat != null) {
      if (!parametersUsed) {
        requestBuilder.responseFormat(structuredResponseFormat);
      } else {
        parametersBuilder.responseFormat(structuredResponseFormat);
      }
    }

    if (parametersUsed) {
      requestBuilder.parameters(parametersBuilder.build());
    }

    return requestBuilder.build();
  }

  /** The tools offered to the model, none without {@code codeContextPolicy = ON_DEMAND}. */
  List<ToolSpecification> getOnDemandTools() {
    return onDemandTools == null ? List.of() : onDemandTools;
  }

  ToolChoice getInitialToolChoice() {
    return requireInitialToolUse ? ToolChoice.REQUIRED : ToolChoice.AUTO;
  }

  private String executeToolRequest(
      ToolExecutionRequest request,
      GerritChange change,
      ChangeSetData changeSetData,
      WholeFileResults wholeFileResults,
      int round) {
    if (request != null) {
      Optional<String> alreadyShown = wholeFileResults.answer(request.name(), request.arguments());
      if (alreadyShown.isPresent()) {
        log.debug("Answering tool request {} from an earlier whole-file result", request);
        return alreadyShown.get();
      }
    }
    String output = executeToolRequest(request, change, changeSetData);
    if (request != null) {
      wholeFileResults.record(request.name(), request.arguments(), output, round);
    }
    return output;
  }

  private String executeToolRequest(
      ToolExecutionRequest request, GerritChange change, ChangeSetData changeSetData) {
    if (request == null || onDemandTools == null || onDemandTools.isEmpty()) {
      log.debug(
          "Skipping LangChain tool request execution because request or configured tools are missing");
      return "";
    }

    String toolName = request.name();
    if (!OnDemandCodeContextTools.FUNCTION_NAMES.contains(toolName)) {
      log.debug("Ignoring unsupported tool request: {}", toolName);
      return "";
    }

    String arguments = request.arguments();
    log.debug(
        "Executing LangChain request id={}, name={}, arguments={}",
        request.id(),
        toolName,
        arguments);
    OnDemandCodeContextTools codeContextTools =
        new OnDemandCodeContextTools(
                config,
                change,
                gitRepoFiles,
                changeSetData.getReviewGroupChangesByPrefix(),
                changeSetData.getCodeContextProjects())
            .withShortenedFiles(changeSetData.getPatchContextShortenedFiles());
    String output = codeContextTools.execute(toolName, arguments);
    log.debug(
        "Executed LangChain request id={}, name={}, outputLength={}",
        request.id(),
        toolName,
        output != null ? output.length() : 0);
    return output;
  }

  private List<String> getToolNames() {
    if (onDemandTools == null) {
      return List.of();
    }
    return onDemandTools.stream().map(ToolSpecification::name).toList();
  }

  private void logAiMessageToolRequests(String stage, AiMessage aiMessage) {
    if (aiMessage == null) {
      log.debug("LangChain response at {} is null", stage);
      return;
    }
    if (aiMessage.hasToolExecutionRequests()) {
      log.info(
          "LangChain response at {} requested on-demand tools: {}",
          stage,
          aiMessage.toolExecutionRequests());
      return;
    }
    log.debug("LangChain response at {} did not request on-demand tools", stage);
  }
}
