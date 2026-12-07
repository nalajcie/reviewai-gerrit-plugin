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

package com.googlesource.gerrit.plugins.reviewai.aibackend.langchain.provider.gemini;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.langchain4j.http.client.HttpClient;
import dev.langchain4j.http.client.HttpClientBuilder;
import dev.langchain4j.http.client.HttpRequest;
import dev.langchain4j.http.client.SuccessfulHttpResponse;
import dev.langchain4j.http.client.sse.ServerSentEventListener;
import dev.langchain4j.http.client.sse.ServerSentEventParser;
import java.time.Duration;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;

/**
 * The cached input tokens of the last Gemini response on the current thread.
 *
 * <p>Gemini bills implicitly cached input at a tenth of the input price and reports it as {@code
 * usageMetadata.cachedContentTokenCount}, which LangChain4j 1.13 does not parse: every input token
 * was estimated at the full price. The HTTP client below reads the count from the response body.
 * Gemini chat calls run synchronously on the calling thread, so the count is read right after the
 * call on the same thread ({@link #take()}). Each request clears the previous count first, so a
 * failed request leaves none.
 */
@Slf4j
public final class GeminiCachedTokens {
  private static final ThreadLocal<Integer> LAST_RESPONSE = new ThreadLocal<>();

  private GeminiCachedTokens() {}

  /** Returns and clears the cached token count of the last Gemini response on this thread. */
  public static Optional<Integer> take() {
    Integer cached = LAST_RESPONSE.get();
    LAST_RESPONSE.remove();
    return Optional.ofNullable(cached);
  }

  static HttpClientBuilder capturing(HttpClientBuilder delegate) {
    return new CapturingBuilder(delegate);
  }

  static void capture(String responseBody) {
    LAST_RESPONSE.remove();
    if (responseBody == null || responseBody.isBlank()) {
      return;
    }
    try {
      JsonElement root = JsonParser.parseString(responseBody);
      if (!root.isJsonObject()) {
        return;
      }
      JsonObject usage = root.getAsJsonObject().getAsJsonObject("usageMetadata");
      if (usage != null && usage.has("cachedContentTokenCount")) {
        LAST_RESPONSE.set(usage.get("cachedContentTokenCount").getAsInt());
      }
    } catch (RuntimeException e) {
      log.debug("Could not read the cached token count of a Gemini response", e);
    }
  }

  /**
   * Gives a response without candidates one empty candidate. Gemini sometimes answers with no
   * candidates at all (only usage metadata, or a prompt feedback), and LangChain4j 1.13 then fails
   * with a NullPointerException ({@code candidates().get(0)}), which failed the whole review. With
   * an empty candidate it returns an empty answer, which the plugin asks for again.
   */
  static SuccessfulHttpResponse withCandidate(SuccessfulHttpResponse response) {
    String body = response.body();
    if (body == null || body.isBlank()) {
      return response;
    }
    try {
      JsonElement root = JsonParser.parseString(body);
      if (!root.isJsonObject()) {
        return response;
      }
      JsonObject object = root.getAsJsonObject();
      JsonElement candidates = object.get("candidates");
      if (candidates != null
          && candidates.isJsonArray()
          && !candidates.getAsJsonArray().isEmpty()) {
        return response;
      }
      log.warn(
          "Gemini answered without candidates (promptFeedback: {}); treating it as an empty"
              + " answer",
          object.get("promptFeedback"));
      JsonObject candidate = new JsonObject();
      candidate.addProperty("finishReason", "OTHER");
      JsonArray emptyCandidates = new JsonArray();
      emptyCandidates.add(candidate);
      object.add("candidates", emptyCandidates);
      return SuccessfulHttpResponse.builder()
          .statusCode(response.statusCode())
          .headers(response.headers())
          .body(object.toString())
          .build();
    } catch (RuntimeException e) {
      log.debug("Could not check the candidates of a Gemini response", e);
      return response;
    }
  }

  private record CapturingBuilder(HttpClientBuilder delegate) implements HttpClientBuilder {
    @Override
    public Duration connectTimeout() {
      return delegate.connectTimeout();
    }

    @Override
    public HttpClientBuilder connectTimeout(Duration timeout) {
      delegate.connectTimeout(timeout);
      return this;
    }

    @Override
    public Duration readTimeout() {
      return delegate.readTimeout();
    }

    @Override
    public HttpClientBuilder readTimeout(Duration timeout) {
      delegate.readTimeout(timeout);
      return this;
    }

    @Override
    public HttpClient build() {
      return new CapturingClient(delegate.build());
    }
  }

  private record CapturingClient(HttpClient delegate) implements HttpClient {
    @Override
    public SuccessfulHttpResponse execute(HttpRequest request) {
      LAST_RESPONSE.remove();
      SuccessfulHttpResponse response = delegate.execute(GeminiFunctionCallParts.repair(request));
      capture(response.body());
      return withCandidate(response);
    }

    @Override
    public void execute(
        HttpRequest request, ServerSentEventParser parser, ServerSentEventListener listener) {
      LAST_RESPONSE.remove();
      delegate.execute(GeminiFunctionCallParts.repair(request), parser, listener);
    }
  }
}
