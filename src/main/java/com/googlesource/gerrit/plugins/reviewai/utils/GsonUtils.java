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

package com.googlesource.gerrit.plugins.reviewai.utils;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import java.io.StringReader;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class GsonUtils {
  public static Gson getGson() {
    return new Gson();
  }

  public static Gson getNoEscapedGson() {
    return new GsonBuilder().disableHtmlEscaping().create();
  }

  public static <T> T jsonToClass(String content, Class<T> clazz) {
    return getGson().fromJson(content, clazz);
  }

  /**
   * Like {@link #jsonToClass(String, Class)}, but when the content is not valid JSON because a
   * string holds an invalid escape (for example {@code \_} or {@code \'}) or a raw control
   * character, as models sometimes write, the string is repaired and parsed again. Throws the
   * original exception when the repaired content does not parse either.
   */
  public static <T> T jsonToClassRepairingStrings(String content, Class<T> clazz) {
    try {
      return jsonToClass(content, clazz);
    } catch (JsonParseException e) {
      String repaired = repairJsonStrings(content);
      if (!repaired.equals(content)) {
        try {
          T result = jsonToClass(repaired, clazz);
          log.warn("Repaired invalid escapes or control characters in JSON: {}", e.getMessage());
          return result;
        } catch (JsonParseException ignored) {
          // fall through to reading only the first value
        }
      }
      // Models sometimes write a second JSON object or text after the answer.
      try {
        T result = firstJsonValue(repaired, clazz);
        if (result != null) {
          log.warn("Read only the first JSON value of an answer: {}", e.getMessage());
          return result;
        }
      } catch (JsonParseException | IllegalStateException ignored) {
        // the original error describes the answer best
      }
      throw e;
    }
  }

  private static <T> T firstJsonValue(String content, Class<T> clazz) {
    JsonReader reader = new JsonReader(new StringReader(content));
    reader.setStrictness(Strictness.LENIENT);
    return getGson().fromJson(reader, clazz);
  }

  /**
   * Escapes, inside JSON strings, backslashes that do not start a valid escape sequence and raw
   * control characters. Text outside strings is left unchanged.
   */
  public static String repairJsonStrings(String content) {
    if (content == null) {
      return null;
    }
    StringBuilder out = new StringBuilder(content.length() + 16);
    boolean inString = false;
    for (int i = 0; i < content.length(); i++) {
      char c = content.charAt(i);
      if (!inString) {
        inString = c == '"';
        out.append(c);
        continue;
      }
      if (c == '"') {
        inString = false;
        out.append(c);
      } else if (c == '\\') {
        char next = i + 1 < content.length() ? content.charAt(i + 1) : 0;
        if (isValidEscape(content, i + 1)) {
          out.append(c).append(next);
          i++;
        } else {
          out.append("\\\\");
        }
      } else if (c == '\n') {
        out.append("\\n");
      } else if (c == '\r') {
        out.append("\\r");
      } else if (c == '\t') {
        out.append("\\t");
      } else if (c < 0x20) {
        out.append(String.format("\\u%04x", (int) c));
      } else {
        out.append(c);
      }
    }
    return out.toString();
  }

  private static boolean isValidEscape(String content, int index) {
    if (index >= content.length()) {
      return false;
    }
    char c = content.charAt(index);
    if ("\"\\/bfnrt".indexOf(c) >= 0) {
      return true;
    }
    if (c != 'u' || index + 4 >= content.length()) {
      return false;
    }
    for (int i = index + 1; i <= index + 4; i++) {
      if (Character.digit(content.charAt(i), 16) < 0) {
        return false;
      }
    }
    return true;
  }
}
