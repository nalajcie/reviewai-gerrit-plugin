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

import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.InternalServerException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.models.ErrorType;
import com.googlesource.gerrit.plugins.reviewai.errors.exceptions.AiCreditsExhaustedException;
import dev.langchain4j.exception.TimeoutException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.Locale;
import lombok.extern.slf4j.Slf4j;

/**
 * Maps the Anthropic SDK's exceptions to the ones the plugin tells apart in its error messages: a
 * rate limit (429) or an overloaded / failing service (529, 5xx) to LangChain4j's {@code
 * RateLimitException} / {@code InternalServerException} ("the AI service is overloaded"), a timeout
 * to its {@code TimeoutException}, and an account without credits to {@link
 * AiCreditsExhaustedException}.
 */
@Slf4j
final class AnthropicErrors {
  private static final int STATUS_BAD_REQUEST = 400;
  private static final int STATUS_PAYMENT_REQUIRED = 402;
  private static final int STATUS_TOO_MANY_REQUESTS = 429;
  private static final int STATUS_OVERLOADED = 529;
  private static final int STATUS_SERVER_ERROR = 500;
  // The API answers a request of an organization without credits with a 400 invalid_request_error
  // "Your credit balance is too low to access the Anthropic API. ..."; the error type does not
  // tell it apart from other invalid requests, so only this case reads the message text.
  private static final String CREDIT_BALANCE_TEXT = "credit balance is too low";

  private AnthropicErrors() {}

  static RuntimeException translate(RuntimeException e, String model, String baseUrl) {
    String description =
        String.format(
            "Anthropic request failed against `%s` with model `%s`: %s",
            baseUrl, model, describe(e));
    if (e instanceof AnthropicServiceException serviceException) {
      if (isCreditBalanceTooLow(serviceException)) {
        log.error(
            "Claude API credits are used up; requests fail until the credits refresh or an admin"
                + " adds credits. {}",
            description);
        return new AiCreditsExhaustedException(description, e);
      }
      if (isRateLimited(serviceException)) {
        return new dev.langchain4j.exception.RateLimitException(description, e);
      }
      if (isOverloaded(serviceException)) {
        return new dev.langchain4j.exception.InternalServerException(description, e);
      }
      return new RuntimeException(description, e);
    }
    if (isTimeout(e)) {
      return new TimeoutException(description, e);
    }
    return new RuntimeException(description, e);
  }

  static boolean isCreditBalanceTooLow(AnthropicServiceException e) {
    if (e.statusCode() == STATUS_PAYMENT_REQUIRED
        || e.errorType().map(ErrorType.BILLING_ERROR::equals).orElse(false)) {
      return true;
    }
    return e.statusCode() == STATUS_BAD_REQUEST
        && errorText(e).toLowerCase(Locale.ROOT).contains(CREDIT_BALANCE_TEXT);
  }

  private static boolean isRateLimited(AnthropicServiceException e) {
    return e instanceof RateLimitException
        || e.statusCode() == STATUS_TOO_MANY_REQUESTS
        || e.errorType().map(ErrorType.RATE_LIMIT_ERROR::equals).orElse(false);
  }

  private static boolean isOverloaded(AnthropicServiceException e) {
    return e instanceof InternalServerException
        || e.statusCode() == STATUS_OVERLOADED
        || e.statusCode() >= STATUS_SERVER_ERROR
        || e.errorType().map(ErrorType.OVERLOADED_ERROR::equals).orElse(false);
  }

  static boolean isTimeout(Throwable throwable) {
    for (Throwable cause = throwable; cause != null; cause = cause.getCause()) {
      if (cause instanceof SocketTimeoutException
          || cause instanceof java.util.concurrent.TimeoutException
          || cause instanceof InterruptedIOException
              && cause.getMessage() != null
              && cause.getMessage().toLowerCase(Locale.ROOT).contains("timeout")) {
        return true;
      }
      if (cause.getCause() == cause) {
        break;
      }
    }
    return false;
  }

  private static String errorText(AnthropicServiceException e) {
    String body = e.body() == null ? "" : String.valueOf(e.body());
    return (e.getMessage() == null ? "" : e.getMessage()) + " " + body;
  }

  static String describe(Throwable throwable) {
    if (throwable instanceof AnthropicServiceException serviceException) {
      return String.format(
          "status=%s type=%s body=%s",
          serviceException.statusCode(),
          serviceException.errorType().map(ErrorType::asString).orElse(""),
          serviceException.body());
    }
    String message = throwable.getMessage();
    return message != null && !message.isBlank() ? message : throwable.getClass().getSimpleName();
  }
}
