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

package com.googlesource.gerrit.plugins.reviewai.localization;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.Test;

public class SystemMessageFormatterTest {
  @Test
  public void unreadableAiAnswerHasItsOwnMessage() {
    assertEquals(
        "message.ai.response.unreadable",
        SystemMessageFormatter.getAiFailureMessageKey(
            new RuntimeException(new com.google.gson.JsonSyntaxException("Invalid escape"))));
    assertEquals(
        "message.openai.connection.error",
        SystemMessageFormatter.getAiFailureMessageKey(
            new java.net.ConnectException("connection refused")));
  }

  @Test
  public void aiTimeoutHasItsOwnMessage() {
    // LangChain4j wraps the timeout: AiConnectionFailException -> TimeoutException
    assertEquals(
        "message.ai.response.timeout",
        SystemMessageFormatter.getAiFailureMessageKey(
            new RuntimeException(
                new dev.langchain4j.exception.TimeoutException("request timed out"))));
    assertEquals(
        "message.ai.response.timeout",
        SystemMessageFormatter.getAiFailureMessageKey(new SocketTimeoutException("timeout")));
  }

  @Test
  public void overloadedAiServiceHasItsOwnMessage() {
    // Gemini 503 "This model is currently experiencing high demand", after the retries
    assertEquals(
        "message.ai.service.unavailable",
        SystemMessageFormatter.getAiFailureMessageKey(
            new RuntimeException(
                new dev.langchain4j.exception.InternalServerException("503 UNAVAILABLE"))));
    assertEquals(
        "message.ai.service.unavailable",
        SystemMessageFormatter.getAiFailureMessageKey(
            new dev.langchain4j.exception.RateLimitException("429 RESOURCE_EXHAUSTED")));
  }

  @Test
  public void exhaustedSpendingCapHasItsOwnMessage() {
    // Gemini 28.10: 429 RESOURCE_EXHAUSTED, wrapped by LangChain4j and by the review client
    String body =
        "{\n  \"error\": {\n    \"code\": 429,\n    \"message\": \"Your project has exceeded"
            + " its monthly spending cap. Please go to AI Studio at https://ai.studio/spend to"
            + " manage your project spend cap.\",\n    \"status\": \"RESOURCE_EXHAUSTED\"\n"
            + "  }\n}";
    RuntimeException failure =
        new RuntimeException(
            "Error while processing LangChain request",
            new dev.langchain4j.exception.RateLimitException(body));

    assertEquals(
        SystemMessageFormatter.AI_SPENDING_LIMIT_MESSAGE_KEY,
        SystemMessageFormatter.getAiFailureMessageKey(failure));
    assertTrue(SystemMessageFormatter.isAiSpendingLimit(failure));
    assertTrue(SystemMessageFormatter.logAiSpendingLimit(failure, "project~master~I1"));
    assertFalse(
        SystemMessageFormatter.isAiSpendingLimit(
            new dev.langchain4j.exception.RateLimitException("429 RESOURCE_EXHAUSTED")));
    assertFalse(SystemMessageFormatter.logAiSpendingLimit(new RuntimeException(), "c"));
  }

  @Test
  public void depletedPrepaidCreditsAndPaymentRequiredAreSpendingLimits() {
    RuntimeException prepaid =
        new RuntimeException(
            new dev.langchain4j.exception.RateLimitException(
                "{\"error\": {\"code\": 429, \"message\": \"Your prepayment credits are"
                    + " depleted. Please go to AI Studio to manage your billing.\"}}"));
    RuntimeException paymentRequired =
        new dev.langchain4j.exception.InvalidRequestException(
            new dev.langchain4j.exception.HttpException(402, "payment required"));

    assertTrue(SystemMessageFormatter.isAiSpendingLimit(prepaid));
    assertTrue(SystemMessageFormatter.isAiSpendingLimit(paymentRequired));
    assertEquals(
        SystemMessageFormatter.AI_SPENDING_LIMIT_MESSAGE_KEY,
        SystemMessageFormatter.getAiFailureMessageKey(paymentRequired));
    assertFalse(
        SystemMessageFormatter.isAiSpendingLimit(
            new dev.langchain4j.exception.HttpException(400, "bad request")));
  }

