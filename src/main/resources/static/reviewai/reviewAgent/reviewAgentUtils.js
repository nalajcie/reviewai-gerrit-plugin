(function(global) {
  const reviewAi = global.ReviewAi;

  const agentConfig = {
    // A review with tool rounds and a final-answer rescue can take several minutes.
    responseTimeoutMs: 600000,
    responsePollIntervalMs: 1000,
    responseSettleMs: 500,
  };
  const defaultActionId = 'review-change';
  // Turn field for an answer that was not ready when the panel stopped waiting.
  const pendingTurnKey = 'reviewai_pending';
  const pendingResponseText =
    'ReviewAI is still working on this request. The answer will be posted to the change and ' +
    'shown here when you reopen this conversation.';
  const responseEntrySeparator = '\n\n---\n\n';

  function buildChatResponse(text, partId) {
    return {
      response_parts: [{id: partId || 0, text}],
      references: [],
      citations: [],
      timestamp_millis: Date.now(),
    };
  }

  /**
   * Makes Gerrit reload the change (messages, comments, labels) like after a reply: the change
   * view model reloads on a document "reload" event.
   */
  function reloadChangeView() {
    try {
      global.document.dispatchEvent(new global.CustomEvent('reload', {detail: {}}));
    } catch {
      // an old Gerrit UI without the event: the user reloads the page
    }
  }

  function sleep(ms) {
    return new Promise(resolve => global.setTimeout(resolve, ms));
  }

  function getChangeNumber(change) {
    return change && change._number;
  }

  function entryKey(entry) {
    if (entry.id) {
      return entry.id;
    }
    return [
      entry.role || '',
      entry.systemMessage ? 'system' : '',
      entry.updated || '',
      entry.patchSet || '',
      entry.filename || '',
      entry.line || '',
      entry.message || '',
    ].join('\u0000');
  }

  // Drops a notice the panel already showed from the final answer (the review message repeats it).
  function withoutNotice(text, notice) {
    if (!notice || !text) {
      return text;
    }
    // The notice collects several notes (group scope, what was sent to the AI); the answer repeats
    // them one by one, a member's note there without its "Change N: " prefix.
    const parts = String(notice)
      .split(/\n{2,}/)
      .map(part => part.trim())
      .filter(Boolean);
    const withPrefixless = parts.concat(
      parts.map(part => part.replace(/^Change \d+: /, '')).filter(part => !parts.includes(part))
    );
    return withPrefixless
      .reduce((remaining, part) => remaining.split(part).join(''), String(text))
      .replace(/^[ \t]*(?:\*\*)?[^\n]*Message:(?:\*\*)?[ \t]*$/gm, '')
      .replace(/\n{3,}/g, '\n\n')
      .trim();
  }

  function latestUpdated(entries) {
    return (entries || []).reduce(
      (latest, entry) => (entry && entry.updated && entry.updated > latest ? entry.updated : latest),
      ''
    );
  }

  // Assistant entries posted after the given server time (history timestamps, same format).
  function assistantEntriesSince(entries, sinceUpdated, excludeDynamicConfiguration) {
    return (entries || []).filter(
      entry =>
        isAssistantEntry(entry) &&
        Boolean(entry.updated) &&
        entry.updated > (sinceUpdated || '') &&
        !(excludeDynamicConfiguration && isDynamicConfigurationEntry(entry))
    );
  }

  function isAssistantEntry(entry) {
    return entry && (entry.role === 'assistant' || entry.systemMessage);
  }

  function isDynamicConfigurationEntry(entry) {
    return /\bDYNAMIC CONFIGURATION SETTINGS\b/.test((entry && entry.message) || '');
  }

  function isPanelResponse(text) {
    return /\b(?:DYNAMIC CONFIGURATION SETTINGS|DEBUGGING DETAILS)\b/.test(text || '');
  }

  function isDebugDetailsResponse(text) {
    return /\bDEBUGGING DETAILS\b/.test(text || '');
  }

  function splitDebugDetailsPanels(text) {
    const panels = [];
    const panelPattern = /```\nDEBUGGING DETAILS\n[\s\S]*?\n```/g;
    let match;
    while ((match = panelPattern.exec(text || '')) !== null) {
      panels.push(match[0]);
    }
    return panels;
  }

  function mergePanelResponseWithHistory(historyResponse, statusResponse) {
    const historyText = String(historyResponse || '').trim();
    const statusText = String(statusResponse || '').trim();
    if (!statusText) {
      return historyText;
    }
    if (!isDebugDetailsResponse(statusResponse)) {
      if (isPanelResponse(statusText)) {
        return joinAgentResponses(historyText, statusText);
      }
      if (!historyText || statusText.includes(historyText)) {
        return statusText;
      }
      return historyText;
    }
    const panels = splitDebugDetailsPanels(statusText);
    if (!panels.length) {
      return joinAgentResponses(historyText, statusText);
    }
    const entries = historyText
      .split(responseEntrySeparator)
      .filter(Boolean);
    const mergedEntries = entries.map((entry, index) => joinAgentResponses(entry, panels[index]));
    const extraPanels = panels.slice(entries.length);
    return mergedEntries.concat(extraPanels).join(responseEntrySeparator);
  }

  function orderAgentEntries(entries) {
    return entries
      .map((entry, index) => ({entry, index}))
      .sort((left, right) => {
        const leftOrder = isDynamicConfigurationEntry(left.entry) ? 0 : 1;
        const rightOrder = isDynamicConfigurationEntry(right.entry) ? 0 : 1;
        return leftOrder - rightOrder || left.index - right.index;
      })
      .map(item => item.entry);
  }

  function isCommandPrompt(prompt) {
    return /^\s*\/\w+\b/.test(prompt || '');
  }

  function isDirectResponsePrompt(prompt) {
    return /^\s*\/(?:help|show)\b/.test(prompt || '');
  }

  function joinAgentResponses() {
    return Array.from(arguments)
      .map(text => (text || '').trim())
      .filter(Boolean)
      .join('\n\n');
  }

  function normalizeResponseEntrySeparators(text) {
    return String(text || '')
      .replace(/\n\n(\*\*[^*\n]+(?:\/[^*\n]+)+(?::\d+)?\*\*\n)/g, (match, header, offset, value) => {
        const textBeforeHeader = value.slice(0, offset);
        return /(?:^|\n)---$/.test(textBeforeHeader)
          ? match
          : `${responseEntrySeparator}${header}`;
      })
      .replace(/(\n\n---\n\n)(?:---\n\n)+/g, responseEntrySeparator);
  }

  function formatAgentEntry(entry, options) {
    const config = options || {};
    const reviewScore = reviewAi.entries.formatReviewScore(entry);
    const includeReviewScore = config.includeReviewScore !== false;
    const suppressScoredPatchSetLocation =
      config.suppressScoredPatchSetLocation && reviewScore && !entry.filename;
    const location = suppressScoredPatchSetLocation
      ? 'Change thread'
      : includeReviewScore
        ? reviewAi.entries.formatLocationWithReviewScore(entry)
        : reviewAi.entries.formatLocation(entry);
    if (location && location !== 'Change thread') {
      const changeMessageId = getChangeMessageId(entry);
      const locationHeader =
        entry.filename && changeMessageId
          ? `[${location}](${changeLogMessageUrl(changeMessageId)})`
          : location;
      return `**${locationHeader}**\n${entry.message || ''}`;
    }
    return entry.message || '';
  }

  function changeLogMessageUrl(changeMessageId) {
    const changePath = global.location.pathname.replace(/(\/\+\/\d+).*/, '$1');
    return `${changePath}?forceReload=true#message-${encodeURIComponent(changeMessageId)}`;
  }

  function formatAgentEntries(entries) {
    const orderedEntries = orderAgentEntries(entries);
    const reviewScore = orderedEntries.map(reviewAi.entries.formatReviewScore).find(Boolean);
    const messages = orderedEntries
      .map(entry =>
        formatAgentEntry(entry, {
          includeReviewScore: false,
          suppressScoredPatchSetLocation: true,
        })
      )
      .filter(Boolean);
    if (reviewScore && messages.length) {
      messages[0] = `**${reviewScore}**\n\n${messages[0]}`;
    } else if (reviewScore) {
      messages.push(`**${reviewScore}**`);
    }
    return messages.join(responseEntrySeparator);
  }

  function unwrapCommitMessageSuggestion(text) {
    return text.replace(
      /(^\*\*(?:\[\/COMMIT_MSG(?::\d+)?\]\([^\r\n]+\)|\/COMMIT_MSG(?::\d+)?)\*\*\r?\n[\s\S]*?)^```suggestion[^\r\n]*\r?\n([\s\S]*?)\r?\n```(?=\r?\n\r?\n---|\s*$)/gm,
      '$1$2'
    );
  }

  function linkConversationReplyHeaders(conversation, entries) {
    const assistantEntries = entries.filter(
      entry => isAssistantEntry(entry) && entry.filename && getChangeMessageId(entry)
    );
    (conversation.turns || []).forEach(turn => {
      [turn.response, turn.chat_response].filter(Boolean).forEach(response => {
        (response.response_parts || []).forEach(part => {
          if (!part.text) {
            return;
          }
          part.text = unwrapCommitMessageSuggestion(part.text);
          assistantEntries.forEach(entry => {
            const plainEntry = formatAgentEntry(
              {...entry, changeMessageId: null, change_message_id: null},
              {includeReviewScore: false, suppressScoredPatchSetLocation: true}
            );
            const linkedEntry = formatAgentEntry(entry, {
              includeReviewScore: false,
              suppressScoredPatchSetLocation: true,
            });
            part.text = part.text.replace(plainEntry, linkedEntry);
          });
        });
      });
    });
    return conversation;
  }

  function getChangeMessageId(entry) {
    return entry.changeMessageId || entry.change_message_id;
  }

  function buildClientData(overridesPreviousTurn) {
    if (!overridesPreviousTurn) {
      return '{}';
    }
    return JSON.stringify({
      overridesPreviousTurn: true,
      actionId: defaultActionId,
      contextItems: [],
      isBackgroundRequest: false,
    });
  }

  function getConversationTitle(prompt) {
    const normalized = (prompt || '').replace(/\s+/g, ' ').trim();
    if (!normalized) {
      return 'ReviewAI conversation';
    }
    return normalized.length > 80 ? `${normalized.slice(0, 77)}...` : normalized;
  }

  function stableUuid(value) {
    const input = String(value || '').toLowerCase();
    const parts = [
      hash32(input, 0x811c9dc5),
      hash32(input, 0x01000193),
      hash32(input, 0x85ebca6b),
      hash32(input, 0xc2b2ae35),
    ];
    const hex = parts.map(part => part.toString(16).padStart(8, '0')).join('');
    const variant = ((parseInt(hex.slice(16, 17), 16) & 0x3) | 0x8).toString(16);
    return [
      hex.slice(0, 8),
      hex.slice(8, 12),
      `4${hex.slice(13, 16)}`,
      `${variant}${hex.slice(17, 20)}`,
      hex.slice(20, 32),
    ].join('-');
  }

  function hash32(input, seed) {
    let hash = seed >>> 0;
    for (let i = 0; i < input.length; i++) {
      hash ^= input.charCodeAt(i);
      hash = Math.imul(hash, 0x01000193) >>> 0;
    }
    hash ^= hash >>> 16;
    hash = Math.imul(hash, 0x7feb352d) >>> 0;
    hash ^= hash >>> 15;
    hash = Math.imul(hash, 0x846ca68b) >>> 0;
    hash ^= hash >>> 16;
    return hash >>> 0;
  }

  function toDisplayName(value) {
    const knownNames = {
      openai: 'OpenAI',
      gemini: 'Gemini',
      deepseek: 'DeepSeek',
      moonshot: 'Moonshot',
    };
    const normalized = String(value || '').toLowerCase();
    if (!normalized) {
      return 'ReviewAI';
    }
    if (knownNames[normalized]) {
      return knownNames[normalized];
    }
    return normalized
      .split(/[_\s-]+/)
      .filter(Boolean)
      .map(part => part.charAt(0).toUpperCase() + part.slice(1))
      .join(' ');
  }

  function toProviderDisplayName(value) {
    const routeParts = String(value || '')
      .split('/')
      .filter(Boolean);
    return toDisplayName(routeParts.length ? routeParts[routeParts.length - 1] : value);
  }

  function emptyModelsResponse() {
    return {
      models: [],
      custom_actions: [],
    };
  }

  function emptyActionsResponse() {
    return {
      actions: [],
      default_action_id: null,
    };
  }

  function canAiReview(modelInfo) {
    return !(modelInfo && modelInfo.can_ai_review === false);
  }

  function configuredModels(modelInfo) {
    if (Array.isArray(modelInfo && modelInfo.models)) {
      return modelInfo.models;
    }
    if (!modelInfo) {
      return [];
    }
    return [
      {
        model_id: 'reviewai/default',
        provider: modelInfo.provider,
        ai_model: modelInfo.ai_model,
      },
    ];
  }

  reviewAi.agentUtils = {
    agentConfig,
    defaultActionId,
    pendingTurnKey,
    pendingResponseText,
    latestUpdated,
    withoutNotice,
    reloadChangeView,
    assistantEntriesSince,
    buildChatResponse,
    sleep,
    getChangeNumber,
    entryKey,
    isAssistantEntry,
    isDynamicConfigurationEntry,
    isPanelResponse,
    mergePanelResponseWithHistory,
    isCommandPrompt,
    isDirectResponsePrompt,
    joinAgentResponses,
    normalizeResponseEntrySeparators,
    formatAgentEntry,
    formatAgentEntries,
    linkConversationReplyHeaders,
    buildClientData,
    getConversationTitle,
    stableUuid,
    toProviderDisplayName,
    emptyModelsResponse,
    emptyActionsResponse,
    canAiReview,
    configuredModels,
  };
})(window);
