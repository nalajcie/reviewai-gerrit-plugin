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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.Account;
import com.google.gerrit.extensions.api.changes.ChangeApi;
import com.google.gerrit.extensions.api.changes.ChangeApi.CommentsRequest;
import com.google.gerrit.extensions.api.changes.ReviewInput;
import com.google.gerrit.extensions.api.changes.RevisionApi;
import com.google.gerrit.extensions.common.AccountInfo;
import com.google.gerrit.extensions.common.CommentInfo;
import com.google.gerrit.server.data.AccountAttribute;
import com.google.gerrit.server.events.CommentAddedEvent;
import com.google.gerrit.server.util.ManualRequestContext;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.data.PluginDataHandler;
import com.googlesource.gerrit.plugins.reviewai.data.PluginDataHandlerProvider;
import com.googlesource.gerrit.plugins.reviewai.localization.Localizer;
import java.sql.Timestamp;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

public class DeniedAiRequestNotifierTest {
  private static final int AI_ACCOUNT = 1000000;
  private static final int USER_ACCOUNT = 1000001;
  private static final long EVENT_TIME = 1_800_000_000L;

  private Configuration config;
  private PluginDataHandler changeData;
  private DeniedAiRequestNotifier notifier;

  @Before
  public void setUp() {
    config = mock(Configuration.class);
    when(config.getGerritUserName()).thenReturn("ai-review");
    when(config.getGerritUserEmail()).thenReturn("ai-review@example.com");
    when(config.getUserId()).thenReturn(Account.id(AI_ACCOUNT));
    when(config.getLocaleDefault()).thenReturn(Locale.ROOT);
    when(config.openRequestContext()).thenReturn(mock(ManualRequestContext.class));
    changeData = mock(PluginDataHandler.class);
    PluginDataHandlerProvider pluginData = mock(PluginDataHandlerProvider.class);
    when(pluginData.getChangeScope()).thenReturn(changeData);
    notifier = new DeniedAiRequestNotifier(config, new Localizer(config), pluginData);
  }

  @Test
  public void recognizesAMentionOfTheAiUser() {
    assertTrue(notifier.mentionsAiUser("Patch Set 2:\n\n@ai-review /review"));
    assertTrue(notifier.mentionsAiUser("@ai-review@example.com why?"));
    assertFalse(notifier.mentionsAiUser("Patch Set 2:\n\n> @ai-review said this\n\nok"));
    assertFalse(notifier.mentionsAiUser("Patch Set 2: Code-Review+1"));
    assertFalse(notifier.mentionsAiUser("@ai-reviewer please look"));
  }

  @Test
  public void recognizesAReplyInAnAiThread() {
    Map<String, List<CommentInfo>> comments =
        Map.of(
            "src/a.c",
            List.of(
                comment("c1", AI_ACCOUNT, null, EVENT_TIME - 3600),
                comment("c2", USER_ACCOUNT, "c1", EVENT_TIME - 1800),
                comment("c3", AI_ACCOUNT, "c2", EVENT_TIME - 900),
                comment("c4", USER_ACCOUNT, "c3", EVENT_TIME - 1)));

    assertTrue(notifier.repliesToAiUser(comments, author(), EVENT_TIME));
  }

  @Test
  public void ignoresOldRepliesAndHumanThreads() {
    Map<String, List<CommentInfo>> comments =
        Map.of(
            "src/a.c",
            List.of(
                comment("c1", AI_ACCOUNT, null, EVENT_TIME - 3600),
                comment("c2", USER_ACCOUNT, "c1", EVENT_TIME - 1800),
                comment("h1", 1000002, null, EVENT_TIME - 60),
                comment("h2", USER_ACCOUNT, "h1", EVENT_TIME - 1)));

    assertFalse(notifier.repliesToAiUser(comments, author(), EVENT_TIME));
  }

  @Test
  public void repliesOncePerChangeToAMention() throws Exception {
    RevisionApi revisionApi = mock(RevisionApi.class);
    GerritChange change = change("Patch Set 1:\n\n@ai-review /review", revisionApi);
    when(changeData.getValue(DeniedAiRequestNotifier.NOTIFIED_KEY)).thenReturn(null, "true");

    notifier.notifyIfExplicitRequest(change, author());
    notifier.notifyIfExplicitRequest(change, author());

    ArgumentCaptor<ReviewInput> input = ArgumentCaptor.forClass(ReviewInput.class);
    verify(revisionApi, times(1)).review(input.capture());
    assertTrue(input.getValue().message.contains("@jan, you do not have the AI Review permission"));
    verify(changeData).setValue(DeniedAiRequestNotifier.NOTIFIED_KEY, "true");
  }

  @Test
  public void staysSilentOnACommentNotAddressedToTheAiUser() throws Exception {
    RevisionApi revisionApi = mock(RevisionApi.class);
    GerritChange change = change("Patch Set 1: Code-Review+1", revisionApi);

    notifier.notifyIfExplicitRequest(change, author());

    verify(revisionApi, never()).review(any());
    verify(changeData, never()).setValue(eq(DeniedAiRequestNotifier.NOTIFIED_KEY), any());
  }

  private GerritChange change(String message, RevisionApi revisionApi) throws Exception {
    CommentAddedEvent event = mock(CommentAddedEvent.class);
    event.comment = message;
    GerritChange change = mock(GerritChange.class);
    when(change.getPatchSetEvent()).thenReturn(event);
    when(change.getEventTimeStamp()).thenReturn(EVENT_TIME);
    when(change.getFullChangeId()).thenReturn("p~master~I1");
    ChangeApi changeApi = mock(ChangeApi.class);
    CommentsRequest commentsRequest = mock(CommentsRequest.class);
    when(commentsRequest.get()).thenReturn(Map.of());
    when(changeApi.commentsRequest()).thenReturn(commentsRequest);
    when(change.getChangeApi(config)).thenReturn(changeApi);
    when(change.getRevisionApi(changeApi)).thenReturn(revisionApi);
    return change;
  }

  private static AccountAttribute author() {
    AccountAttribute author = new AccountAttribute();
    author.accountId = USER_ACCOUNT;
    author.username = "jan";
    return author;
  }

  private static CommentInfo comment(String id, int account, String inReplyTo, long epochSeconds) {
    CommentInfo comment = new CommentInfo();
    comment.id = id;
    comment.author = new AccountInfo(account);
    comment.inReplyTo = inReplyTo;
    comment.updated = new Timestamp(epochSeconds * 1000);
    return comment;
  }
}