  @Test
  public void usedUpCreditsAreAnAccountRefusalWithTheirOwnMessage() {
    RuntimeException credits =
        new RuntimeException(
            new com.googlesource.gerrit.plugins.reviewai.errors.exceptions
                .AiCreditsExhaustedException("credit balance is too low", null));

    assertTrue(SystemMessageFormatter.isAiAccountRefusal(credits));
    assertEquals(
        "message.ai.credits.exhausted", SystemMessageFormatter.getAiFailureMessageKey(credits));
    assertFalse(
        SystemMessageFormatter.isAiAccountRefusal(
            new dev.langchain4j.exception.RateLimitException("429 RESOURCE_EXHAUSTED")));
  }

  @Test
  public void internalErrorIsNotReportedAsAConnectionFailure() {
    // The review client wraps every failure: AiConnectionFailException -> IllegalStateException
    assertEquals(
        "message.ai.internal.error",
        SystemMessageFormatter.getAiFailureMessageKey(
            new com.googlesource.gerrit.plugins.reviewai.errors.exceptions
                .AiConnectionFailException(new IllegalStateException("invalid concern summary"))));
    assertEquals(
        "message.ai.internal.error",
        SystemMessageFormatter.getAiFailureMessageKey(
            new RuntimeException(
                "Anthropic request failed", new NullPointerException("content is null"))));
    assertEquals(
        "message.ai.internal.error",
        SystemMessageFormatter.getAiFailureMessageKey(new IndexOutOfBoundsException("0")));
  }

  @Test
  public void networkAndServiceErrorsStayConnectionFailures() {
    assertEquals(
        "message.openai.connection.error",
        SystemMessageFormatter.getAiFailureMessageKey(new RuntimeException("no cause")));
    // UnresolvedAddressException is an IllegalArgumentException
    assertEquals(
        "message.openai.connection.error",
        SystemMessageFormatter.getAiFailureMessageKey(
            new dev.langchain4j.exception.UnresolvedModelServerException(
                new java.nio.channels.UnresolvedAddressException())));
    assertEquals(
        "message.openai.connection.error",
        SystemMessageFormatter.getAiFailureMessageKey(
            new IllegalStateException(
                "closed", new java.io.UncheckedIOException(new java.io.IOException("reset")))));
    assertEquals(
        "message.openai.connection.error",
        SystemMessageFormatter.getAiFailureMessageKey(
            new dev.langchain4j.exception.InvalidRequestException(
                new dev.langchain4j.exception.HttpException(400, "bad request"))));
    assertFalse(SystemMessageFormatter.isInternalError(new RuntimeException()));
  }

  @Test
  public void internalErrorMessageIsLocalized() throws Exception {
    java.util.Properties texts = new java.util.Properties();
    try (var input =
        getClass().getClassLoader().getResourceAsStream("localization/localTexts.properties")) {
      texts.load(input);
    }
    assertTrue(
        texts
            .getProperty(SystemMessageFormatter.AI_INTERNAL_ERROR_MESSAGE_KEY)
            .startsWith("The review failed because of an internal error"));
  }

  @Test
  public void spendingLimitMessageIsLocalized() throws Exception {
    java.util.Properties texts = new java.util.Properties();
    try (var input =
        getClass().getClassLoader().getResourceAsStream("localization/localTexts.properties")) {
      texts.load(input);
    }
    assertEquals(
        "The monthly AI spending limit has been reached. Reviews resume after an administrator"
            + " raises the limit or next month.",
        texts.getProperty(SystemMessageFormatter.AI_SPENDING_LIMIT_MESSAGE_KEY));
  }

  @Test
  public void prefixesSystemMessageOnlyOnce() {
    Localizer localizer = localizer();

    assertEquals(
        "ReviewAI Message: No update",
        SystemMessageFormatter.getPrefixedSystemMessage(localizer, "No update"));
    assertEquals(
        "ReviewAI Message: No update",
        SystemMessageFormatter.getPrefixedSystemMessage(localizer, "ReviewAI Message: No update"));
    assertNull(SystemMessageFormatter.getPrefixedSystemMessage(localizer, null));
  }

  @Test
  public void detectsSystemMessages() {
    Localizer localizer = localizer();

    assertTrue(SystemMessageFormatter.isSystemMessage(localizer, "ReviewAI Message: No update"));
    assertTrue(SystemMessageFormatter.isSystemMessage(localizer, "  ReviewAI Message: No update"));
    assertTrue(SystemMessageFormatter.isSystemMessage(localizer, "ReviewAI **WARNING**: Warning"));
    assertTrue(SystemMessageFormatter.isSystemMessage(localizer, "ReviewAI **ERROR**: Error"));
    assertFalse(SystemMessageFormatter.isSystemMessage(localizer, "No update"));
    assertFalse(SystemMessageFormatter.isSystemMessage(localizer, null));
  }

