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

package com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.prompt.agents.level0.singleagent;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import lombok.extern.slf4j.Slf4j;

/**
 * Reads Gerrit's own UI prompts (the "help me review" and "improve commit message" prompts of
 * Gerrit's AI prompt dialog) from the copy of Gerrit's {@code prompts.ts} bundled with the plugin.
 * Fork: they used to be downloaded from gerrit.googlesource.com on every review, which failed (HTTP
 * 503, timeouts) and logged a warning each time. The {@code reviewai.gerritUiPromptUrl} system
 * property still makes the plugin download them from a URL (base64, as gitiles serves {@code
 * ?format=TEXT}); a failed download falls back to the bundled copy.
 */
@Slf4j
final class GerritUiPromptLoader {
  public static final String PROMPTS_URL_PROPERTY = "reviewai.gerritUiPromptUrl";
  static final String BUNDLED_PROMPTS_RESOURCE = "config/gerritUiPrompts.ts";

  private static final String HELP_ME_REVIEW_PROMPT = "HELP_ME_REVIEW_PROMPT";
  private static final String IMPROVE_COMMIT_MESSAGE_PROMPT = "IMPROVE_COMMIT_MESSAGE";
  private static final HttpClient HTTP_CLIENT =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
  private static volatile String bundledPromptsSource;

  private GerritUiPromptLoader() {}

  static String resolveReviewInstructions(String fallbackPrompt) {
    return resolvePromptInstructions(HELP_ME_REVIEW_PROMPT, fallbackPrompt);
  }

  static String resolveCommitMessageInstructions(String fallbackPrompt) {
    return resolvePromptInstructions(IMPROVE_COMMIT_MESSAGE_PROMPT, fallbackPrompt);
  }

  private static String resolvePromptInstructions(String promptConstant, String fallbackPrompt) {
    try {
      String prompt = extractTemplateLiteral(getPromptsSource(promptConstant), promptConstant);
      String normalizedPrompt = normalizePrompt(prompt);
      if (!normalizedPrompt.isBlank()) {
        return normalizedPrompt;
      }
    } catch (IOException | IllegalArgumentException e) {
      log.warn("Unable to read Gerrit UI prompt {}: {}", promptConstant, e.getMessage());
    }
    return fallbackPrompt;
  }

  private static String getPromptsSource(String promptConstant) throws IOException {
    String url = System.getProperty(PROMPTS_URL_PROPERTY);
    if (url != null && !url.isBlank()) {
      try {
        return fetchPromptsSource(url);
      } catch (IOException | IllegalArgumentException e) {
        log.info(
            "Unable to fetch Gerrit UI prompt {} from {} ({}); using the bundled copy",
            promptConstant,
            url,
            e.getMessage());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        log.info(
            "Interrupted while fetching Gerrit UI prompt {}; using the bundled copy",
            promptConstant);
      }
    }
    return getBundledPromptsSource();
  }

  static String getBundledPromptsSource() throws IOException {
    String source = bundledPromptsSource;
    if (source == null) {
      try (InputStream resource =
          GerritUiPromptLoader.class
              .getClassLoader()
              .getResourceAsStream(BUNDLED_PROMPTS_RESOURCE)) {
        if (resource == null) {
          throw new IOException("Missing bundled resource " + BUNDLED_PROMPTS_RESOURCE);
        }
        source = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
      }
      bundledPromptsSource = source;
    }
    return source;
  }

  private static String fetchPromptsSource(String url) throws IOException, InterruptedException {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).GET().build();
    HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    if (response.statusCode() != 200) {
      throw new IOException("Unexpected Gerrit prompts response: HTTP " + response.statusCode());
    }

    byte[] decodedContent = Base64.getDecoder().decode(response.body().trim());
    return new String(decodedContent, StandardCharsets.UTF_8);
  }

  private static String normalizePrompt(String prompt) {
    String normalizedPrompt = prompt.replace("\r\n", "\n").strip();
    int patchSectionStart = normalizedPrompt.indexOf("\nPatch:");
    if (patchSectionStart >= 0) {
      normalizedPrompt = normalizedPrompt.substring(0, patchSectionStart).strip();
    }
    return normalizedPrompt;
  }

  private static String extractTemplateLiteral(String source, String constantName) {
    String constantDeclaration = "export const " + constantName;
    int declarationStart = source.indexOf(constantDeclaration);
    if (declarationStart < 0) {
      throw new IllegalArgumentException("Constant not found: " + constantName);
    }

    int templateStart = source.indexOf('`', declarationStart);
    if (templateStart < 0) {
      throw new IllegalArgumentException("Template literal not found for: " + constantName);
    }

    StringBuilder value = new StringBuilder();
    boolean escaped = false;
    for (int i = templateStart + 1; i < source.length(); i++) {
      char ch = source.charAt(i);
      if (escaped) {
        switch (ch) {
          case '`':
          case '\\':
          case '$':
            value.append(ch);
            break;
          case 'n':
            value.append('\n');
            break;
          case 'r':
            value.append('\r');
            break;
          case 't':
            value.append('\t');
            break;
          case '\n':
            break;
          default:
            value.append('\\').append(ch);
            break;
        }
        escaped = false;
        continue;
      }

      if (ch == '\\') {
        escaped = true;
        continue;
      }
      if (ch == '`') {
        return value.toString().strip();
      }
      value.append(ch);
    }

    throw new IllegalArgumentException("Unterminated template literal for: " + constantName);
  }
}
