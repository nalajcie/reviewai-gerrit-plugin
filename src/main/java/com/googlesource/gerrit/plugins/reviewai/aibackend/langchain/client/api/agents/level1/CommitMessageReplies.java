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

package com.googlesource.gerrit.plugins.reviewai.aibackend.langchain.client.api.agents.level1;

import com.google.gson.Gson;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.api.ai.AiReplyItem;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.api.ai.AiResponseContent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;

/**
 * Pins the replies of the commit-message agent to the commit message. The agent only reviews commit
 * messages, but models name the file inconsistently (`COMMIT_MSG`, a code file, nothing), and such
 * replies ended up at patch-set level.
 *
 * <p>The agent also sees the diff and the code directives, and sometimes reports a code problem on
 * a code file. Pinned to the commit message, such a finding showed at {@code /COMMIT_MSG} line 12
 * (change 20233, 2026-10-01) and repeated what the code agent had said on the code. A reply on a
 * code file that neither talks about the commit message nor quotes it is dropped.
 */
@Slf4j
final class CommitMessageReplies {
  static final String COMMIT_MESSAGE_PATH = "/COMMIT_MSG";
  private static final String COMMIT_MESSAGE_NAME = "COMMIT_MSG";
  private static final Gson GSON = new Gson();
  private static final String ORIGIN_MARKER = "ReviewAI origin: ";
  // 'quoted', `quoted` or "quoted" text of at least 8 characters
  private static final Pattern QUOTED =
      Pattern.compile("'([^'\\n]{8,})'|`([^`\\n]{8,})`|\"([^\"\\n]{8,})\"");
  // Names a reply mentions: `quoted` code of 3+ characters, snake_case or call() identifiers
  private static final Pattern NAMES =
      Pattern.compile("`([^`\\n]{3,})`|\\b([A-Za-z]\\w*_\\w+|[A-Za-z_]\\w{2,}\\(\\))");
  // Words of a reply about the commit message rather than the code
  private static final Pattern COMMIT_MESSAGE_WORDS =
      Pattern.compile(
          "(?i)\\b(commit|subject|title|message|body|summary|description|describes?|explain\\w*"
              + "|mentions?|trailer|changelog|TASK:)");

  private CommitMessageReplies() {}

  /**
   * @param change the change the request was made for
   * @param changesByPrefix review group members by their origin prefix; in a merged group review it
   *     contains {@code change}, whose prefix is used for replies without one
   */
  static void pin(
      AiResponseContent response, GerritChange change, Map<String, GerritChange> changesByPrefix) {
    pin(response, change, changesByPrefix, null);
  }

  /**
   * @param patchSet the merged patch of a review group; used to find the member whose commit
   *     message a reply without a member prefix is about
   */
  static void pin(
      AiResponseContent response,
      GerritChange change,
      Map<String, GerritChange> changesByPrefix,
      String patchSet) {
    if (response == null || response.getReplies() == null) {
      return;
    }
    String ownPrefix = null;
    if (changesByPrefix != null) {
      for (Map.Entry<String, GerritChange> member : changesByPrefix.entrySet()) {
        if (member.getValue() == change) {
          ownPrefix = member.getKey();
        }
      }
    }
    // Copies: a reply object may also be referenced from another stage's response.
    Map<String, String> sectionsByPrefix =
        ownPrefix == null ? Map.of() : sectionsByPrefix(patchSet, changesByPrefix);
    Map<String, String> commitMessagesByPrefix = commitMessages(sectionsByPrefix);
    List<String> knownCommitMessages =
        ownPrefix == null
            ? singleCommitMessage(patchSet)
            : List.copyOf(commitMessagesByPrefix.values());
    List<AiReplyItem> pinned = new ArrayList<>();
    for (AiReplyItem reply : response.getReplies()) {
      if (isCodeFinding(reply, changesByPrefix, knownCommitMessages)) {
        log.info(
            "Dropping a code finding of the commit-message agent on {}: {}",
            reply.getFilename(),
            reply.getReply());
        continue;
      }
      AiReplyItem copy = GSON.fromJson(GSON.toJson(reply), AiReplyItem.class);
      copy.setFilename(
          commitMessagePath(
              reply, ownPrefix, changesByPrefix, commitMessagesByPrefix, sectionsByPrefix));
      pinned.add(copy);
    }
    response.setReplies(pinned);
  }

  /**
   * A reply on a code file that doesn't talk about the commit message and quotes nothing of it. A
   * reply is kept when the commit message isn't known.
   */
  private static boolean isCodeFinding(
      AiReplyItem reply,
      Map<String, GerritChange> changesByPrefix,
      List<String> knownCommitMessages) {
    String filename = reply.getFilename();
    if (knownCommitMessages.isEmpty()
        || filename == null
        || filename.isBlank()
        || isCommitMessageFile(filename, changesByPrefix)) {
      return false;
    }
    String text = reply.getReply() == null ? "" : reply.getReply();
    if (COMMIT_MESSAGE_WORDS.matcher(text).find()) {
      return false;
    }
    String snippet = reply.getCodeSnippet() == null ? "" : reply.getCodeSnippet().strip();
    if (!snippet.isEmpty() && knownCommitMessages.stream().anyMatch(m -> m.contains(snippet))) {
      return false;
    }
    Matcher matcher = QUOTED.matcher(text);
    while (matcher.find()) {
      for (int group = 1; group <= matcher.groupCount(); group++) {
        String quote = matcher.group(group);
        if (quote != null
            && knownCommitMessages.stream().anyMatch(m -> m.contains(quote.strip()))) {
          return false;
        }
      }
    }
    return true;
  }

