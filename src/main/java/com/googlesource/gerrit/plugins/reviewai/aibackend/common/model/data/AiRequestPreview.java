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

package com.googlesource.gerrit.plugins.reviewai.aibackend.common.model.data;

import com.google.gson.annotations.SerializedName;
import java.util.ArrayList;
import java.util.List;

/**
 * Collects the AI requests a review would send, instead of sending them.
 *
 * <p>Set on {@link ChangeSetData} (and so shared by the copies made for the stages of a review), it
 * turns the AI client into a recorder: every request is built exactly as for a real review,
 * recorded here, and answered with an empty result, so no AI provider is called and nothing is
 * stored. The review pipeline that uses it must also skip publishing (see {@code
 * ReviewContextPreview}).
 */
public final class AiRequestPreview {
  private final boolean useStoredMemory;
  private final List<Request> requests = new ArrayList<>();
  private final List<String> notes = new ArrayList<>();

  /**
   * @param useStoredMemory whether a request starts from the conversation the plugin stored for its
   *     memory id, as a repeated review of the same patch set does; otherwise it starts fresh, as
   *     the first review of a patch set does
   */
  public AiRequestPreview(boolean useStoredMemory) {
    this.useStoredMemory = useStoredMemory;
  }

  public boolean useStoredMemory() {
    return useStoredMemory;
  }

  public synchronized void record(Request request) {
    requests.add(request);
  }

  public synchronized void note(String note) {
    if (note != null && !note.isBlank() && !notes.contains(note)) {
      notes.add(note);
    }
  }

  public synchronized List<Request> getRequests() {
    return List.copyOf(requests);
  }

  public synchronized List<String> getNotes() {
    return List.copyOf(notes);
  }

  /** One request as it would be sent: the messages in order and the tools offered. */
  public record Request(
      String stage,
      @SerializedName("specialized_agent") String specializedAgent,
      @SerializedName("memory_id") String memoryId,
      String model,
      /** Null when the model takes no temperature (it is not sent). */
      Double temperature,
      @SerializedName("system_instructions") String systemInstructions,
      @SerializedName("stored_memory_messages") int storedMemoryMessages,
      @SerializedName("stored_memory_used") boolean storedMemoryUsed,
      List<Message> messages,
      List<Tool> tools,
      @SerializedName("initial_tool_choice") String initialToolChoice) {}

  /** A message of the conversation; {@code role} is system, user, assistant or tool. */
  public record Message(String role, String text) {}

  /** A tool offered to the model, with the description the model reads. */
  public record Tool(String name, String description, String parameters) {}
}
