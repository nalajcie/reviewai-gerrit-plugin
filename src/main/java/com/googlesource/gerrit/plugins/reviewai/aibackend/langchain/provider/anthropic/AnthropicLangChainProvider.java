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

import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.googlesource.gerrit.plugins.reviewai.aibackend.langchain.model.LangChainProvider;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.interfaces.aibackend.langchain.provider.ILangChainProvider;
import dev.langchain4j.model.TokenCountEstimator;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;

/**
 * Claude through the official Anthropic Java SDK. {@code temperature} is ignored: the Claude 5.5
 * models reject sampling parameters; {@code anthropicEffort} sets how much they think.
 */
@Slf4j
public class AnthropicLangChainProvider implements ILangChainProvider {
  private static final Set<String> EFFORTS = Set.of("low", "medium", "high", "xhigh", "max");
  private static final String DEFAULT_EFFORT = "high";
  // aiDomain is one setting for all providers; another provider's default endpoint means "unset".
  private static final Set<String> OTHER_PROVIDER_DOMAINS =
      Set.of(
          Configuration.OPENAI_DOMAIN,
          Configuration.GEMINI_DOMAIN,
          Configuration.DEEPSEEK_DOMAIN,
          Configuration.MOONSHOT_DOMAIN,
          Configuration.OLLAMA_DOMAIN);

  @Override
  public LangChainProvider buildChatModel(Configuration config, double temperature) {
    String baseUrl = resolveBaseUrl(config.getAiDomain());
    BetaOutputConfig.Effort effort = effort(config.getAnthropicEffort());
    AnthropicChatModel model = modelBuilder(config, baseUrl).effort(effort).build();
    // The requests for the final answer after the tool budget think at low effort, like Gemini's
    // LOW thinking level: a final answer that keeps thinking runs away with output tokens.
    AnthropicChatModel finalAnswerModel =
        BetaOutputConfig.Effort.LOW.equals(effort)
            ? null
            : modelBuilder(config, baseUrl).effort(BetaOutputConfig.Effort.LOW).build();
    return new LangChainProvider(model, baseUrl, finalAnswerModel);
  }

  private static AnthropicChatModel.Builder modelBuilder(Configuration config, String baseUrl) {
    return AnthropicChatModel.builder()
        .apiKey(config.getAiToken())
        .baseUrl(baseUrl)
        .modelName(config.getAiModel())
        .maxTokens(config.getAnthropicMaxTokens())
        .serverSideFallback(config.getAnthropicFallback())
        .thinkFirst(config.getAnthropicThinkFirst())
        .timeout(Duration.ofSeconds(config.getAiConnectionTimeout()))
        .maxRetries(config.getAiConnectionMaxRetryAttempts());
  }

  static String resolveBaseUrl(String domain) {
    if (domain == null || domain.isBlank() || OTHER_PROVIDER_DOMAINS.contains(domain)) {
      return Configuration.ANTHROPIC_DOMAIN;
    }
    String normalized = domain.endsWith("/") ? domain.substring(0, domain.length() - 1) : domain;
    // The SDK appends /v1/messages itself.
    return normalized.endsWith("/v1")
        ? normalized.substring(0, normalized.length() - "/v1".length())
        : normalized;
  }

  static BetaOutputConfig.Effort effort(String configured) {
    String value = configured == null ? "" : configured.trim().toLowerCase(Locale.ROOT);
    if (!EFFORTS.contains(value)) {
      log.warn(
          "Ignoring invalid anthropicEffort `{}` (low, medium, high, xhigh or max); using {}",
          configured,
          DEFAULT_EFFORT);
      value = DEFAULT_EFFORT;
    }
    return BetaOutputConfig.Effort.of(value);
  }

  @Override
  public Optional<TokenCountEstimator> createTokenEstimator(Configuration config) {
    return Optional.of(new AnthropicTokenCountEstimator());
  }
}