  private static boolean isCommitMessageFile(
      String filename, Map<String, GerritChange> changesByPrefix) {
    String name = filename;
    if (changesByPrefix != null) {
      for (String prefix : changesByPrefix.keySet()) {
        if (name.startsWith(prefix)) {
          name = name.substring(prefix.length());
          break;
        }
      }
    }
    return name.replaceAll("^/+", "").equals(COMMIT_MESSAGE_NAME);
  }

  /** The commit message of a single-change patch: the part before the first diff. */
  private static List<String> singleCommitMessage(String patchSet) {
    if (patchSet == null) {
      return List.of();
    }
    int diff = patchSet.indexOf("\ndiff --git ");
    return List.of(diff < 0 ? patchSet : patchSet.substring(0, diff));
  }

  private static String commitMessagePath(
      AiReplyItem reply,
      String ownPrefix,
      Map<String, GerritChange> changesByPrefix,
      Map<String, String> commitMessagesByPrefix,
      Map<String, String> sectionsByPrefix) {
    if (ownPrefix == null) {
      return COMMIT_MESSAGE_PATH;
    }
    String filename = reply.getFilename();
    if (filename != null) {
      for (String prefix : changesByPrefix.keySet()) {
        if (filename.startsWith(prefix)) {
          return prefix + COMMIT_MESSAGE_NAME;
        }
      }
    }
    Optional<String> member =
        quotedMember(reply, commitMessagesByPrefix).or(() -> namedMember(reply, sectionsByPrefix));
    if (member.isEmpty() && sectionsByPrefix.size() > 1) {
      log.info(
          "Commit-message reply of a group review names no member; publishing it on {}: {}",
          ownPrefix,
          reply.getReply());
    }
    return member.orElse(ownPrefix) + COMMIT_MESSAGE_NAME;
  }

  /**
   * The only member whose patch section (commit message and diff) contains the most of the names
   * the reply mentions, such as {@code msp_init()} in "explain why `msp_init()` was moved".
   */
  private static Optional<String> namedMember(
      AiReplyItem reply, Map<String, String> sectionsByPrefix) {
    List<String> names = new ArrayList<>();
    Matcher matcher = NAMES.matcher(reply.getReply() == null ? "" : reply.getReply());
    while (matcher.find()) {
      String name = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
      names.add(name.strip().replaceAll("\\(\\)$", ""));
    }
    return best(names, sectionsByPrefix);
  }

  private static Optional<String> best(List<String> needles, Map<String, String> haystacks) {
    String best = null;
    long bestHits = 0;
    boolean tie = false;
    for (Map.Entry<String, String> entry : haystacks.entrySet()) {
      long hits = needles.stream().distinct().filter(entry.getValue()::contains).count();
      if (hits > bestHits) {
        best = entry.getKey();
        bestHits = hits;
        tie = false;
      } else if (hits == bestHits && hits > 0) {
        tie = true;
      }
    }
    return tie ? Optional.empty() : Optional.ofNullable(best);
  }

  /**
   * The member whose commit message contains the reply's code snippet or, failing that, most of the
   * text the reply quotes. Models often write plain {@code /COMMIT_MSG} in a group review while
   * quoting the subject they mean.
   */
  private static Optional<String> quotedMember(
      AiReplyItem reply, Map<String, String> commitMessagesByPrefix) {
    String snippet = reply.getCodeSnippet() == null ? "" : reply.getCodeSnippet().strip();
    if (!snippet.isEmpty()) {
      List<String> matches =
          commitMessagesByPrefix.entrySet().stream()
              .filter(entry -> entry.getValue().contains(snippet))
              .map(Map.Entry::getKey)
              .toList();
      if (matches.size() == 1) {
        return Optional.of(matches.getFirst());
      }
    }
    List<String> quotes = new ArrayList<>();
    Matcher matcher = QUOTED.matcher(reply.getReply() == null ? "" : reply.getReply());
    while (matcher.find()) {
      for (int group = 1; group <= matcher.groupCount(); group++) {
        if (matcher.group(group) != null) {
          quotes.add(matcher.group(group).strip());
        }
      }
    }
    return best(quotes, commitMessagesByPrefix);
  }

  /** The commit message part (before the first diff) of each member section. */
  private static Map<String, String> commitMessages(Map<String, String> sectionsByPrefix) {
    Map<String, String> messages = new LinkedHashMap<>();
    sectionsByPrefix.forEach(
        (prefix, section) -> {
          int diff = section.indexOf("\ndiff --git ");
          messages.put(prefix, diff < 0 ? section : section.substring(0, diff));
        });
    return messages;
  }

  /** Each member section (commit message and diff) of a merged patch, by member prefix. */
  private static Map<String, String> sectionsByPrefix(
      String patchSet, Map<String, GerritChange> changesByPrefix) {
    Map<String, String> messages = new LinkedHashMap<>();
    if (patchSet == null) {
      return messages;
    }
    for (String section : patchSet.split("\n(?=" + ORIGIN_MARKER + ")")) {
      if (!section.startsWith(ORIGIN_MARKER)) {
        continue;
      }
      int lineEnd = section.indexOf('\n');
      String prefix =
          section
              .substring(ORIGIN_MARKER.length(), lineEnd < 0 ? section.length() : lineEnd)
              .strip();
      if (!changesByPrefix.containsKey(prefix)) {
        continue;
      }
      messages.put(prefix, section);
    }
    return messages;
  }
}
