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

import com.googlesource.gerrit.plugins.reviewai.utils.FileUtils;
import java.util.Collection;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Directives that apply only to some files: {@code [*.c, *.h] Rule text}. The rule is sent only
 * when the patch changes a file that matches one of the globs, so a Python project does not get the
 * rules of the C code. Globs without a slash match the file name in any directory.
 */
public final class FileScopedRules {
  private static final Pattern SCOPED = Pattern.compile("^\\[([^\\]]*[*./][^\\]]*)]\\s*(\\S.*)$");

  private FileScopedRules() {}

  /**
   * The rules for a patch with these files, without their file scope. With no known files every
   * rule is returned.
   */
  public static List<String> select(List<String> rules, Collection<String> files) {
    if (rules == null) {
      return List.of();
    }
    return rules.stream().filter(rule -> applies(rule, files)).map(FileScopedRules::text).toList();
  }

  /** The rule without its file scope. */
  public static String text(String rule) {
    Matcher matcher = SCOPED.matcher(rule);
    return matcher.matches() ? matcher.group(2) : rule;
  }

  private static boolean applies(String rule, Collection<String> files) {
    Matcher matcher = SCOPED.matcher(rule);
    if (files == null || files.isEmpty() || !matcher.matches()) {
      return true;
    }
    List<String> globs =
        Pattern.compile(",")
            .splitAsStream(matcher.group(1))
            .map(String::trim)
            .filter(glob -> !glob.isEmpty())
            .map(glob -> glob.contains("/") ? glob : "**/" + glob)
            .toList();
    return files.stream().anyMatch(file -> FileUtils.matchesAnyGlob(file, globs));
  }
}
