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

package com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.prompt;

import static org.junit.Assert.assertEquals;

import java.util.List;
import java.util.Set;
import org.junit.Test;

public class FileScopedRulesTest {
  private static final String C_RULE = "[*.c, *.h] Conditions must be boolean.";
  private static final String MAKE_RULE = "[Makefile,*.mk] Use DEPS.";
  private static final String TREE_RULE = "[osd/**] Units are SI.";
  private static final String ANY_RULE = "No dead code.";
  private static final List<String> RULES = List.of(C_RULE, MAKE_RULE, TREE_RULE, ANY_RULE);

  @Test
  public void aRuleIsSentWhenTheChangeHasAMatchingFile() {
    assertEquals(
        List.of("Conditions must be boolean.", "No dead code."),
        FileScopedRules.select(RULES, Set.of("src/main.c", "README.md")));
    assertEquals(
        List.of("Use DEPS.", "No dead code."), FileScopedRules.select(RULES, Set.of("Makefile")));
    assertEquals(
        List.of("Units are SI.", "No dead code."),
        FileScopedRules.select(RULES, Set.of("osd/ui/view.py")));
  }

  @Test
  public void filesOfAReviewGroupMatchBelowTheirPrefix() {
    assertEquals(
        List.of("Conditions must be boolean.", "No dead code."),
        FileScopedRules.select(RULES, Set.of("reviewai-topic-change-1/libs/main.c")));
  }

  @Test
  public void withoutKnownFilesEveryRuleIsSentWithoutItsScope() {
    assertEquals(
        List.of("Conditions must be boolean.", "Use DEPS.", "Units are SI.", "No dead code."),
        FileScopedRules.select(RULES, Set.of()));
  }

  @Test
  public void otherBracketsAreText() {
    assertEquals("[nit] keep it", FileScopedRules.text("[nit] keep it"));
    assertEquals(List.of(), FileScopedRules.select(null, Set.of()));
  }
}
