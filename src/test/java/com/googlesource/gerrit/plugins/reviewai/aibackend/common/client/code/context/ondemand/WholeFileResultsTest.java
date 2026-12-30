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

package com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.code.context.ondemand;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Optional;
import org.junit.Test;

public class WholeFileResultsTest {
  private static final String GET_CONTENT = OnDemandCodeContextTools.GET_CONTENT;
  private static final String GREP = OnDemandCodeContextTools.GREP;

  @Test
  public void laterCallsOnAFileReturnedWholePointToThatResult() {
    WholeFileResults results = new WholeFileResults();
    results.record(GET_CONTENT, "{\"file_path\":\"conf/confsrv.c\"}", "int main(void);\n", 1);

    String expected = String.format(WholeFileResults.ALREADY_SHOWN, "conf/confsrv.c", 1);
    assertEquals(
        Optional.of(expected),
        results.answer(GREP, "{\"string\":\"bufSize\",\"path\":\"/conf/confsrv.c\"}"));
    assertEquals(
        Optional.of(expected), results.answer(GET_CONTENT, "{\"file_path\":\"conf/confsrv.c\"}"));
  }

  @Test
  public void otherFilesAndSearchesWithoutAPathRunNormally() {
    WholeFileResults results = new WholeFileResults();
    results.record(GET_CONTENT, "{\"file_path\":\"conf/confsrv.c\"}", "int main(void);\n", 1);

    assertTrue(results.answer(GREP, "{\"string\":\"bufSize\"}").isEmpty());
    assertTrue(results.answer(GREP, "{\"string\":\"x\",\"path\":\"conf/\"}").isEmpty());
    assertTrue(results.answer(GET_CONTENT, "{\"file_path\":\"conf/other.c\"}").isEmpty());
    assertTrue(results.answer(OnDemandCodeContextTools.TREE, "{\"subdir\":\"conf\"}").isEmpty());
    assertTrue(results.answer(GREP, "not json").isEmpty());
  }

  @Test
  public void partialResultsAreNotRecorded() {
    WholeFileResults results = new WholeFileResults();
    results.record(GET_CONTENT, "{\"file_path\":\"a.c\"}", "CONTEXT NOT PROVIDED", 1);
    results.record(
        GET_CONTENT,
        "{\"file_path\":\"b.c\"}",
        String.format(OnDemandCodeContextTools.SHOWN_IN_FULL, "b.c"),
        1);
    results.record(
        GET_CONTENT,
        "{\"file_path\":\"c.c\"}",
        "text\n\n[File truncated: showing the first 64 KB of 80 KB. Use grep ...]",
        1);
    results.record(GET_CONTENT, "{\"file_path\":\"d.bin\"}", "BINARY FILE (12 bytes): ...", 1);
    results.record(GREP, "{\"string\":\"x\",\"path\":\"e.c\"}", "e.c:1: x", 1);

    for (String path : new String[] {"a.c", "b.c", "c.c", "d.bin", "e.c"}) {
      assertTrue(path, results.answer(GET_CONTENT, "{\"file_path\":\"" + path + "\"}").isEmpty());
    }
  }

  @Test
  public void filesShownWholeByACallForSeveralFilesAreRecorded() {
    WholeFileResults results = new WholeFileResults();
    results.record(
        GET_CONTENT,
        "{\"files\":[{\"path\":\"a.c\"},{\"path\":\"b.c\",\"start_line\":5}]}",
        "## a.c lines 1-2 of 2 (not changed by this patch set)\n1 x\n2 y\n\n## b.c lines 5-6 of 6\n5 z",
        3);

    assertEquals(
        Optional.of(String.format(WholeFileResults.ALREADY_SHOWN, "a.c", 3)),
        results.answer(GET_CONTENT, "{\"files\":[{\"path\":\"a.c\",\"start_line\":1}]}"));
    assertTrue(results.answer(GET_CONTENT, "{\"files\":[{\"path\":\"b.c\"}]}").isEmpty());
    assertTrue(
        results
            .answer(GET_CONTENT, "{\"files\":[{\"path\":\"a.c\"},{\"path\":\"b.c\"}]}")
            .isEmpty());
  }

  @Test
  public void firstRoundIsKept() {
    WholeFileResults results = new WholeFileResults();
    results.record(GET_CONTENT, "{\"file_path\":\"a.c\"}", "x", 2);
    results.record(GET_CONTENT, "{\"file_path\":\"a.c\"}", "x", 5);

    assertEquals(
        Optional.of(String.format(WholeFileResults.ALREADY_SHOWN, "a.c", 2)),
        results.answer(GET_CONTENT, "{\"file_path\":\"a.c\"}"));
  }
}
