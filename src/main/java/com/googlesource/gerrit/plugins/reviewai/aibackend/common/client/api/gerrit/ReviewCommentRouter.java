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

package com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.api.gerrit;

import static com.googlesource.gerrit.plugins.reviewai.settings.Settings.GERRIT_PATCH_SET_FILENAME;

import com.google.gerrit.entities.Patch;
import com.google.gerrit.extensions.api.changes.ChangeApi;
import com.google.gerrit.extensions.api.changes.ReviewInput;
import com.google.gerrit.extensions.api.changes.ReviewInput.CommentInput;
import com.google.gerrit.extensions.api.changes.RevisionApi;
import com.google.gerrit.extensions.client.ListChangesOption;
import com.google.gerrit.extensions.common.ChangeInfo;
import com.google.gerrit.extensions.common.CommentInfo;
import com.google.gerrit.extensions.common.FileInfo;
import com.google.gerrit.extensions.common.RevisionInfo;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import lombok.extern.slf4j.Slf4j;

/**
 * Sends each comment of a review to a patch set that has its file. Gerrit refuses the whole review
 * when one comment names a file the revision doesn't have ("file X not found in revision N,M"),
 * which happened when a user answered threads of an older patch set whose file is gone from the
 * current one: none of the answers was posted.
 *
 * <ul>
 *   <li>A reply goes to the patch set of the comment it answers, as Gerrit's UI does.
 *   <li>Any other comment on a file the current revision doesn't have becomes a patch-set level
 *       comment that names the file and line.
 * </ul>
 */
@Slf4j
final class ReviewCommentRouter {
  private static final String MOVED_COMMENT_HEADER = "On `%s`%s:\n\n%s";

  /**
   * Leaves in {@code reviewInput} the comments for the current revision and returns the replies to
   * post on older patch sets, by patch set number. Lookups that fail leave the comments as they
   * are.
   */
  Map<Integer, Map<String, List<CommentInput>>> route(
      ChangeApi changeApi, RevisionApi revisionApi, ReviewInput reviewInput) {
    if (reviewInput.comments == null || reviewInput.comments.isEmpty()) {
      return Map.of();
    }
    Integer currentPatchSet = currentPatchSetNumber(changeApi);
    Map<String, Integer> patchSetsByCommentId = parentPatchSets(changeApi, reviewInput);
    Set<String> revisionFiles = revisionFiles(revisionApi);

    Map<Integer, Map<String, List<CommentInput>>> olderPatchSets = new TreeMap<>();
    Map<String, List<CommentInput>> current = new LinkedHashMap<>();
    reviewInput.comments.forEach(
        (path, comments) -> {
          for (CommentInput comment : comments) {
            Integer parentPatchSet =
                comment.inReplyTo == null ? null : patchSetsByCommentId.get(comment.inReplyTo);
            if (parentPatchSet != null
                && currentPatchSet != null
                && !parentPatchSet.equals(currentPatchSet)) {
              olderPatchSets
                  .computeIfAbsent(parentPatchSet, unused -> new LinkedHashMap<>())
                  .computeIfAbsent(path, unused -> new ArrayList<>())
                  .add(comment);
            } else if (revisionFiles != null
                && !revisionFiles.contains(path)
                && !Patch.isMagic(path)) {
              log.warn(
                  "Comment on {} line {}: the file is not in the current revision; posting it at"
                      + " patch-set level",
                  path,
                  comment.line);
              current
                  .computeIfAbsent(GERRIT_PATCH_SET_FILENAME, unused -> new ArrayList<>())
                  .add(patchSetLevel(path, comment));
            } else {
              current.computeIfAbsent(path, unused -> new ArrayList<>()).add(comment);
            }
          }
        });
    reviewInput.comments = current.isEmpty() ? null : current;
    if (!olderPatchSets.isEmpty()) {
      log.info(
          "Posting replies to threads of older patch sets {} on those patch sets",
          olderPatchSets.keySet());
    }
    return olderPatchSets;
  }

  private static CommentInput patchSetLevel(String path, CommentInput comment) {
    CommentInput moved = new CommentInput();
    moved.message =
        String.format(
            MOVED_COMMENT_HEADER,
            path,
            comment.line == null ? "" : " line " + comment.line,
            comment.message);
    moved.unresolved = comment.unresolved;
    return moved;
  }

  private static Integer currentPatchSetNumber(ChangeApi changeApi) {
    try {
      ChangeInfo info = changeApi.get(ListChangesOption.CURRENT_REVISION);
      if (info == null || info.revisions == null || info.currentRevision == null) {
        return null;
      }
      RevisionInfo revision = info.revisions.get(info.currentRevision);
      return revision == null ? null : revision._number;
    } catch (Exception e) {
      log.warn("Could not get the current patch set; replies are posted on it", e);
      return null;
    }
  }

  private static Map<String, Integer> parentPatchSets(
      ChangeApi changeApi, ReviewInput reviewInput) {
    boolean hasReplies =
        reviewInput.comments.values().stream()
            .flatMap(List::stream)
            .anyMatch(comment -> comment.inReplyTo != null);
    if (!hasReplies) {
      return Map.of();
    }
    try {
      Map<String, List<CommentInfo>> published = changeApi.commentsRequest().get();
      Map<String, Integer> patchSets = new HashMap<>();
      if (published != null) {
        published.values().stream()
            .flatMap(List::stream)
            .filter(comment -> comment.id != null && comment.patchSet != null)
            .forEach(comment -> patchSets.put(comment.id, comment.patchSet));
      }
      return patchSets;
    } catch (Exception e) {
      log.warn("Could not get the patch sets of the answered comments", e);
      return Map.of();
    }
  }

  private static Set<String> revisionFiles(RevisionApi revisionApi) {
    try {
      Map<String, FileInfo> files = revisionApi.files();
      // A revision always lists /COMMIT_MSG: no files means the list is unknown.
      return files == null || files.isEmpty() ? null : files.keySet();
    } catch (Exception e) {
      log.warn("Could not list the files of the current revision", e);
      return null;
    }
  }
}
