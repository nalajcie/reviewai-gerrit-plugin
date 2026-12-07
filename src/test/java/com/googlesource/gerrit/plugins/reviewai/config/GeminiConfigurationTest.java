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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gerrit.entities.Account;
import com.google.gerrit.server.config.PluginConfig;
import java.util.List;
import java.util.Optional;
import org.eclipse.jgit.errors.ConfigInvalidException;
import org.eclipse.jgit.lib.Config;
import org.junit.Test;

public class GeminiConfigurationTest {
  private static final String PLUGIN = "reviewai-gerrit-plugin";

  @Test
  public void leavesTheGeminiThinkingLevelToTheModelByDefault() throws Exception {
    Configuration config = config("");

    assertEquals(Optional.empty(), config.getGeminiThinkingLevel());
    assertTrue(config.getUnknownEnumSettings().isEmpty());
  }

  @Test
  public void readsTheGeminiThinkingLevelInAnyCase() throws Exception {
    assertEquals(
        Optional.of(Configuration.GeminiThinkingLevel.HIGH),
        config("geminiThinkingLevel = high").getGeminiThinkingLevel());
    assertEquals(
        Optional.of(Configuration.GeminiThinkingLevel.LOW),
        config("geminiThinkingLevel = LOW").getGeminiThinkingLevel());
  }

  @Test
  public void reportsAnUnknownGeminiThinkingLevelAndIgnoresIt() throws Exception {
    Configuration config = config("geminiThinkingLevel = max");

    assertEquals(Optional.empty(), config.getGeminiThinkingLevel());
    assertTrue(config.getUnknownEnumSettings().contains("geminiThinkingLevel"));
  }

  @Test
  public void offersGemini4ByDefault() throws Exception {
    Configuration config = config("aiTokens = Gemini/g-test\naiProviders = Gemini");

    List<String> models = config.getAiModels(false);

    assertEquals("Gemini/gemini-4-hydrogen", models.get(0));
    assertEquals("Gemini/gemini-4-neon", models.get(1));
    assertTrue(models.contains("Gemini/gemini-2.5-flash"));
    assertFalse(models.contains("Gemini/gemini-4-carbon"));
  }

  private static Configuration config(String pluginSection) throws ConfigInvalidException {
    Config global = new Config();
    global.fromText("[plugin \"" + PLUGIN + "\"]\n" + pluginSection + "\n");
    PluginConfig globalConfig = PluginConfig.createFromGerritConfig(PLUGIN, global);
    PluginConfig projectConfig = PluginConfig.createFromGerritConfig(PLUGIN, new Config());
    return new Configuration(
        null, null, globalConfig, projectConfig, "ai@example.com", Account.id(1));
  }
}
