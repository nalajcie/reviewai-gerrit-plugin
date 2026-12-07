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
import com.googlesource.gerrit.plugins.reviewai.settings.AiProviderType;
import org.eclipse.jgit.lib.Config;
import org.junit.Test;

public class SelectedAiModelTest {
  private static final String PLUGIN = "reviewai-gerrit-plugin";
  private static final AiModelRoute FLASH =
      new AiModelRoute(AiProviderType.GEMINI, "gemini-3.8-flash");
  private static final AiModelRoute PRO = new AiModelRoute(AiProviderType.GEMINI, "gemini-3.1-pro");

  @Test
  public void usesTheModelChosenInTheChat() throws Exception {
    Configuration config = config();

    assertFalse(config.isSelectedAiModelIgnored());
    assertEquals(PRO, config.getSelectedAiModelRoute());
    assertEquals("gemini-3.1-pro", config.getAiModel());
  }

  @Test
  public void automaticReviewsIgnoreTheModelChosenInTheChat() throws Exception {
    Configuration config = config();

    config.ignoreSelectedAiModel();

    assertTrue(config.isSelectedAiModelIgnored());
    assertEquals(FLASH, config.getSelectedAiModelRoute());
    assertEquals("gemini-3.8-flash", config.getAiModel());
  }

  @Test
  public void anExplicitRouteStillWinsInAnAutomaticReview() throws Exception {
    Configuration config = config();
    config.ignoreSelectedAiModel();

    assertEquals(PRO, config.withAiModelRoute(PRO, config::getSelectedAiModelRoute));
  }

  private static Configuration config() throws Exception {
    Config global = new Config();
    global.fromText(
        "[plugin \""
            + PLUGIN
            + "\"]\n"
            + "aiTokens = Gemini/g-test\n"
            + "aiProviders = Gemini\n"
            + "aiModels = Gemini/gemini-3.8-flash\n"
            + "aiModels = Gemini/gemini-3.1-pro\n"
            + "aiModelsDefault = Gemini/gemini-3.8-flash\n");
    // ConfigCreator merges the change's dynamic configuration into the project configuration.
    Config project = new Config();
    project.fromText("[plugin \"" + PLUGIN + "\"]\nselectedAiModel = Gemini/gemini-3.1-pro\n");
    return new Configuration(
        null,
        null,
        PluginConfig.createFromGerritConfig(PLUGIN, global),
        PluginConfig.createFromGerritConfig(PLUGIN, project),
        "ai@example.com",
        Account.id(1));
  }
}
