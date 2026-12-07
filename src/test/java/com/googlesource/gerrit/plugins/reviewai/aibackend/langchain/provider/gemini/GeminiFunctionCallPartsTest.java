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

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import com.github.tomakehurst.wiremock.junit.WireMockRule;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.http.client.HttpClientBuilderLoader;
import dev.langchain4j.http.client.HttpMethod;
import dev.langchain4j.http.client.HttpRequest;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;

/** Parallel function calls through the Gemini client, against a recorded-shape fake API. */
public class GeminiFunctionCallPartsTest {
  private static final String CALLS_SIGNED_EACH =
      "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":["
          + "{\"functionCall\":{\"name\":\"grep\",\"args\":{\"string\":\"ps_init\"}},"
          + "\"thoughtSignature\":\"c2lnQQ==\"},"
          + "{\"functionCall\":{\"name\":\"get_content\",\"args\":{\"file_path\":\"src/a.c\"}},"
          + "\"thoughtSignature\":\"c2lnQg==\"}]},\"finishReason\":\"STOP\"}],"
          + "\"usageMetadata\":{\"promptTokenCount\":100,\"candidatesTokenCount\":20,"
          + "\"totalTokenCount\":150}}";
  private static final String CALLS_SIGNED_FIRST =
      CALLS_SIGNED_EACH.replace(",\"thoughtSignature\":\"c2lnQg==\"", "");
  private static final String ANSWER =
      "{\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"{}\","
          + "\"thoughtSignature\":\"c2lnQw==\"}]},\"finishReason\":\"STOP\"}],"
          + "\"usageMetadata\":{\"promptTokenCount\":200,\"candidatesTokenCount\":5,"
          + "\"totalTokenCount\":210}}";

  @Rule public WireMockRule wireMockRule = new WireMockRule(0);

  @Test
  public void sendsEachParallelCallBackWithItsOwnSignatureAndAllResultsInOneTurn() {
    JsonArray contents = secondRequestContents(CALLS_SIGNED_EACH);

    assertEquals(3, contents.size());
    JsonArray calls = contents.get(1).getAsJsonObject().getAsJsonArray("parts");
    assertEquals("c2lnQQ==", calls.get(0).getAsJsonObject().get("thoughtSignature").getAsString());
    assertEquals("c2lnQg==", calls.get(1).getAsJsonObject().get("thoughtSignature").getAsString());
    JsonObject results = contents.get(2).getAsJsonObject();
    assertEquals("user", results.get("role").getAsString());
    assertEquals(2, results.getAsJsonArray("parts").size());
    assertEquals(
        "grep",
        results
            .getAsJsonArray("parts")
            .get(0)
            .getAsJsonObject()
            .getAsJsonObject("functionResponse")
            .get("name")
            .getAsString());
  }

  @Test
  public void keepsTheSignatureOnTheFirstCallWhenOnlyItWasSigned() {
    JsonArray contents = secondRequestContents(CALLS_SIGNED_FIRST);

    assertEquals(3, contents.size());
    JsonArray calls = contents.get(1).getAsJsonObject().getAsJsonArray("parts");
    assertEquals("c2lnQQ==", calls.get(0).getAsJsonObject().get("thoughtSignature").getAsString());
    assertFalse(calls.get(1).getAsJsonObject().has("thoughtSignature"));
    assertEquals(2, contents.get(2).getAsJsonObject().getAsJsonArray("parts").size());
  }

  @Test
  public void leavesARequestWithoutFunctionCallsUnchanged() {
    HttpRequest request =
        HttpRequest.builder()
            .method(HttpMethod.POST)
            .url("http://localhost/v1beta/models/gemini-4-hydrogen:generateContent")
            .body("{\"contents\":[{\"role\":\"user\",\"parts\":[{\"text\":\"review\"}]}]}")
            .build();

    assertSame(request, GeminiFunctionCallParts.repair(request));
  }

  @Test
  public void ignoresAMalformedBody() {
    HttpRequest request =
        HttpRequest.builder()
            .method(HttpMethod.POST)
            .url("http://localhost/x")
            .body("{\"functionResponse\": not json")
            .build();

    assertSame(request, GeminiFunctionCallParts.repair(request));
    assertNull(
        GeminiFunctionCallParts.groupFunctionResponses(
            JsonParser.parseString("[{\"role\":\"user\",\"parts\":[{\"text\":\"a\"}]}]")
                .getAsJsonArray()));
  }

  private JsonArray secondRequestContents(String firstAnswer) {
    wireMockRule.stubFor(
        post(urlPathMatching(".*:generateContent"))
            .inScenario("tools")
            .whenScenarioStateIs(Scenario.STARTED)
            .willReturn(
                aResponse().withHeader("Content-Type", "application/json").withBody(firstAnswer))
            .willSetStateTo("answered"));
    wireMockRule.stubFor(
        post(urlPathMatching(".*:generateContent"))
            .inScenario("tools")
            .whenScenarioStateIs("answered")
            .willReturn(
                aResponse().withHeader("Content-Type", "application/json").withBody(ANSWER)));
    ChatModel model =
        GoogleAiGeminiChatModel.builder()
            .apiKey("test-key")
            .modelName("gemini-4-hydrogen")
            .baseUrl("http://localhost:" + wireMockRule.port() + "/v1beta")
            .maxRetries(0)
            .httpClientBuilder(
                GeminiCachedTokens.capturing(HttpClientBuilderLoader.loadHttpClientBuilder()))
            .returnThinking(true)
            .sendThinking(true)
            .build();
    List<ToolSpecification> tools =
        List.of(
            ToolSpecification.builder()
                .name("grep")
                .parameters(JsonObjectSchema.builder().addStringProperty("string").build())
                .build(),
            ToolSpecification.builder()
                .name("get_content")
                .parameters(JsonObjectSchema.builder().addStringProperty("file_path").build())
                .build());
    UserMessage question = UserMessage.from("Review the patch.");

    AiMessage calls =
        model
            .chat(ChatRequest.builder().messages(question).toolSpecifications(tools).build())
            .aiMessage();
    assertEquals(2, calls.toolExecutionRequests().size());
    model.chat(
        ChatRequest.builder()
            .messages(
                question,
                calls,
                ToolExecutionResultMessage.from(calls.toolExecutionRequests().get(0), "r1"),
                ToolExecutionResultMessage.from(calls.toolExecutionRequests().get(1), "r2"))
            .toolSpecifications(tools)
            .build());

    String body =
        wireMockRule.getAllServeEvents().stream()
            .map(event -> event.getRequest().getBodyAsString())
            .filter(requestBody -> requestBody.contains("functionResponse"))
            .findFirst()
            .orElseThrow();
    return JsonParser.parseString(body).getAsJsonObject().getAsJsonArray("contents");
  }
}
