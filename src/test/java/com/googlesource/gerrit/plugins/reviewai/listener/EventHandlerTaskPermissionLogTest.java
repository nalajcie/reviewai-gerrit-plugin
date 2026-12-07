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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.gerrit.entities.BranchNameKey;
import com.google.gerrit.entities.Change;
import com.google.gerrit.entities.Project;
import com.google.gerrit.server.data.AccountAttribute;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit.GerritChange;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data.ChangeSetData;
import java.util.Optional;
import org.junit.Test;

public class EventHandlerTaskPermissionLogTest {
  @Test
  public void namesTheEventUserAndTheChange() {
    AccountAttribute account = new AccountAttribute();
    account.accountId = 1000123;
    account.username = "jan.kowalski";

    assertEquals(
        "Not reviewing change 20933 (sensorbox~master~I0dee): the event user jan.kowalski (account"
            + " 1000123) lacks the AI Review permission on its branch",
        EventHandlerTask.aiReviewDeniedMessage(Optional.of(account), null, change()));
  }

  @Test
  public void staysReadableWithoutAnEventAccount() {
    assertEquals(
        "Not reviewing change 20933 (sensorbox~master~I0dee): the event user ? (account ?) lacks"
            + " the AI Review permission on its branch",
        EventHandlerTask.aiReviewDeniedMessage(Optional.empty(), null, change()));
  }

  @Test
  public void reviewsOfNewPatchSetsAndDeferredReviewsAreAutomatic() {
    GerritChange patchSetCreated = mock(GerritChange.class);
    when(patchSetCreated.getPatchSetEvent())
        .thenReturn(mock(com.google.gerrit.server.events.PatchSetCreatedEvent.class));
    GerritChange commentAdded = mock(GerritChange.class);
    when(commentAdded.getPatchSetEvent())
        .thenReturn(mock(com.google.gerrit.server.events.CommentAddedEvent.class));
    ChangeSetData requested = new ChangeSetData(1);
    ChangeSetData deferred = new ChangeSetData(1);
    deferred.setDeferredReview(true);

    assertTrue(EventHandlerTask.isAutomaticRequest(patchSetCreated, requested));
    assertTrue(EventHandlerTask.isAutomaticRequest(commentAdded, deferred));
    assertFalse(EventHandlerTask.isAutomaticRequest(commentAdded, requested));
  }

  private static GerritChange change() {
    GerritChange change =
        new GerritChange(
            Project.nameKey("sensorbox"),
            BranchNameKey.create(Project.nameKey("sensorbox"), "master"),
            Change.key("I0dee"));
    change.setChangeNumber(20933);
    return change;
  }
}
