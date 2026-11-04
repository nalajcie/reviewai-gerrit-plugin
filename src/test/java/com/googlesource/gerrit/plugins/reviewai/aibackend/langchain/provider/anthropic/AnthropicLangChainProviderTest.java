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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.anthropic.models.beta.messages.BetaOutputConfig;
import com.googlesource.gerrit.plugins.reviewai.aibackend.langchain.model.LangChainProvider;
import com.googlesource.gerrit.plugins.reviewai.aibackend.langchain.provider.FallbackTokenCountEstimator;
import com.googlesource.gerrit.plugins.reviewai.aibackend.langchain.provider.LangChainProviderFactory;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.settings.AiProviderType;
import dev.langchain4j.model.TokenCountEstimator;
import org.junit.Test;

public class AnthropicLangChainProviderTest {
  private final AnthropicLangChainProvider provider = new AnthropicLangChainProvider();

  @Test
  public void isTheProviderOfTheAnthropicRoutes() {
    assertEquals(
        AiProviderType.ANTHROPIC, AiProviderType.fromConfigName("Anthropic").orElseThrow());
    assertEquals(
        AiProviderType.ANTHROPIC, AiProviderType.fromConfigName("anthropic").orElseThrow());
    assertTrue(
        LangChainProviderFactory.get(AiProviderType.ANTHROPIC)
            instanceof AnthropicLangChainProvider);
  }

  @Test
  public void buildsTheReviewModelAndALowEffortFinalAnswerModel() {
    LangChainProvider built = provider.buildChatModel(config("high"), 0.2);

    AnthropicChatModel model = (AnthropicChatModel) built.getModel();
    assertEquals("claude-sonnet-5-5", model.modelName());
    assertEquals(BetaOutputConfig.Effort.HIGH, model.effort());
    assertNull(model.defaultRequestParameters().temperature());
    assertNull(model.defaultRequestParameters().topP());
    assertNull(model.defaultRequestParameters().topK());
    assertEquals(Integer.valueOf(16000), model.defaultRequestParameters().maxOutputTokens());
    AnthropicChatModel finalAnswer = (AnthropicChatModel) built.getFinalAnswerModel();
    assertEquals(BetaOutputConfig.Effort.LOW, finalAnswer.effort());
    assertEquals(Configuration.ANTHROPIC_DOMAIN, built.getEndpoint());
  }

  @Test
  public void needsNoSeparateFinalAnswerModelAtLowEffort() {
    assertNull(provider.buildChatModel(config("low"), 0.2).getFinalAnswerModel());
  }

  @Test
  public void readsTheEffortCaseInsensitivelyAndFallsBackToMedium() {
    assertSame(BetaOutputConfig.Effort.MAX, AnthropicLangChainProvider.effort(" MAX "));
    assertSame(BetaOutputConfig.Effort.XHIGH, AnthropicLangChainProvider.effort("xhigh"));
    assertSame(BetaOutputConfig.Effort.MEDIUM, AnthropicLangChainProvider.effort("extreme"));
    assertSame(BetaOutputConfig.Effort.MEDIUM, AnthropicLangChainProvider.effort(null));
  }

  @Test
  public void usesTheAnthropicEndpointUnlessAiDomainNamesAnotherOne() {
    assertEquals(Configuration.ANTHROPIC_DOMAIN, AnthropicLangChainProvider.resolveBaseUrl(null));
    assertEquals(
        Configuration.ANTHROPIC_DOMAIN,
        AnthropicLangChainProvider.resolveBaseUrl(Configuration.OPENAI_DOMAIN));
    assertEquals(
        Configuration.ANTHROPIC_DOMAIN,
        AnthropicLangChainProvider.resolveBaseUrl(Configuration.GEMINI_DOMAIN));
    assertEquals(
        "https://proxy.example.com",
        AnthropicLangChainProvider.resolveBaseUrl("https://proxy.example.com/v1/"));
  }

  @Test
  public void hasAServerSideFallbackOnlyForOpusSonnetAndFable() {
    assertTrue(AnthropicChatModel.supportsServerSideFallback("claude-opus-5-5"));
    assertTrue(AnthropicChatModel.supportsServerSideFallback("claude-sonnet-5-5"));
    assertTrue(AnthropicChatModel.supportsServerSideFallback("claude-fable-5-1"));
    assertTrue(!AnthropicChatModel.supportsServerSideFallback("claude-haiku-5-5"));
    assertTrue(!AnthropicChatModel.supportsServerSideFallback("claude-sonnet-4-6"));
  }

  @Test
  public void estimatesTokensLocallyAboveTheCl100kCount() {
    TokenCountEstimator estimator = provider.createTokenEstimator(config("medium")).orElseThrow();
    String text = "int main(void) { return review(patch, \"context\"); }\n".repeat(20);

    int cl100k = new FallbackTokenCountEstimator().estimateTokenCountInText(text);
    assertEquals(
        AnthropicTokenCountEstimator.scale(cl100k), estimator.estimateTokenCountInText(text));
    assertTrue(estimator.estimateTokenCountInText(text) > cl100k);
    assertEquals(13, AnthropicTokenCountEstimator.scale(10));
    assertEquals(0, AnthropicTokenCountEstimator.scale(0));
  }

  private static Configuration config(String effort) {
    Configuration config = mock(Configuration.class);
    when(config.getAiDomain()).thenReturn(Configuration.OPENAI_DOMAIN);
    when(config.getAiToken()).thenReturn("sk-ant-test");
    when(config.getAiModel()).thenReturn("claude-sonnet-5-5");
    when(config.getAiConnectionTimeout()).thenReturn(180);
    when(config.getAiConnectionMaxRetryAttempts()).thenReturn(2);
    when(config.getAnthropicEffort()).thenReturn(effort);
    when(config.getAnthropicMaxTokens()).thenReturn(16000);
    when(config.getAnthropicFallback()).thenReturn(true);
    return config;
  }
}
