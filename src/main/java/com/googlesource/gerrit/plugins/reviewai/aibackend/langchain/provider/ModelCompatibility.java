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

package com.googlesource.gerrit.plugins.reviewai.aibackend.langchain.provider;

import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ModelCompatibility {
  private static final String GPT_5_5_MODEL_PREFIX = "gpt-5.5";
  private static final String GPT_5_6_MODEL_PREFIX = "gpt-5.6";
  private static final String GPT_6_MODEL_PREFIX = "gpt-6";
  private static final String KIMI_K_MODEL_PREFIX = "kimi-k";
  private static final Set<String> TEMPERATURE_UNSUPPORTED_MODEL_PREFIXES =
      Set.of(GPT_5_5_MODEL_PREFIX, GPT_5_6_MODEL_PREFIX, GPT_6_MODEL_PREFIX, KIMI_K_MODEL_PREFIX);
  private static final Pattern GEMINI_MAJOR_VERSION = Pattern.compile("^gemini-(\\d+)");
  private static final Pattern GEMINI_WITHOUT_VERSION =
      Pattern.compile("^gemini-(?!pro(-vision)?$)[a-z]");
  // Gemini 3 and later use fixed sampling (temperature, top_p and top_k have no effect since 3.6
  // Flash), and Google announced that upcoming models reject requests that set them.
  private static final int GEMINI_FIXED_SAMPLING_MAJOR_VERSION = 3;
  // Gemini 3 replaced thinking_budget with thinking_level; Gemini 4 keeps it.
  private static final int GEMINI_THINKING_LEVEL_MAJOR_VERSION = 3;

  private ModelCompatibility() {}

  public static boolean supportsTemperature(String model) {
    return model == null
        || (TEMPERATURE_UNSUPPORTED_MODEL_PREFIXES.stream().noneMatch(model::startsWith)
            && !isGeminiWithFixedSampling(model));
  }

  /** Whether a Gemini model takes {@code thinking_level} (Gemini 3 and later, e.g. 4 Hydrogen). */
  public static boolean supportsGeminiThinkingLevel(String model) {
    return geminiMajorVersion(model) >= GEMINI_THINKING_LEVEL_MAJOR_VERSION;
  }

  private static boolean isGeminiWithFixedSampling(String model) {
    return geminiMajorVersion(model) >= GEMINI_FIXED_SAMPLING_MAJOR_VERSION;
  }

  /**
   * The major version of a {@code gemini-<major>...} model name, or -1 for other names. Names
   * without a version, such as {@code gemini-helium} or {@code gemini-flash-latest}, count as newer
   * than the versioned ones (except the original {@code gemini-pro}).
   */
  private static int geminiMajorVersion(String model) {
    if (model == null) {
      return -1;
    }
    if (GEMINI_WITHOUT_VERSION.matcher(model).find()) {
      return Integer.MAX_VALUE;
    }
    Matcher matcher = GEMINI_MAJOR_VERSION.matcher(model);
    if (!matcher.find()) {
      return -1;
    }
    try {
      return Integer.parseInt(matcher.group(1));
    } catch (NumberFormatException e) {
      return -1;
    }
  }
}
