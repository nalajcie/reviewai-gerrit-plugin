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

package com.googlesource.gerrit.plugins.reviewai.aibackend.langchain.client.api;

import static com.googlesource.gerrit.plugins.reviewai.utils.GsonUtils.getGson;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;

import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.review.ReviewFeedbackClassificationInput;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.review.ReviewFeedbackClassificationResult;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.review.ReviewFeedbackMemory;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import java.util.Map;
import org.junit.Test;

public class LangChainReviewFeedbackClassifierTest {
  private static final String INPUT =
      "{\"current_memory\":{\"schema_version\":1,\"concern_feedback\":{},"
          + "\"dismissed_concerns\":{},\"disabled_review_scopes\":[],"
          + "\"disabled_specialized_agents\":[],"
          + "\"condition_label_disabled_specialized_agents\":[]},"
          + "\"concerns\":[{\"id\":\"c1\"},{\"id\":\"c2\"}],"
          + "\"comments\":[{\"target_comment\":{\"id\":\"k1\",\"message\":\"Not a bug.\"},"
          + "\"thread_context\":[],\"dismissal_allowed\":true,\"review_control_allowed\":false},"
          + "{\"target_comment\":{\"id\":\"k2\",\"message\":\"Dismiss it.\"},"
          + "\"thread_context\":[],\"dismissal_allowed\":true,\"review_control_allowed\":false}]}";

  private final LangChainReviewFeedbackClassifier classifier =
      new LangChainReviewFeedbackClassifier(mock(Configuration.class), null, null, f -> f);

  @Test
  public void dropsInvalidConcernSummariesInsteadOfFailingTheReview() {
    ReviewFeedbackMemory memory =
        classifier.toMemory(
            input(),
            result(
                "[{\"comment_id\":\"k1\",\"category\":\"DISMISS_CONCERN\",\"concern_id\":\"c1\","
                    + "\"review_control_actions\":[]},"
                    + "{\"comment_id\":\"k2\",\"category\":\"DISMISS_CONCERN\","
                    + "\"concern_id\":\"c2\",\"review_control_actions\":[]}]",
                "[{\"concern_id\":\"c1\",\"summary\":\"Accepted: the caller checks it.\"},"
                    + "{\"concern_id\":\"unknown\",\"summary\":\"No such concern.\"},"
                    + "{\"concern_id\":\"c1\",\"summary\":\"A second summary.\"},"
                    + "{\"concern_id\":\"c2\",\"summary\":\" \"}]"),
            false);

    assertEquals(Map.of("c1", "Accepted: the caller checks it."), memory.getConcernFeedback());
    // c2's summary was blank: its dismissal is ignored and the concern stays open
    assertEquals(Map.of("c1", "Accepted: the caller checks it."), memory.getDismissedConcerns());
  }

  @Test
  public void keepsValidSummaries() {
    ReviewFeedbackMemory memory =
        classifier.toMemory(
            input(),
            result(
                "[{\"comment_id\":\"k1\",\"category\":\"DISMISS_CONCERN\",\"concern_id\":\"c1\","
                    + "\"review_control_actions\":[]},"
                    + "{\"comment_id\":\"k2\",\"category\":\"DISMISS_CONCERN\","
                    + "\"concern_id\":\"c2\",\"review_control_actions\":[]}]",
                "[{\"concern_id\":\"c1\",\"summary\":\"First.\"},"
                    + "{\"concern_id\":\"c2\",\"summary\":\"Second.\"}]"),
            false);

    assertEquals(2, memory.getDismissedConcerns().size());
    assertTrue(memory.getDismissedConcerns().containsKey("c2"));
  }

  private static ReviewFeedbackClassificationInput input() {
    return getGson().fromJson(INPUT, ReviewFeedbackClassificationInput.class);
  }

  private static ReviewFeedbackClassificationResult result(
      String classifications, String concernFeedback) {
    return getGson()
        .fromJson(
            "{\"classifications\":"
                + classifications
                + ",\"generic_feedback\":\"\",\"concern_feedback\":"
                + concernFeedback
                + ",\"condition_label_disabled_specialized_agents\":[]}",
            ReviewFeedbackClassificationResult.class);
  }
}
