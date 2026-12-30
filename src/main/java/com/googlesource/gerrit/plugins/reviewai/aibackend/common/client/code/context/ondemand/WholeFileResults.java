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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * The files that get_content returned whole during one tool conversation. A later get_content or
 * grep on such a file is answered with a pointer to that result: the model kept searching a file it
 * already had, one tool round (and one resend of the whole conversation) per search.
 */
public class WholeFileResults {
  static final String ALREADY_SHOWN =
      "ALREADY SHOWN: get_content returned the whole of %s in tool round %d. Look it up in that"
          + " result instead of calling a tool for this file again.";

  private final Map<String, Integer> roundByPath = new HashMap<>();

  /** The answer for a tool request on a file already returned whole, if it is one. */
  public Optional<String> answer(String toolName, String arguments) {
    return filePath(toolName, arguments)
        .flatMap(
            path ->
                Optional.ofNullable(roundByPath.get(path))
                    .map(round -> String.format(ALREADY_SHOWN, path, round)));
  }

  /** Remembers a get_content result that holds the whole file. */
  public void record(String toolName, String arguments, String output, int round) {
    if (!OnDemandCodeContextTools.GET_CONTENT.equals(toolName)) {
      return;
    }
    OnDemandCodeContextTools.wholeFilePaths(output)
        .forEach(path -> roundByPath.putIfAbsent(normalize(path), round));
    if (!OnDemandCodeContextTools.isWholeFileContent(output)) {
      return;
    }
    filePath(toolName, arguments).ifPresent(path -> roundByPath.putIfAbsent(path, round));
  }

  private static Optional<String> filePath(String toolName, String arguments) {
    String key;
    if (OnDemandCodeContextTools.GET_CONTENT.equals(toolName)) {
      key = "file_path";
    } else if (OnDemandCodeContextTools.GREP.equals(toolName)) {
      key = "path";
    } else {
      return Optional.empty();
    }
    try {
      JsonObject object = OnDemandCodeContextTools.parseArguments(arguments);
      JsonElement value = object.get(key);
      if (value == null && object.get("files") instanceof JsonArray files && files.size() == 1) {
        // Only a call for one file can be answered as a whole
        value = files.get(0) instanceof JsonObject file ? file.get("path") : files.get(0);
      }
      if (value == null || !value.isJsonPrimitive()) {
        return Optional.empty();
      }
      String path = normalize(value.getAsString());
      return path.isEmpty() ? Optional.empty() : Optional.of(path);
    } catch (RuntimeException e) {
      return Optional.empty();
    }
  }

  private static String normalize(String path) {
    return path.strip().replaceAll("^/+", "");
  }
}
