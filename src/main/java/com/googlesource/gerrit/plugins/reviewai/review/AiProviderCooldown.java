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
import com.googlesource.gerrit.plugins.reviewai.config.AiModelRoute;
import com.googlesource.gerrit.plugins.reviewai.config.Configuration;
import com.googlesource.gerrit.plugins.reviewai.settings.AiProviderType;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;

/**
 * Pauses the automatic reviews on an AI provider whose account cannot spend more (a spending cap,
 * depleted prepaid credits): every automatic review would fail with the same error until an
 * administrator acts. The pause is process-wide, starts at the first such failure, lasts {@code
 * aiSpendingLimitCooldownMinutes} and ends early when a request to the provider succeeds. Requested
 * reviews and chat replies are not paused.
 */
@Slf4j
public final class AiProviderCooldown {
  private static final Map<AiProviderType, Instant> PAUSED_UNTIL = new ConcurrentHashMap<>();
  private static volatile Clock clock = Clock.systemUTC();

  private AiProviderCooldown() {}

  /** Starts, or extends, the pause of a provider; {@code minutes} of 0 or less pause nothing. */
  public static void start(AiProviderType provider, int minutes, String changeId) {
    if (provider == null || minutes <= 0) {
      return;
    }
    Instant now = clock.instant();
    Instant until = now.plus(Duration.ofMinutes(minutes));
    Instant previous = PAUSED_UNTIL.put(provider, until);
    if (previous == null || !previous.isAfter(now)) {
      log.info(
          "AI spending limit of {} reached (change {}): automatic reviews on {} pause until {}"
              + " (aiSpendingLimitCooldownMinutes = {})",
          provider.getConfigName(),
          changeId,
          provider.getConfigName(),
          until,
          minutes);
    }
  }

  /** The end of the provider's pause, or empty when its automatic reviews may run. */
  public static Optional<Instant> pausedUntil(AiProviderType provider) {
    if (provider == null) {
      return Optional.empty();
    }
    Instant until = PAUSED_UNTIL.get(provider);
    if (until == null) {
      return Optional.empty();
    }
    if (!until.isAfter(clock.instant())) {
      PAUSED_UNTIL.remove(provider, until);
      return Optional.empty();
    }
    return Optional.of(until);
  }

  /**
   * The end of the pause that stops the automatic reviews of this configuration: its model's
   * provider is paused and no {@code aiFallbackModel} of another, unpaused provider can stand in.
   */
  public static Optional<Instant> automaticReviewsPausedUntil(Configuration config) {
    AiModelRoute primary = config.getSelectedAiModelRoute();
    if (primary == null) {
      return Optional.empty();
    }
    Optional<Instant> pausedUntil = pausedUntil(primary.provider());
    if (pausedUntil.isEmpty()) {
      return pausedUntil;
    }
    Optional<AiModelRoute> fallback = config.getAiFallbackModelRoute();
    if (fallback.isPresent()
        && !fallback.get().equals(primary)
        && pausedUntil(fallback.get().provider()).isEmpty()) {
      return Optional.empty();
    }
    return pausedUntil;
  }

  /** Ends the provider's pause after a request to it succeeded. */
  public static void clear(AiProviderType provider) {
    if (provider != null && PAUSED_UNTIL.remove(provider) != null) {
      log.info("{} answered again: automatic reviews on it resume", provider.getConfigName());
    }
  }

  @VisibleForTesting
  static void reset(Clock testClock) {
    PAUSED_UNTIL.clear();
    clock = testClock;
  }
}