  @Test
  public void formatsLocalizedWarningMessage() {
    Localizer localizer = localizer();

    assertEquals(
        "ReviewAI **WARNING**: Unrecognized value for configuration setting `aiProvider`. "
            + "Default value will be applied.",
        SystemMessageFormatter.getLocalizedWarningMessage(
            localizer, "message.config.unknown.enum.warning", "aiProvider"));
  }

  @Test
  public void formatsLocalizedErrorMessage() {
    Localizer localizer = localizer();

    assertEquals(
        "ReviewAI **ERROR**: Unable to connect to AI server",
        SystemMessageFormatter.getLocalizedErrorMessage(
            localizer, "message.openai.connection.error"));
  }

  @Test
  public void formatsLocalizedErrorMessageWithReason() {
    Localizer localizer = localizer();
    SocketTimeoutException timeout = new SocketTimeoutException("Read timed out");
    RuntimeException wrapper = new RuntimeException("AI request failed", timeout);

    assertEquals(
        "ReviewAI **ERROR**: Unable to connect to AI server.\n\nReason: "
            + "java.net.SocketTimeoutException: Read timed out",
        SystemMessageFormatter.getLocalizedErrorMessageWithReason(
            localizer, "message.openai.connection.error", wrapper));
  }

  @Test
  public void formatsLocalizedErrorMessageWithJsonErrorMessageReason() {
    Localizer localizer = localizer();
    RuntimeException httpException =
        new RuntimeException(
            "{\"error\":{\"message\":\"Not found the model kimi-k2-thinking-turbo or "
                + "Permission denied\",\"type\":\"resource_not_found_error\"}}");

    assertEquals(
        "ReviewAI **ERROR**: Unable to connect to AI server.\n\nReason: "
            + "Not found the model kimi-k2-thinking-turbo or Permission denied",
        SystemMessageFormatter.getLocalizedErrorMessageWithReason(
            localizer, "message.openai.connection.error", httpException));
  }

  @Test
  public void formatsLocalizedErrorMessageWithDirectJsonMessageReason() {
    Localizer localizer = localizer();
    RuntimeException modelException =
        new RuntimeException("{\"message\":\"Unsupported parameter: temperature\"}");

    assertEquals(
        "ReviewAI **ERROR**: Unable to connect to AI server.\n\nReason: "
            + "Unsupported parameter: temperature",
        SystemMessageFormatter.getLocalizedErrorMessageWithReason(
            localizer, "message.openai.connection.error", modelException));
  }

  @Test
  public void formatsLocalizedErrorMessageWithoutBlankReason() {
    Localizer localizer = localizer();

    assertEquals(
        "ReviewAI **ERROR**: Unable to connect to AI server",
        SystemMessageFormatter.getLocalizedErrorMessageWithReason(
            localizer, "message.openai.connection.error", new RuntimeException("")));
  }

  @Test
  public void appendsConfigurationWarningMessages() {
    Localizer localizer = localizer();
    Configuration config = mock(Configuration.class);
    when(config.getUnknownEnumSettings()).thenReturn(Set.of("aiProvider"));
    List<String> messages = new ArrayList<>();

    SystemMessageFormatter.appendConfigurationWarningMessages(config, localizer, messages);

    assertEquals(
        List.of(
            "ReviewAI **WARNING**: Unrecognized value for configuration setting `aiProvider`. "
                + "Default value will be applied."),
        messages);
  }

  private Localizer localizer() {
    Localizer localizer = mock(Localizer.class);
    when(localizer.getText("plugin.message.prefix")).thenReturn("ReviewAI");
    when(localizer.getText("plugin.message.label")).thenReturn("Message");
    when(localizer.getText("plugin.warning.label")).thenReturn("**WARNING**");
    when(localizer.getText("plugin.error.label")).thenReturn("**ERROR**");
    when(localizer.getText("message.error.reason")).thenReturn("Reason");
    when(localizer.getText("message.config.unknown.enum.warning"))
        .thenReturn(
            "Unrecognized value for configuration setting `%s`. Default value will be applied.");
    when(localizer.getText("message.openai.connection.error"))
        .thenReturn("Unable to connect to AI server");
    return localizer;
  }
}
