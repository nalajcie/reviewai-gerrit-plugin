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
import static org.junit.Assert.assertNull;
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

    // the Markdown escape loses its backslash, also inside code
    assertEquals("use `MAX_SERVOS` here", content.getReplies().getFirst().getReply());
  }

  @Test
  public void dropsTheBackslashOfMarkdownEscapes() {
    String answer = "{\"replies\": [{\"reply\": \"a \\*must\\* fix, don\\'t \\# skip\"}]}";

    AiResponseContent content =
        GsonUtils.jsonToClassRepairingStrings(answer, AiResponseContent.class);

    assertEquals("a *must* fix, don't # skip", content.getReplies().getFirst().getReply());
  }

  @Test
  public void keepsAnInvalidEscapeBeforeALetterAsABackslash() {
    assertEquals(
        "{\"a\": \"C:\\\\Users \\\\d+ x\"}",
        GsonUtils.repairJsonStrings("{\"a\": \"C:\\Users \\d+ x\"}"));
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

  @Test
  public void findsTheJsonAnswerAfterReasoningText() {
    // Gemini wrote out its reasoning, with C code, after the last tool round and appended the
    // JSON answer, which has an invalid escape
    String answer =
        "No tool rounds left, but that's fine.\n\nLook at `alert_setText`:\n\n```\n"
            + "static int alert_setText(char *d, const char *s)\n{\n\tif (s == NULL) {\n"
            + "\t\treturn -1;\n\t}\n\tmemset(d, ' ', 8);\n\tdo {} while (0);\n}\n```\n"
            + "So the reset is missing.\n\n"
            + "{\n  \"replies\": [\n    {\"reply\": \"Reset the counter\", \"codeSnippet\":"
            + " \"int f(uint32_t \\*flag)\", \"lineNumber\": 566}\n  ]\n}";

    String json = GsonUtils.findLastJsonObject(answer, "replies");

    AiResponseContent content = GsonUtils.jsonToClass(json, AiResponseContent.class);
    assertEquals("Reset the counter", content.getReplies().getFirst().getReply());
    assertEquals("int f(uint32_t *flag)", content.getReplies().getFirst().getCodeSnippet());
  }

  @Test
  public void findsTheLastJsonObjectWithTheKey() {
    String answer =
        "Draft: {\"replies\": [{\"reply\": \"draft\"}]} and an example {\"x\": 1}.\n"
            + "Final: {\"replies\": [{\"reply\": \"final\"}]}\nDone.";

    String json = GsonUtils.findLastJsonObject(answer, "replies");

    assertEquals("{\"replies\": [{\"reply\": \"final\"}]}", json);
    assertEquals(
        "{\"replies\": [{\"reply\": \"final\"}]}", GsonUtils.findLastJsonObject(answer, null));
  }

  @Test
  public void findsNoJsonObjectInProseWithCode() {
    String answer = "In `f()`: `if (p == NULL) { return -1; }` and `do {} while (0);` look fine.";

    assertNull(GsonUtils.findLastJsonObject(answer, null));
    assertNull(GsonUtils.findLastJsonObject(null, null));
    assertNull(GsonUtils.findLastJsonObject("{\"replies\": [", "replies"));
  }
}
