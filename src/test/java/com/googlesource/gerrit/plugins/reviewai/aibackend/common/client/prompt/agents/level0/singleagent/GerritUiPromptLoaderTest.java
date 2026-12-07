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

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class GerritUiPromptLoaderTest {
  private static final String FALLBACK = "fallback prompt";

  private final WireMockServer server = new WireMockServer(options().dynamicPort());
  private String previousUrl;

  @Before
  public void setUp() {
    previousUrl = System.getProperty(GerritUiPromptLoader.PROMPTS_URL_PROPERTY);
    System.clearProperty(GerritUiPromptLoader.PROMPTS_URL_PROPERTY);
    server.start();
  }

  @After
  public void tearDown() {
    if (previousUrl == null) {
      System.clearProperty(GerritUiPromptLoader.PROMPTS_URL_PROPERTY);
    } else {
      System.setProperty(GerritUiPromptLoader.PROMPTS_URL_PROPERTY, previousUrl);
    }
    server.stop();
  }

  @Test
  public void usesTheBundledCommitMessagePromptWithoutDownloadingIt() {
    String prompt = GerritUiPromptLoader.resolveCommitMessageInstructions(FALLBACK);

    assertTrue(prompt, prompt.startsWith("You are a Git commit message expert"));
    assertFalse(prompt, prompt.contains("{{patch}}"));
    assertEquals(0, server.getAllServeEvents().size());
  }

  @Test
  public void usesTheBundledReviewPromptWithoutItsPatchSection() {
    String prompt = GerritUiPromptLoader.resolveReviewInstructions(FALLBACK);

    assertTrue(prompt, prompt.startsWith("You are a highly experienced code reviewer"));
    assertFalse(prompt, prompt.contains("{{patch}}"));
  }

  @Test
  public void fallsBackToTheBundledCopyWhenTheConfiguredDownloadFails() {
    server.stubFor(get(urlEqualTo("/prompts")).willReturn(aResponse().withStatus(503)));
    System.setProperty(GerritUiPromptLoader.PROMPTS_URL_PROPERTY, server.baseUrl() + "/prompts");

    String prompt = GerritUiPromptLoader.resolveCommitMessageInstructions(FALLBACK);

    assertTrue(prompt, prompt.startsWith("You are a Git commit message expert"));
    assertEquals(1, server.getAllServeEvents().size());
  }

  @Test
  public void usesTheConfiguredDownloadWhenItWorks() {
    String source = "export const IMPROVE_COMMIT_MESSAGE = `\nDownloaded prompt.\n`;\n";
    server.stubFor(
        get(urlEqualTo("/prompts"))
            .willReturn(
                aResponse()
                    .withBody(
                        Base64.getEncoder()
                            .encodeToString(source.getBytes(StandardCharsets.UTF_8)))));
    System.setProperty(GerritUiPromptLoader.PROMPTS_URL_PROPERTY, server.baseUrl() + "/prompts");

    assertEquals(
        "Downloaded prompt.", GerritUiPromptLoader.resolveCommitMessageInstructions(FALLBACK));
  }
}
