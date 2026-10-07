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

package com.googlesource.gerrit.plugins.reviewai.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import com.google.gson.JsonSyntaxException;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.api.ai.AiResponseContent;
import org.junit.Test;

public class GsonUtilsTest {

  @Test
  public void repairsInvalidEscapeInAnAnswerString() {
    // Gemini wrote `\_` in a reply (change 20487): "Invalid escape sequence ... $.replies[0].reply"
    String answer = "{\"replies\": [{\"reply\": \"use `MAX\\_SERVOS` here\", \"lineNumber\": 3}]}";

    AiResponseContent content =
        GsonUtils.jsonToClassRepairingStrings(answer, AiResponseContent.class);

    assertEquals("use `MAX\\_SERVOS` here", content.getReplies().getFirst().getReply());
  }

  @Test
  public void repairsRawLineBreakInAString() {
    String answer = "{\"replies\": [{\"reply\": \"first line\nsecond line\"}]}";

    AiResponseContent content =
        GsonUtils.jsonToClassRepairingStrings(answer, AiResponseContent.class);

    assertEquals("first line\nsecond line", content.getReplies().getFirst().getReply());
  }

  @Test
  public void readsTheFirstValueWhenAnotherFollows() {
    // Gson: "malformed JSON at line 4 column 2" for a second object after the answer
    String answer = "{\"replies\": [\n  {\"reply\": \"first\"}\n]}\n{\"replies\": []}\n";

    AiResponseContent content =
        GsonUtils.jsonToClassRepairingStrings(answer, AiResponseContent.class);

    assertEquals("first", content.getReplies().getFirst().getReply());
  }

  @Test
  public void keepsValidEscapes() {
    String json = "{\"a\": \"q\\\" b\\\\ n\\n u\\u0041 s\\/\"}";

    assertEquals(json, GsonUtils.repairJsonStrings(json));
  }

  @Test
  public void leavesTextOutsideStringsUnchanged() {
    assertEquals("{\"a\": [1, 2]}\n", GsonUtils.repairJsonStrings("{\"a\": [1, 2]}\n"));
  }

  @Test
  public void throwsOriginalErrorWhenRepairDoesNotHelp() {
    assertThrows(
        JsonSyntaxException.class,
        () ->
            GsonUtils.jsonToClassRepairingStrings(
                "{\"replies\": [{\"reply\": \"x\\_\"", AiResponseContent.class));
  }
}
