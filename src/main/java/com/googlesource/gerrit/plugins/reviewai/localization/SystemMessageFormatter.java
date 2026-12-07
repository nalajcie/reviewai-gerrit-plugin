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

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.errors.exceptions.AiCreditsExhaustedException;
import com.googlesource.gerrit.plugins.reviewai.utils.JsonUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public final class SystemMessageFormatter {
  private static final String PLUGIN_MESSAGE_PREFIX_KEY = "plugin.message.prefix";
  private static final String NORMAL_MESSAGE_LABEL_KEY = "plugin.message.label";
  private static final String WARNING_MESSAGE_LABEL_KEY = "plugin.warning.label";
  private static final String ERROR_MESSAGE_LABEL_KEY = "plugin.error.label";
  private static final String UNKNOWN_ENUM_CONFIG_WARNING_KEY =
      "message.config.unknown.enum.warning";
  private static final String ERROR_REASON_LABEL_KEY = "message.error.reason";

  public static final String AI_SPENDING_LIMIT_MESSAGE_KEY = "message.ai.spending.limit";
  static final String AI_INTERNAL_ERROR_MESSAGE_KEY = "message.ai.internal.error";
  static final String AI_CONNECTION_ERROR_MESSAGE_KEY = "message.openai.connection.error";

  /**
   * Exceptions that point to a bug or an unexpected state in the plugin (or a library it uses)
   * rather than to the network or the AI service.
   */
  private static final List<Class<? extends RuntimeException>> INTERNAL_ERROR_TYPES =
      List.of(
          IllegalStateException.class,
          IllegalArgumentException.class,
          NullPointerException.class,
          ClassCastException.class,
          IndexOutOfBoundsException.class,
          UnsupportedOperationException.class,
          java.util.NoSuchElementException.class,
          java.util.ConcurrentModificationException.class,
          ArithmeticException.class);

  /**
   * Packages of network errors and of the AI provider SDKs' own errors: requests that reached (or
   * tried to reach) the API. {@code java.nio.channels.UnresolvedAddressException} is an
   * IllegalArgumentException.
   */
  private static final List<String> CONNECTION_ERROR_PACKAGES =
      List.of(
          "java.net.",
          "java.nio.channels.",
          "javax.net.ssl.",
          "com.anthropic.errors.",
          "com.openai.errors.");

  /**
   * Lower-case texts of AI provider errors that mean the account has no budget left. A provider
   * whose error says so in other words adds its text here.
   */
  static final List<String> AI_SPENDING_LIMIT_MARKERS =
      List.of(
          // Gemini: 429 RESOURCE_EXHAUSTED "Your project has exceeded its monthly spending cap."
          "exceeded its monthly spending cap",
          // Gemini prepaid billing (HTTP 402 or 429): "Your prepayment credits are depleted."
          "prepayment credits are depleted");

  /** HTTP 402 Payment Required: the provider wants payment before it serves more requests. */
  private static final int HTTP_PAYMENT_REQUIRED = 402;

  private SystemMessageFormatter() {}

  public static String getLocalizedMessage(Localizer localizer, String messageKey, Object... args) {
    return format(localizer.getText(messageKey), args);
  }

  /**
   * The message key of a failed AI request: an answer that could not be parsed, a timeout and an
   * overloaded or failing AI service (HTTP 429 or 5xx) and an account without credits are told
   * apart from a request that did not reach the AI.
   */
  public static String getAiFailureMessageKey(Throwable failure) {
    if (isAiSpendingLimit(failure)) {
      return AI_SPENDING_LIMIT_MESSAGE_KEY;
    }
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof AiCreditsExhaustedException) {
        return "message.ai.credits.exhausted";
      }
      if (cause instanceof JsonParseException) {
        return "message.ai.response.unreadable";
      }
      if (isTimeout(cause)) {
        return "message.ai.response.timeout";
      }
      if (cause instanceof dev.langchain4j.exception.RateLimitException
          || cause instanceof dev.langchain4j.exception.InternalServerException) {
        return "message.ai.service.unavailable";
      }
      if (cause.getCause() == cause) {
        break;
      }
    }
    return isInternalError(failure)
        ? AI_INTERNAL_ERROR_MESSAGE_KEY
        : AI_CONNECTION_ERROR_MESSAGE_KEY;
  }

  /**
   * Whether a failure comes from the plugin itself (for example a NullPointerException or an
   * IllegalStateException while handling the answer) and not from the connection or the AI service:
   * its causes include one of {@link #INTERNAL_ERROR_TYPES} and no I/O, HTTP or provider SDK error.
   */
  static boolean isInternalError(Throwable failure) {
    boolean internal = false;
    int depth = 0;
    for (Throwable cause = failure; cause != null && depth < 16; cause = cause.getCause()) {
      if (isConnectionError(cause)) {
        return false;
      }
      Throwable current = cause;
      internal |= INTERNAL_ERROR_TYPES.stream().anyMatch(type -> type.isInstance(current));
      if (cause.getCause() == cause) {
        break;
      }
      depth++;
    }
    return internal;
  }

  private static boolean isConnectionError(Throwable cause) {
    String className = cause.getClass().getName();
    return cause instanceof java.io.IOException
        || cause instanceof dev.langchain4j.exception.HttpException
        || cause instanceof dev.langchain4j.exception.UnresolvedModelServerException
        || CONNECTION_ERROR_PACKAGES.stream().anyMatch(className::startsWith);
  }

  /**
   * Whether the AI provider refused the request because the account cannot spend more (a monthly
   * spending cap, an exhausted credit balance), as opposed to a temporary overload: retrying does
   * not help until an administrator acts. Recognized by {@link #AI_SPENDING_LIMIT_MARKERS} in the
   * error body of any cause, whatever the HTTP status the provider uses, and by an HTTP 402 of the
   * LangChain4j HTTP client.
   */
  public static boolean isAiSpendingLimit(Throwable failure) {
    int depth = 0;
    for (Throwable cause = failure; cause != null && depth < 16; cause = cause.getCause()) {
      if (cause instanceof dev.langchain4j.exception.HttpException httpException
          && httpException.statusCode() == HTTP_PAYMENT_REQUIRED) {
        return true;
      }
      String message = cause.getMessage();
      if (message != null) {
        String lowerCaseMessage = message.toLowerCase(Locale.ROOT);
        if (AI_SPENDING_LIMIT_MARKERS.stream().anyMatch(lowerCaseMessage::contains)) {
          return true;
        }
      }
      depth++;
    }
    return false;
  }

  /**
   * Whether the provider refused the request because the account cannot pay for it: a spending
   * limit ({@link #isAiSpendingLimit(Throwable)}) or used-up Claude credits. Automatic reviews on
   * the provider pause after such a failure (see {@code aiSpendingLimitCooldownMinutes}).
   */
  public static boolean isAiAccountRefusal(Throwable failure) {
    if (isAiSpendingLimit(failure)) {
      return true;
    }
    int depth = 0;
    for (Throwable cause = failure; cause != null && depth < 16; cause = cause.getCause()) {
      if (cause instanceof AiCreditsExhaustedException) {
        return true;
      }
      depth++;
    }
    return false;
  }

  /**
   * Whether the AI provider could not serve the request for now: an account refusal ({@link
   * #isAiAccountRefusal(Throwable)}) or an overloaded or failing service (HTTP 429 or 5xx after the
   * retries). Another model can still answer it ({@code aiFallbackModel}).
   */
  public static boolean isAiUnavailable(Throwable failure) {
    return isAiAccountRefusal(failure)
        || "message.ai.service.unavailable".equals(getAiFailureMessageKey(failure));
  }

  /**
   * Logs at ERROR a failure that {@link #isAiSpendingLimit(Throwable)} recognizes, so that an
   * administrator finds it without reading stack traces; returns whether it was one.
   */
  public static boolean logAiSpendingLimit(Throwable failure, String changeId) {
    if (!isAiSpendingLimit(failure)) {
      return false;
    }
    log.error(
        "AI spending limit reached: the AI provider refuses requests until the limit is raised"
            + " (change {}): {}",
        changeId,
        failure.getMessage());
    return true;
  }

  private static boolean isTimeout(Throwable cause) {
    return cause instanceof dev.langchain4j.exception.TimeoutException
        || cause instanceof java.util.concurrent.TimeoutException
        || cause instanceof java.net.SocketTimeoutException
        || cause instanceof java.net.http.HttpTimeoutException;
  }

  public static String getLocalizedErrorMessage(
      Localizer localizer, String messageKey, Object... args) {
    return getPrefixedErrorMessage(localizer, getLocalizedMessage(localizer, messageKey, args));
  }

  public static String getLocalizedErrorMessageWithReason(
      Localizer localizer, String messageKey, Throwable cause, Object... args) {
    return getPrefixedErrorMessage(
        localizer,
        appendFailureReason(localizer, getLocalizedMessage(localizer, messageKey, args), cause));
  }

  public static String getLocalizedWarningMessage(
      Localizer localizer, String messageKey, Object... args) {
    return getPrefixedWarningMessage(localizer, getLocalizedMessage(localizer, messageKey, args));
  }

  public static String getPrefixedSystemMessage(Localizer localizer, String message) {
    return getPrefixedMessage(localizer, NORMAL_MESSAGE_LABEL_KEY, message);
  }

  public static String getPrefixedWarningMessage(Localizer localizer, String message) {
    return getPrefixedMessage(localizer, WARNING_MESSAGE_LABEL_KEY, message);
  }

  public static String getPrefixedErrorMessage(Localizer localizer, String message) {
    return getPrefixedMessage(localizer, ERROR_MESSAGE_LABEL_KEY, message);
  }

  public static boolean isSystemMessage(Localizer localizer, String message) {
    if (message == null) {
      return false;
    }
    String strippedMessage = message.stripLeading();
    return getMessagePrefixes(localizer).stream().anyMatch(strippedMessage::startsWith);
  }

  public static String getMessagePrefixPattern(Localizer localizer) {
    return String.join("|", getMessagePrefixes(localizer).stream().map(Pattern::quote).toList());
  }

  public static void appendConfigurationWarningMessages(
      Configuration config, Localizer localizer, List<String> messages) {
    messages.addAll(getConfigurationWarningMessages(config, localizer));
  }

  public static List<String> getConfigurationWarningMessages(
      Configuration config, Localizer localizer) {
    Set<String> unknownEnumSettings = config.getUnknownEnumSettings();
    if (unknownEnumSettings.isEmpty()) {
      return List.of();
    }
    return unknownEnumSettings.stream()
        .map(key -> getLocalizedWarningMessage(localizer, UNKNOWN_ENUM_CONFIG_WARNING_KEY, key))
        .toList();
  }

  private static String getPrefixedMessage(Localizer localizer, String labelKey, String message) {
    if (message == null) {
      return null;
    }
    String prefix = getMessagePrefix(localizer, labelKey);
    if (prefix.isEmpty() || isSystemMessage(localizer, message)) {
      return message;
    }
    return prefix + ' ' + message;
  }

  private static List<String> getMessagePrefixes(Localizer localizer) {
    List<String> prefixes = new ArrayList<>();
    prefixes.add(getMessagePrefix(localizer, NORMAL_MESSAGE_LABEL_KEY));
    prefixes.add(getMessagePrefix(localizer, WARNING_MESSAGE_LABEL_KEY));
    prefixes.add(getMessagePrefix(localizer, ERROR_MESSAGE_LABEL_KEY));
    return prefixes.stream().filter(prefix -> !prefix.isEmpty()).toList();
  }

  private static String getMessagePrefix(Localizer localizer, String labelKey) {
    String pluginPrefix =
        Optional.ofNullable(localizer.getText(PLUGIN_MESSAGE_PREFIX_KEY)).orElse("").trim();
    String label = Optional.ofNullable(localizer.getText(labelKey)).orElse("").trim();
    if (pluginPrefix.isEmpty() || label.isEmpty()) {
      return "";
    }
    return pluginPrefix + ' ' + label + ':';
  }

  private static String format(String message, Object... args) {
    if (args == null || args.length == 0) {
      return message;
    }
    return String.format(message, args);
  }

  private static String appendFailureReason(Localizer localizer, String message, Throwable cause) {
    String reason = getFailureReason(cause);
    if (message == null || reason == null || reason.isEmpty()) {
      return message;
    }
    return message + ".\n\n" + localizer.getText(ERROR_REASON_LABEL_KEY) + ": " + reason;
  }

  private static String getFailureReason(Throwable cause) {
    Throwable reasonCause = getMostSpecificCause(cause);
    if (reasonCause == null
        || reasonCause.getMessage() == null
        || reasonCause.getMessage().isBlank()) {
      return null;
    }
    String rawReason = reasonCause.toString().replaceAll("\\s+", " ").trim();
    return getJsonErrorMessage(rawReason).orElse(rawReason);
  }

  private static Throwable getMostSpecificCause(Throwable cause) {
    Throwable reasonCause = cause;
    while (reasonCause != null && reasonCause.getCause() != null) {
      reasonCause = reasonCause.getCause();
    }
    return reasonCause;
  }

  private static Optional<String> getJsonErrorMessage(String reason) {
    JsonObject root = JsonUtils.parseJsonObjectFromText(reason);
    if (root == null) {
      return Optional.empty();
    }
    JsonObject error = JsonUtils.getObject(root, "error");
    return Optional.ofNullable(JsonUtils.getNonBlankString(error, "message"))
        .or(() -> Optional.ofNullable(JsonUtils.getNonBlankString(root, "message")))
        .or(() -> Optional.ofNullable(JsonUtils.getNonBlankString(root, "error_description")));
  }
}
