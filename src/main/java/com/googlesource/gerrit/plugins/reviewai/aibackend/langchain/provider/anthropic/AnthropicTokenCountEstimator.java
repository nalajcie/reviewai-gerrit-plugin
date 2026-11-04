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

package com.googlesource.gerrit.plugins.reviewai.aibackend.langchain.provider.anthropic;

import com.googlesource.gerrit.plugins.reviewai.aibackend.langchain.provider.FallbackTokenCountEstimator;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.TokenCountEstimator;

/**
 * A local estimate of Claude tokens, without a call to the token-counting endpoint per estimate:
 * the cl100k count scaled up by 30 %, the extra that the tokenizer of the Claude 5 / 5.5 models
 * (Sonnet 5, Haiku 5.5 and the Opus line since 4.7) counts for the same text. It sizes the plugin's
 * chat memory; the cost uses the token counts the API reports.
 */
public class AnthropicTokenCountEstimator implements TokenCountEstimator {
  private static final int SCALE_PERCENT = 130;

  private final TokenCountEstimator cl100k = new FallbackTokenCountEstimator();

  @Override
  public int estimateTokenCountInText(String text) {
    return scale(cl100k.estimateTokenCountInText(text));
  }

  @Override
  public int estimateTokenCountInMessage(ChatMessage message) {
    return scale(cl100k.estimateTokenCountInMessage(message));
  }

  @Override
  public int estimateTokenCountInMessages(Iterable<ChatMessage> messages) {
    return scale(cl100k.estimateTokenCountInMessages(messages));
  }

  static int scale(int tokens) {
    long scaled = ((long) tokens * SCALE_PERCENT + 99) / 100;
    return scaled > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) scaled;
  }
}
