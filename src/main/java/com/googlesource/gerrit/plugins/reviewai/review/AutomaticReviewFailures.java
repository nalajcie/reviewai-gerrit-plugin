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
package com.googlesource.gerrit.plugins.reviewai.review;

import com.google.common.annotations.VisibleForTesting;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * The patch sets on which a failed automatic review was already reported. A provider that keeps
 * failing (a spending limit, an outage) would otherwise get an error message on a patch set for
 * every review event of it: deferred reviews, review groups, retries. Kept in memory, for the most
 * recent {@link #MAX_ENTRIES} patch sets.
 */
final class AutomaticReviewFailures {
  @VisibleForTesting static final int MAX_ENTRIES = 2000;

  private static final Set<String> REPORTED =
      Collections.newSetFromMap(
          Collections.synchronizedMap(
              new LinkedHashMap<>() {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                  return size() > MAX_ENTRIES;
                }
              }));

  private AutomaticReviewFailures() {}

  /** Records a failure on the change's patch set; returns whether it is the first one there. */
  static boolean firstReport(GerritChange change) {
    return REPORTED.add(key(change));
  }

  static String key(GerritChange change) {
    String patchSet =
        change.getPatchSetNumber() != null
            ? String.valueOf(change.getPatchSetNumber())
            : change
                .getPatchSetAttribute()
                .map(attribute -> String.valueOf(attribute.number))
                .orElse(String.valueOf(change.getPatchSetRevision()));
    return change.getFullChangeId() + "/" + patchSet;
  }

  @VisibleForTesting
  static void reset() {
    REPORTED.clear();
  }
}
