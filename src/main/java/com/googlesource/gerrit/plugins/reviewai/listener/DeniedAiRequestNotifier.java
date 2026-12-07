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
package com.googlesource.gerrit.plugins.reviewai.listener;

import com.google.common.annotations.VisibleForTesting;
import com.google.gerrit.extensions.api.changes.ChangeApi;
import com.google.gerrit.extensions.api.changes.NotifyHandling;
import com.google.gerrit.extensions.api.changes.ReviewInput;
import com.google.gerrit.extensions.common.AccountInfo;
import com.google.gerrit.extensions.common.CommentInfo;
import com.google.gerrit.server.data.AccountAttribute;
import com.google.gerrit.server.events.CommentAddedEvent;
import com.google.gerrit.server.util.ManualRequestContext;
import com.google.inject.Inject;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.data.PluginDataHandler;
import com.googlesource.gerrit.plugins.reviewai.data.PluginDataHandlerProvider;
import com.googlesource.gerrit.plugins.reviewai.localization.Localizer;
import com.googlesource.gerrit.plugins.reviewai.localization.SystemMessageFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;

/**
 * Tells a user whose explicit request (a mention of the ReviewAI user, a command after it, or a
 * reply in a ReviewAI comment thread) was dropped for lack of the AI Review permission why nothing
 * happens, once per change. Other events of such users stay silent.
 */
@Slf4j
public class DeniedAiRequestNotifier {
  @VisibleForTesting static final String NOTIFIED_KEY = "aiReviewPermissionDeniedNotified";
  // The comments of a comment-added event are stored a moment before the event is created.
  private static final long MAX_SECONDS_BETWEEN_COMMENT_AND_EVENT = 10;
  private static final int MAX_THREAD_DEPTH = 100;

  private final Configuration config;
  private final Localizer localizer;
  private final PluginDataHandlerProvider pluginDataHandlerProvider;

  @Inject
  DeniedAiRequestNotifier(
      Configuration config,
      Localizer localizer,
      PluginDataHandlerProvider pluginDataHandlerProvider) {
    this.config = config;
    this.localizer = localizer;
    this.pluginDataHandlerProvider = pluginDataHandlerProvider;
  }

  /** Replies once per change when a denied comment event was addressed to ReviewAI. */
  void notifyIfExplicitRequest(GerritChange change, AccountAttribute author) {
    if (!(change.getPatchSetEvent() instanceof CommentAddedEvent event) || author == null) {
      return;
    }
    try {
      PluginDataHandler changeData = pluginDataHandlerProvider.getChangeScope();
      if (Boolean.parseBoolean(changeData.getValue(NOTIFIED_KEY))) {
        return;
      }
      if (!mentionsAiUser(event.comment) && !repliesToAiUser(change, author)) {
        return;
      }
      postReply(change, author);
      changeData.setValue(NOTIFIED_KEY, "true");
      log.info(
          "Told {} on change {} that they lack the AI Review permission",
          author.username,
          change.getFullChangeId());
    } catch (Exception e) {
      log.warn(
          "Could not tell the user that the AI Review permission is missing on {}",
          change.getFullChangeId(),
          e);
    }
  }

  @VisibleForTesting
  boolean mentionsAiUser(String message) {
    if (message == null || message.isBlank()) {
      return false;
    }
    String names = Pattern.quote(config.getGerritUserName());
    String email = config.getGerritUserEmail();
    if (email != null && !email.isBlank()) {
      names += "|" + Pattern.quote(email);
    }
    // Same as ClientMessageBase: a mention outside a quoted ("> ") line.
    return Pattern.compile("^(?!>).*?(?:@(?:" + names + "))\\b", Pattern.MULTILINE)
        .matcher(message)
        .find();
  }

  private boolean repliesToAiUser(GerritChange change, AccountAttribute author) throws Exception {
    try (ManualRequestContext ignored = config.openRequestContext()) {
      Map<String, List<CommentInfo>> comments = change.getChangeApi(config).commentsRequest().get();
      return repliesToAiUser(comments, author, change.getEventTimeStamp());
    }
  }

  /**
   * Whether the author's comments of this event (updated shortly before it) answer, directly or
   * further down the thread, a comment of the ReviewAI user.
   */
  @VisibleForTesting
  boolean repliesToAiUser(
      Map<String, List<CommentInfo>> comments, AccountAttribute author, long eventEpochSeconds) {
    Map<String, CommentInfo> byId = new HashMap<>();
    comments.values().forEach(list -> list.forEach(comment -> byId.put(comment.id, comment)));
    for (CommentInfo comment : byId.values()) {
      if (!isBy(comment.author, author)
          || comment.updated == null
          || comment.updated.toInstant().getEpochSecond()
              < eventEpochSeconds - MAX_SECONDS_BETWEEN_COMMENT_AND_EVENT) {
        continue;
      }
      CommentInfo parent = byId.get(comment.inReplyTo);
      for (int depth = 0; parent != null && depth < MAX_THREAD_DEPTH; depth++) {
        if (isAiUser(parent.author)) {
          return true;
        }
        parent = byId.get(parent.inReplyTo);
      }
    }
    return false;
  }

  private boolean isBy(AccountInfo commentAuthor, AccountAttribute author) {
    if (commentAuthor == null) {
      return false;
    }
    if (author.accountId != null && commentAuthor._accountId != null) {
      return author.accountId.equals(commentAuthor._accountId);
    }
    return author.username != null && author.username.equals(commentAuthor.username);
  }

  private boolean isAiUser(AccountInfo commentAuthor) {
    if (commentAuthor == null) {
      return false;
    }
    if (config.getUserId() != null && commentAuthor._accountId != null) {
      return config.getUserId().get() == commentAuthor._accountId;
    }
    return Objects.equals(config.getGerritUserName(), commentAuthor.username);
  }

  private void postReply(GerritChange change, AccountAttribute author) throws Exception {
    String user = author.username != null ? "@" + author.username : author.name;
    try (ManualRequestContext ignored = config.openRequestContext()) {
      ChangeApi changeApi = change.getChangeApi(config);
      ReviewInput input = ReviewInput.create();
      input.message(
          SystemMessageFormatter.getLocalizedWarningMessage(
              localizer, "message.ai.permission.denied", user == null ? "" : user));
      input.notify = NotifyHandling.NONE;
      change.getRevisionApi(changeApi).review(input);
    }
  }
}
