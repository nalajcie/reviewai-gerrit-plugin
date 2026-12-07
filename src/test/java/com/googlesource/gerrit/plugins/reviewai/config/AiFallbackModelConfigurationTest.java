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

import com.google.gerrit.entities.Account;
import com.google.gerrit.server.config.PluginConfig;
import com.googlesource.gerrit.plugins.reviewai.settings.AiProviderType;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.eclipse.jgit.lib.Config;
import org.junit.Test;

public class AiFallbackModelConfigurationTest {
  private static final String PLUGIN = "reviewai-gerrit-plugin";
  private static final String TOKENS =
      "aiTokens = Gemini/g-test\naiTokens = Anthropic/a-test\naiModels = Gemini/gemini-3.8-flash\n";

  @Test
  public void hasNoFallbackModelByDefault() throws Exception {
    assertEquals(Optional.empty(), config(TOKENS).getAiFallbackModelRoute());
  }

  @Test
  public void readsTheFallbackModelRoute() throws Exception {
    assertEquals(
        Optional.of(new AiModelRoute(AiProviderType.ANTHROPIC, "claude-sonnet-5-5")),
        config(TOKENS + "aiFallbackModel = Anthropic/claude-sonnet-5-5").getAiFallbackModelRoute());
  }

  @Test
  public void ignoresAFallbackModelWithoutTokenOrProvider() throws Exception {
    assertEquals(
        Optional.empty(),
        config("aiTokens = Gemini/g-test\naiFallbackModel = Anthropic/claude-sonnet-5-5")
            .getAiFallbackModelRoute());
    assertEquals(
        Optional.empty(),
        config(TOKENS + "aiFallbackModel = claude-sonnet-5-5").getAiFallbackModelRoute());
  }

  @Test
  public void handsTheModelRouteToAnotherThread() throws Exception {
    Configuration config = config(TOKENS);
    AiModelRoute sonnet = new AiModelRoute(AiProviderType.ANTHROPIC, "claude-sonnet-5-5");
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      Callable<AiModelRoute> task = config::getSelectedAiModelRoute;
      AiModelRoute withRoute =
          config.withAiModelRoute(
              sonnet,
              () -> executor.submit(Configuration.withCurrentAiModelRoute(config, task)).get());
      AiModelRoute withoutPropagation =
          config.withAiModelRoute(sonnet, () -> executor.submit(task).get());

      assertEquals(sonnet, withRoute);
      assertEquals(new AiModelRoute(AiProviderType.GEMINI, "gemini-3.8-flash"), withoutPropagation);
    } finally {
      executor.shutdownNow();
    }
  }

  private static Configuration config(String pluginSection) throws Exception {
    Config global = new Config();
    global.fromText("[plugin \"" + PLUGIN + "\"]\n" + pluginSection + "\n");
    return new Configuration(
        null,
        null,
        PluginConfig.createFromGerritConfig(PLUGIN, global),
        PluginConfig.createFromGerritConfig(PLUGIN, new Config()),
        "ai@example.com",
        Account.id(1));
  }
}
