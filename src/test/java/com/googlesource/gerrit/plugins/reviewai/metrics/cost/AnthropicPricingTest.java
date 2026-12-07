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

package com.googlesource.gerrit.plugins.reviewai.metrics.cost;

import static org.junit.Assert.assertEquals;

import com.googlesource.gerrit.plugins.reviewai.config.AiModelRoute;
import com.googlesource.gerrit.plugins.reviewai.settings.AiProviderType;
import java.util.List;
import org.junit.Test;

public class AnthropicPricingTest {
  private final AiPricingCatalog catalog = new AiPricingCatalog(List.of());

  @Test
  public void pricesSonnetCacheReadsAndCacheWritesSeparately() {
    // input_tokens=1000, cache_creation_input_tokens=2000, cache_read_input_tokens=10000
    DetailedTokenUsage usage = new DetailedTokenUsage(13000, 500, 13500, 10000, 2000);

    // 1000 x $2 + 10000 x $0.10 + 2000 x $2.50 + 500 x $10 per MTok = $0.013
    assertEquals(
        13_000_000L,
        AiCostCalculator.calculateNanoUsd(pricing("claude-sonnet-5-5"), usage).orElseThrow());
  }

  @Test
  public void pricesOpus() {
    DetailedTokenUsage usage = new DetailedTokenUsage(1000, 1000, 2000, 0, 0);

    assertEquals(
        24_000_000L,
        AiCostCalculator.calculateNanoUsd(pricing("claude-opus-5-5"), usage).orElseThrow());
    // a cache read costs 0.05x the input price
    assertEquals(
        200_000L,
        AiCostCalculator.calculateNanoUsd(
                pricing("claude-opus-5-5"), new DetailedTokenUsage(1000, 0, 1000, 1000, 0))
            .orElseThrow());
  }

  @Test
  public void pricesHaikuPromptsAbove100kTokensAtTheLongRates() {
    ModelPricing haiku = pricing("claude-haiku-5-5");

    assertEquals(
        10_500_000L,
        AiCostCalculator.calculateNanoUsd(haiku, new DetailedTokenUsage(100000, 1000, 101000, 0, 0))
            .orElseThrow());
    assertEquals(
        52_500_500L,
        AiCostCalculator.calculateNanoUsd(haiku, new DetailedTokenUsage(100001, 1000, 101001, 0, 0))
            .orElseThrow());
    // long tier: 10000 x $0.50 + 100000 cache reads x $0.05 + 1000 cache writes x $0.625
    assertEquals(
        10_625_000L,
        AiCostCalculator.calculateNanoUsd(
                haiku, new DetailedTokenUsage(111000, 0, 111000, 100000, 1000))
            .orElseThrow());
  }

  @Test
  public void aiPricingOverridesAClaudeRoute() {
    AiPricingCatalog overridden =
        new AiPricingCatalog(
            List.of(
                "Anthropic/claude-sonnet-5-5,input=3,cachedInput=0.3,cacheWrite=3.75,output=15"));

    assertEquals(
        18_000_000L,
        AiCostCalculator.calculateNanoUsd(
                overridden
                    .find(new AiModelRoute(AiProviderType.ANTHROPIC, "claude-sonnet-5-5"))
                    .orElseThrow(),
                new DetailedTokenUsage(1000, 1000, 2000, 0, 0))
            .orElseThrow());
  }

  private ModelPricing pricing(String model) {
    return catalog.find(new AiModelRoute(AiProviderType.ANTHROPIC, model)).orElseThrow();
  }
}
