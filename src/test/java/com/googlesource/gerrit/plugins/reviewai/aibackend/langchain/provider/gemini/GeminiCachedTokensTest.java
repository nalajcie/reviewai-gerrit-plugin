/*
 * Copyright (c) 2026. The Android Open Source Project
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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Optional;
import org.junit.Test;

public class GeminiCachedTokensTest {
  @Test
  public void readsTheCachedTokensOfTheLastResponseOnce() {
    GeminiCachedTokens.capture(
        "{\"candidates\":[],\"usageMetadata\":{\"promptTokenCount\":18845,"
            + "\"cachedContentTokenCount\":16000,\"candidatesTokenCount\":470}}");

    assertEquals(Optional.of(16000), GeminiCachedTokens.take());
    assertTrue(GeminiCachedTokens.take().isEmpty());
  }

  @Test
  public void aResponseWithoutCachedTokensClearsTheLastCount() {
    GeminiCachedTokens.capture("{\"usageMetadata\":{\"cachedContentTokenCount\":5}}");
    GeminiCachedTokens.capture("{\"usageMetadata\":{\"promptTokenCount\":10}}");

    assertTrue(GeminiCachedTokens.take().isEmpty());
  }

  @Test
  public void malformedBodyIsIgnored() {
    GeminiCachedTokens.capture("not json");

    assertTrue(GeminiCachedTokens.take().isEmpty());
  }
}
