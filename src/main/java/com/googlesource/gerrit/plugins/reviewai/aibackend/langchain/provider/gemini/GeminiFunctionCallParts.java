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
package com.googlesource.gerrit.plugins.reviewai.aibackend.langchain.provider.gemini;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.langchain4j.http.client.HttpRequest;
import java.util.ArrayList;
import java.util.List;
import lombok.extern.slf4j.Slf4j;

/**
 * Puts the parallel function calls of a Gemini conversation in the shape the API documents, which
 * LangChain4j 1.13 does not produce:
 *
 * <ul>
 *   <li>The results of one round's function calls go in one {@code user} content, one {@code
 *       functionResponse} part per call; LangChain4j sends a separate content per result, and
 *       Gemini checks that the turn after the function calls has as many responses as there were
 *       calls.
 *   <li>LangChain4j keeps the thought signatures of a response as one string, joined with blank
 *       lines, and sends it back on the first function call. A response that signed each of its
 *       calls thus came back with an invalid signature; the joined signatures are given back to the
 *       calls one each.
 * </ul>
 *
 * A request that needs neither is sent unchanged.
 */
@Slf4j
final class GeminiFunctionCallParts {
  private static final String SIGNATURE_SEPARATOR = "\n\n";

  private GeminiFunctionCallParts() {}

  static HttpRequest repair(HttpRequest request) {
    String body = request.body();
    if (body == null
        || (!body.contains("\"functionResponse\"") && !body.contains("\"thoughtSignature\""))) {
      return request;
    }
    try {
      JsonElement root = JsonParser.parseString(body);
      if (!root.isJsonObject()) {
        return request;
      }
      JsonObject object = root.getAsJsonObject();
      JsonElement contents = object.get("contents");
      if (contents == null || !contents.isJsonArray()) {
        return request;
      }
      boolean signaturesSplit = splitJoinedSignatures(contents.getAsJsonArray());
      JsonArray grouped = groupFunctionResponses(contents.getAsJsonArray());
      if (grouped == null && !signaturesSplit) {
        return request;
      }
      if (grouped != null) {
        object.add("contents", grouped);
      }
      return HttpRequest.builder()
          .method(request.method())
          .url(request.url())
          .headers(request.headers())
          .body(object.toString())
          .build();
    } catch (RuntimeException e) {
      log.debug("Could not check the function calls of a Gemini request", e);
      return request;
    }
  }

  /** The contents with consecutive function-response contents merged, or null if none were. */
  static JsonArray groupFunctionResponses(JsonArray contents) {
    JsonArray grouped = new JsonArray();
    JsonObject previous = null;
    boolean changed = false;
    for (JsonElement element : contents) {
      if (previous != null && isFunctionResponses(previous) && isFunctionResponses(element)) {
        JsonArray parts = new JsonArray();
        parts.addAll(previous.getAsJsonArray("parts"));
        parts.addAll(element.getAsJsonObject().getAsJsonArray("parts"));
        previous.add("parts", parts);
        changed = true;
        continue;
      }
      grouped.add(element);
      previous = element.isJsonObject() ? element.getAsJsonObject() : null;
    }
    return changed ? grouped : null;
  }

  /**
   * Gives each function call of a model content its own signature when the first call carries the
   * signatures of all of them joined; returns whether a content changed.
   */
  static boolean splitJoinedSignatures(JsonArray contents) {
    boolean changed = false;
    for (JsonElement element : contents) {
      if (!element.isJsonObject() || !element.getAsJsonObject().has("parts")) {
        continue;
      }
      List<JsonObject> calls = new ArrayList<>();
      for (JsonElement part : element.getAsJsonObject().getAsJsonArray("parts")) {
        if (part.isJsonObject() && part.getAsJsonObject().has("functionCall")) {
          calls.add(part.getAsJsonObject());
        }
      }
      if (calls.isEmpty() || !calls.get(0).has("thoughtSignature")) {
        continue;
      }
      String signature = calls.get(0).get("thoughtSignature").getAsString();
      if (!signature.contains(SIGNATURE_SEPARATOR)) {
        continue;
      }
      String[] signatures = signature.split(SIGNATURE_SEPARATOR);
      if (signatures.length == calls.size()) {
        for (int i = 0; i < calls.size(); i++) {
          calls.get(i).addProperty("thoughtSignature", signatures[i]);
        }
      } else {
        // Not one per call: the first signature is the one Gemini puts on the first call.
        calls.get(0).addProperty("thoughtSignature", signatures[0]);
      }
      changed = true;
    }
    return changed;
  }

  private static boolean isFunctionResponses(JsonElement element) {
    if (!element.isJsonObject()) {
      return false;
    }
    JsonObject content = element.getAsJsonObject();
    JsonElement role = content.get("role");
    JsonElement parts = content.get("parts");
    if (role == null
        || !"user".equals(role.getAsString())
        || parts == null
        || !parts.isJsonArray()
        || parts.getAsJsonArray().isEmpty()) {
      return false;
    }
    for (JsonElement part : parts.getAsJsonArray()) {
      if (!part.isJsonObject() || !part.getAsJsonObject().has("functionResponse")) {
        return false;
      }
    }
    return true;
  }
}
