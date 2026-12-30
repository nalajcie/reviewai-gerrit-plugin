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

package com.googlesource.gerrit.plugins.reviewai.aibackend.langchain.provider;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ModelCompatibilityTest {

  @Test
  public void geminiFromVersion3TakesNoTemperature() {
    assertFalse(ModelCompatibility.supportsTemperature("gemini-3.8-flash"));
    assertFalse(ModelCompatibility.supportsTemperature("gemini-3.1-pro-preview"));
    assertFalse(ModelCompatibility.supportsTemperature("gemini-4-flash"));
    assertFalse(ModelCompatibility.supportsTemperature("gemini-12.0-pro"));
  }

  @Test
  public void gemini4TakesNoTemperatureAndAThinkingLevel() {
    assertFalse(ModelCompatibility.supportsTemperature("gemini-4-hydrogen"));
    assertFalse(ModelCompatibility.supportsTemperature("gemini-4-neon"));
    assertTrue(ModelCompatibility.supportsGeminiThinkingLevel("gemini-4-hydrogen"));
    assertTrue(ModelCompatibility.supportsGeminiThinkingLevel("gemini-4-neon"));
    assertTrue(ModelCompatibility.supportsGeminiThinkingLevel("gemini-3.1-pro"));
    assertTrue(ModelCompatibility.supportsGeminiThinkingLevel("gemini-12.0-pro"));
  }

  @Test
  public void geminiNamesWithoutAVersionCountAsTheNewest() {
    assertFalse(ModelCompatibility.supportsTemperature("gemini-helium"));
    assertFalse(ModelCompatibility.supportsTemperature("gemini-flash-latest"));
    assertTrue(ModelCompatibility.supportsGeminiThinkingLevel("gemini-helium"));
    assertTrue(ModelCompatibility.supportsTemperature("gemini-pro"));
  }

  @Test
  public void olderGeminiAndOtherModelsTakeNoThinkingLevel() {
    assertFalse(ModelCompatibility.supportsGeminiThinkingLevel("gemini-2.5-flash"));
    assertFalse(ModelCompatibility.supportsGeminiThinkingLevel("gpt-6-sol"));
    assertFalse(ModelCompatibility.supportsGeminiThinkingLevel("gemini-pro"));
    assertFalse(ModelCompatibility.supportsGeminiThinkingLevel(null));
  }

  @Test
  public void olderGeminiAndOtherModelsTakeTemperature() {
    assertTrue(ModelCompatibility.supportsTemperature("gemini-2.5-flash"));
    assertTrue(ModelCompatibility.supportsTemperature("gemini-1.5-pro"));
    assertTrue(ModelCompatibility.supportsTemperature("gpt-4.1"));
    assertTrue(ModelCompatibility.supportsTemperature(null));
  }
}
