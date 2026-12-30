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

package com.googlesource.gerrit.plugins.reviewai.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.Account;
import com.google.gerrit.server.config.PluginConfig;
import com.googlesource.gerrit.plugins.reviewai.settings.AiProviderType;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class AnthropicConfigurationTest {

  @Test
  public void routesAnAnthropicModelWithItsToken() {
    Configuration config =
        config(
            Map.of(
                "aiTokens", new String[] {"Anthropic/sk-ant-test", "Gemini/g-test"},
                "aiModels", new String[] {"Anthropic/claude-sonnet-5-5"}),
            Map.of());

    assertEquals(
        new AiModelRoute(AiProviderType.ANTHROPIC, "claude-sonnet-5-5"),
        config.getSelectedAiModelRoute());
    assertEquals("sk-ant-test", config.getAiToken());
    assertEquals(Configuration.ANTHROPIC_DOMAIN, config.getAiDomain());
  }

  @Test
  public void offersTheClaude55ModelsByDefault() {
    Configuration config =
        config(
            Map.of(
                "aiTokens", new String[] {"Anthropic/sk-ant-test"},
                "aiProviders", new String[] {"Anthropic"}),
            Map.of());

    assertEquals(
        List.of(
            "Anthropic/claude-opus-5-6",
            "Anthropic/claude-sonnet-5-6",
            "Anthropic/claude-haiku-5-5"),
        config.getAiModels(false));
  }

  @Test
  public void defaultsTheAnthropicSettings() {
    Configuration config = config(Map.of(), Map.of());

    assertEquals("high", config.getAnthropicEffort());
    assertEquals(32000, config.getAnthropicMaxTokens());
    assertTrue(config.getAnthropicFallback());
    assertTrue(config.getAnthropicThinkFirst());
  }

  @Test
  public void haikuDefaultsToLessThinkingAndASmallerOutputLimit() {
    Map<String, String[]> haiku = Map.of("aiModels", new String[] {"Anthropic/claude-haiku-5-5"});

    assertEquals("medium", config(haiku, Map.of()).getAnthropicEffort());
    assertEquals(12000, config(haiku, Map.of()).getAnthropicMaxTokens());
    assertEquals("low", config(haiku, Map.of("anthropicEffort", "low")).getAnthropicEffort());
  }

  @Test
  public void appliesTheClaudeRelevanceThresholdOnlyToClaude() {
    Map<String, String> values = Map.of("filterCommentsRelevanceThreshold", "0.6");
    Configuration claude =
        config(Map.of("aiModels", new String[] {"Anthropic/claude-sonnet-5-5"}), values);
    Configuration gemini =
        config(Map.of("aiModels", new String[] {"Gemini/gemini-3.8-flash"}), values);
    Configuration claudeCustom =
        config(
            Map.of("aiModels", new String[] {"Anthropic/claude-opus-5-5"}),
            Map.of(
                "filterCommentsRelevanceThreshold", "0.6", "anthropicRelevanceThreshold", "0.3"));

    assertEquals(0.4, claude.getFilterCommentsRelevanceThreshold(), 0.0);
    assertEquals(0.6, gemini.getFilterCommentsRelevanceThreshold(), 0.0);
    assertEquals(0.3, claudeCustom.getFilterCommentsRelevanceThreshold(), 0.0);
  }

  @Test
  public void readsTheAnthropicSettings() {
    Configuration config =
        config(
            Map.of(),
            Map.of(
                "anthropicEffort",
                "high",
                "anthropicMaxTokens",
                "64000",
                "anthropicFallback",
                "false"));

    assertEquals("high", config.getAnthropicEffort());
    assertEquals(64000, config.getAnthropicMaxTokens());
    assertEquals(false, config.getAnthropicFallback());
  }

  private static Configuration config(Map<String, String[]> lists, Map<String, String> values) {
    PluginConfig global = mock(PluginConfig.class);
    PluginConfig project = mock(PluginConfig.class);
    when(global.getStringList(anyString()))
        .thenAnswer(invocation -> lists.getOrDefault(invocation.getArgument(0), new String[0]));
    when(project.getStringList(anyString())).thenReturn(new String[0]);
    when(global.getString(anyString(), anyString()))
        .thenAnswer(
            invocation ->
                values.getOrDefault(invocation.getArgument(0), invocation.getArgument(1)));
    when(global.getString(anyString(), org.mockito.ArgumentMatchers.isNull()))
        .thenAnswer(invocation -> values.get(invocation.getArgument(0)));
    when(global.getInt(anyString(), anyInt()))
        .thenAnswer(
            invocation ->
                values.containsKey(invocation.getArgument(0))
                    ? Integer.parseInt(values.get(invocation.getArgument(0)))
                    : invocation.getArgument(1));
    when(global.getBoolean(anyString(), anyBoolean()))
        .thenAnswer(
            invocation ->
                values.containsKey(invocation.getArgument(0))
                    ? Boolean.parseBoolean(values.get(invocation.getArgument(0)))
                    : invocation.getArgument(1));
    when(project.getInt(anyString(), anyInt())).thenAnswer(invocation -> invocation.getArgument(1));
    when(project.getBoolean(anyString(), anyBoolean()))
        .thenAnswer(invocation -> invocation.getArgument(1));
    return new Configuration(null, null, global, project, "ai@example.com", Account.id(1));
  }
}
