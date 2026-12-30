/*
 * Copyright (c) 2026. The Android Open Source Project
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

package com.googlesource.gerrit.plugins.reviewai.config;

import static com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.code.context.CodeContextPolicyBase.CodeContextPolicies;

import com.google.gerrit.entities.Account;
import com.google.gerrit.extensions.api.GerritApi;
import com.google.gerrit.server.config.PluginConfig;
import com.google.gerrit.server.util.OneOffRequestContext;
import com.googlesource.gerrit.plugins.reviewai.aibackend.common.client.prompt.skills.ReviewAgentSkills;
import com.googlesource.gerrit.plugins.reviewai.settings.AiProviderType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class Configuration extends ConfigCore {
  // Config Constants
  public static final String DEFAULT_EMPTY_SETTING = "";

  // Default Config values
  public static final String OPENAI_DOMAIN = AiProviderConfiguration.OPENAI_DOMAIN;
  public static final String GEMINI_DOMAIN = AiProviderConfiguration.GEMINI_DOMAIN;
  public static final String DEEPSEEK_DOMAIN = AiProviderConfiguration.DEEPSEEK_DOMAIN;
  public static final String MOONSHOT_DOMAIN = AiProviderConfiguration.MOONSHOT_DOMAIN;
  public static final String OLLAMA_DOMAIN = AiProviderConfiguration.OLLAMA_DOMAIN;
  public static final String ANTHROPIC_DOMAIN = AiProviderConfiguration.ANTHROPIC_DOMAIN;
  public static final String DEFAULT_OPENAI_AI_MODEL =
      AiProviderConfiguration.DEFAULT_OPENAI_AI_MODEL;
  public static final String DEFAULT_GEMINI_AI_MODEL =
      AiProviderConfiguration.DEFAULT_GEMINI_AI_MODEL;
  public static final String DEFAULT_DEEPSEEK_AI_MODEL =
      AiProviderConfiguration.DEFAULT_DEEPSEEK_AI_MODEL;
  public static final String DEFAULT_MOONSHOT_AI_MODEL =
      AiProviderConfiguration.DEFAULT_MOONSHOT_AI_MODEL;
  public static final String DEFAULT_OLLAMA_AI_MODEL =
      AiProviderConfiguration.DEFAULT_OLLAMA_AI_MODEL;
  public static final String DEFAULT_OPENAI_ESTIMATOR_MODEL =
      AiProviderConfiguration.DEFAULT_OPENAI_ESTIMATOR_MODEL;
  public static final String DEFAULT_GEMINI_ESTIMATOR_MODEL =
      AiProviderConfiguration.DEFAULT_GEMINI_ESTIMATOR_MODEL;
  public static final String DEFAULT_DEEPSEEK_ESTIMATOR_MODEL =
      AiProviderConfiguration.DEFAULT_DEEPSEEK_ESTIMATOR_MODEL;
  public static final String DEFAULT_MOONSHOT_ESTIMATOR_MODEL =
      AiProviderConfiguration.DEFAULT_MOONSHOT_ESTIMATOR_MODEL;
  public static final String DEFAULT_OLLAMA_ESTIMATOR_MODEL =
      AiProviderConfiguration.DEFAULT_OLLAMA_ESTIMATOR_MODEL;
  public static final String DEFAULT_ANTHROPIC_ESTIMATOR_MODEL =
      AiProviderConfiguration.DEFAULT_ANTHROPIC_ESTIMATOR_MODEL;
  public static final double DEFAULT_AI_REVIEW_TEMPERATURE = 0.2;
  public static final double DEFAULT_AI_COMMENT_TEMPERATURE = 1.0;

  private static final String KEY_AI_TOKENS = AiProviderConfiguration.KEY_AI_TOKENS;
  private static final String KEY_AI_MODELS = AiProviderConfiguration.KEY_AI_MODELS;
  private static final String KEY_AI_PROVIDER = AiProviderConfiguration.KEY_AI_PROVIDER;
  private static final String KEY_AI_AGENT_MODELS = AiAgentModelConfiguration.KEY;
  private static final boolean DEFAULT_REVIEW_PATCH_SET = true;
  private static final boolean DEFAULT_REVIEW_COMMIT_MESSAGES = true;
  private static final boolean DEFAULT_AI_REVIEW_USAGE_IN_MESSAGE = false;
  private static final boolean DEFAULT_FULL_FILE_REVIEW = true;
  private static final String DEFAULT_CODE_CONTEXT_POLICY = "ON_DEMAND";
  private static final String DEFAULT_ENABLED_FILE_EXTENSIONS =
      String.join(
          ",",
          new String[] {
            ".py", ".java", ".js", ".ts", ".html", ".css", ".cs", ".cpp", ".c", ".h", ".php", ".rb",
            ".swift", ".kt", ".r", ".jl", ".go", ".scala", ".pl", ".pm", ".rs", ".dart", ".lua",
            ".sh", ".vb", ".bat"
          });
  private static final String DEFAULT_DISABLED_FILE_EXTENSIONS = "";
  private static final List<String> DEFAULT_DIRECTIVES = new ArrayList<>();
  private static final List<String> DEFAULT_COMMIT_MESSAGE_DIRECTIVES = new ArrayList<>();
  private static final List<String> DEFAULT_CODE_CONTEXT_PROJECTS = new ArrayList<>();
  private static final List<String> DEFAULT_GENERATED_FILE_PATTERNS = new ArrayList<>();
  private static final int DEFAULT_MAX_REVIEW_LINES = 1000;
  private static final int DEFAULT_PATCH_CONTEXT_LINES = 3;
  private static final int DEFAULT_PATCH_FULL_FILE_MAX_BYTES = 0;
  private static final int DEFAULT_PATCH_CONTEXT_BUDGET_LINES = 0;
  private static final boolean DEFAULT_AI_REVIEW_WORK_IN_PROGRESS = false;
  private static final boolean DEFAULT_REVIEW_GROUP_SPLIT_SINGLE_PROJECT = false;
  private static final int DEFAULT_REVIEW_GROUP_SPLIT_MIN_CHANGED_LINES = 0;
  private static final int DEFAULT_AI_REVIEWED_LABEL_VALUE = 1;
  private static final boolean DEFAULT_COMMIT_MESSAGE_REVIEW_TOOLS = true;
  private static final boolean DEFAULT_COMMIT_MESSAGE_REVIEW_DIRECTIVES = true;
  private static final boolean DEFAULT_ENABLED_VOTING = false;
  private static final boolean DEFAULT_AI_PROJECT_INSTRUCTIONS_IN_REVIEWS = false;
  private static final boolean DEFAULT_CONVERT_NEUTRAL_REVIEW_SCORE_TO_POSITIVE = true;
  private static final double DEFAULT_FILTER_COMMENTS_RELEVANCE_THRESHOLD = 0.6;
  private static final boolean DEFAULT_MULTI_AGENT_MODE = false;
  private static final String DEFAULT_AGENT_SPECIALIZATION_LEVEL = "SINGLE_AGENT";
  private static final int DEFAULT_AI_CONNECTION_TIMEOUT = 180;
  private static final int DEFAULT_AI_CONNECTION_MAX_RETRY_ATTEMPTS = 2;
  private static final int DEFAULT_AI_UPLOADED_CHUNK_SIZE_MB = 5;
  private static final int DEFAULT_AI_MAX_CONCURRENT_REQUESTS = 0;
  private static final int DEFAULT_AI_MAX_MEMORY_TOKENS = 16384;
  private static final int DEFAULT_AI_MAX_TOOL_RESPONSE_ROUNDS = 3;
  private static final int DEFAULT_AI_FINAL_ANSWER_MAX_OUTPUT_TOKENS = 0;
  private static final int DEFAULT_TOPIC_PATCH_SET_WAIT_MS = 3000;
  private static final String DEFAULT_TOPIC_REVIEW_SCOPE = "PROJECT_BRANCH";
  private static final String DEFAULT_CODE_CONTEXT_SEARCH_SCOPE = "CHANGED_FILES";
  private static final boolean DEFAULT_AI_PROVIDER_ZDR = false;
  private static final int DEFAULT_OLLAMA_CONTEXT_WINDOW = 16384;
  private static final int DEFAULT_OLLAMA_RESPONSE_LENGTH = -1;
  private static final boolean DEFAULT_OLLAMA_THINK = false;
  private static final String DEFAULT_ANTHROPIC_EFFORT = "high";
  private static final String DEFAULT_ANTHROPIC_HAIKU_EFFORT = "medium";
  private static final int DEFAULT_ANTHROPIC_MAX_TOKENS = 32000;
  private static final int DEFAULT_ANTHROPIC_HAIKU_MAX_TOKENS = 12000;
  private static final boolean DEFAULT_ANTHROPIC_FALLBACK = true;
  private static final boolean DEFAULT_ANTHROPIC_THINK_FIRST = true;
  private static final double DEFAULT_ANTHROPIC_RELEVANCE_THRESHOLD = 0.4;
  private static final String DEFAULT_MOCK_AI_ADDRESS = DEFAULT_EMPTY_SETTING;
  private static final List<String> DEFAULT_SELECTIVE_LOG_LEVEL_OVERRIDE = new ArrayList<>();
  // A budget of zero means "no limit".
  private static final double DEFAULT_AI_BUDGET_USD = 0.0;

  // Config setting keys
  public static final String KEY_AI_SYSTEM_PROMPT_INSTRUCTIONS = "aiSystemPromptInstructions";
  public static final String KEY_AI_RELEVANCE_RULES = "aiRelevanceRules";
  public static final String KEY_AI_REVIEW_TEMPERATURE = "aiReviewTemperature";
  public static final String KEY_AI_COMMENT_TEMPERATURE = "aiCommentTemperature";
  public static final String KEY_DIRECTIVES = "directive";
  public static final String KEY_COMMIT_MESSAGE_DIRECTIVE = "commitMessageDirective";
  public static final String KEY_GENERATED_FILE_PATTERN = "generatedFilePattern";
  public static final String KEY_CODE_CONTEXT_PROJECT = "codeContextProject";
  public static final String KEY_GERRIT_USERNAME = "gerritUserName";
  public static final String KEY_SELECTIVE_LOG_LEVEL_OVERRIDE = "selectiveLogLevelOverride";
  public static final String KEY_MOCK_AI_ADDRESS = "mockAiAddress";
  public static final String KEY_AI_ADMINISTRATORS_GROUP = "aiAdministratorsGroup";
  public static final String KEY_AI_PRICING = "aiPricing";
  public static final String KEY_AI_BUDGET_DAILY_USD = "aiBudgetDailyUsd";
  public static final String KEY_AI_BUDGET_MONTHLY_USD = "aiBudgetMonthlyUsd";
  public static final String KEY_AI_BUDGET_PROJECT_MONTHLY_USD = "aiBudgetProjectMonthlyUsd";
  public static final String KEY_AI_REVIEW_APPLICABLE_IF = "aiReviewApplicableIf";
  public static final String KEY_STORE_URL = "storeUrl";
  public static final String KEY_STORE_USERNAME = "storeUsername";
  public static final String KEY_STORE_PASSWORD = "storePassword";

  // Config entry keys with list values
  public static final Set<String> LIST_TYPE_ENTRY_KEYS =
      Set.of(
          KEY_DIRECTIVES,
          KEY_COMMIT_MESSAGE_DIRECTIVE,
          KEY_GENERATED_FILE_PATTERN,
          KEY_CODE_CONTEXT_PROJECT,
          KEY_SELECTIVE_LOG_LEVEL_OVERRIDE,
          KEY_AI_PROVIDER,
          KEY_AI_MODELS,
          KEY_AI_AGENT_MODELS,
          KEY_AI_TOKENS,
          KEY_AI_PRICING);

  // Accessed reflectively by ConfigCore for key validation and configuration dumps.
  @SuppressWarnings("PMD.UnusedPrivateField")
  private static final String KEY_AI_DOMAIN = AiProviderConfiguration.KEY_AI_DOMAIN;

  private static final String KEY_REVIEW_COMMIT_MESSAGES = "aiReviewCommitMessages";
  private static final String KEY_AI_REVIEW_USAGE_IN_MESSAGE = "aiReviewUsageInMessage";
  private static final String KEY_REVIEW_PATCH_SET = "aiReviewPatchSet";
  private static final String KEY_FULL_FILE_REVIEW = "aiFullFileReview";
  private static final String KEY_CODE_CONTEXT_POLICY = "codeContextPolicy";
  private static final String KEY_MAX_REVIEW_LINES = "maxReviewLines";
  private static final String KEY_PATCH_CONTEXT_LINES = "patchContextLines";
  private static final String KEY_PATCH_FULL_FILE_MAX_BYTES = "patchFullFileMaxBytes";
  private static final String KEY_PATCH_CONTEXT_BUDGET_LINES = "patchContextBudgetLines";
  private static final String KEY_AI_REVIEW_WORK_IN_PROGRESS = "aiReviewWorkInProgress";
  private static final String KEY_REVIEW_GROUP_SPLIT_SINGLE_PROJECT =
      "reviewGroupSplitSingleProject";
  private static final String KEY_REVIEW_GROUP_SPLIT_MIN_CHANGED_LINES =
      "reviewGroupSplitMinChangedLines";
  private static final String KEY_COMMIT_MESSAGE_REVIEW_TOOLS = "commitMessageReviewTools";
  private static final String KEY_COMMIT_MESSAGE_REVIEW_DIRECTIVES =
      "commitMessageReviewDirectives";
  private static final String KEY_AI_REVIEWED_LABEL = "aiReviewedLabel";
  private static final String KEY_AI_REVIEWED_LABEL_VALUE = "aiReviewedLabelValue";
  private static final String KEY_ENABLED_FILE_EXTENSIONS = "enabledFileExtensions";
  private static final String KEY_DISABLED_FILE_EXTENSIONS = "disabledFileExtensions";
  private static final String KEY_ENABLED_VOTING = "enabledVoting";
  private static final String KEY_AI_PROJECT_INSTRUCTIONS_IN_REVIEWS =
      "aiProjectInstructionsInReviews";
  private static final String KEY_CONVERT_NEUTRAL_REVIEW_SCORE_TO_POSITIVE =
      "convertNeutralReviewScoreToPositive";
  private static final String KEY_FILTER_COMMENTS_RELEVANCE_THRESHOLD =
      "filterCommentsRelevanceThreshold";

  // Accessed reflectively by ConfigCore for key validation and configuration dumps.
  @SuppressWarnings("PMD.UnusedPrivateField")
  private static final String KEY_AI_MODELS_DEFAULT = AiProviderConfiguration.KEY_AI_MODELS_DEFAULT;

  private static final String KEY_AI_MAX_MEMORY_TOKENS = "aiMaxMemoryTokens";
  private static final String KEY_MULTI_AGENT_MODE = "multiAgentMode";
  private static final String KEY_AGENT_SPECIALIZATION_LEVEL = "agentSpecializationLevel";
  private static final String KEY_AI_CONNECTION_TIMEOUT = "aiConnectionTimeout";
  private static final String KEY_AI_CONNECTION_MAX_RETRY_ATTEMPTS = "aiConnectionMaxRetryAttempts";
  private static final String KEY_AI_UPLOADED_CHUNK_SIZE_MB = "aiUploadedChunkSizeMb";
  private static final String KEY_AI_MAX_CONCURRENT_REQUESTS = "aiMaxConcurrentRequests";
  private static final String KEY_AI_MAX_TOOL_RESPONSE_ROUNDS = "aiMaxToolResponseRounds";
  private static final String KEY_AI_FINAL_ANSWER_MAX_OUTPUT_TOKENS =
      "aiFinalAnswerMaxOutputTokens";
  private static final String KEY_TOPIC_PATCH_SET_WAIT_MS = "topicPatchSetWaitMs";
  private static final String KEY_TOPIC_REVIEW_SCOPE = "topicReviewScope";
  private static final String KEY_CODE_CONTEXT_SEARCH_SCOPE = "codeContextSearchScope";
  private static final String KEY_AI_PROVIDER_ZDR = "aiProviderZdr";
  private static final String KEY_OLLAMA_CONTEXT_WINDOW = "ollamaContextWindow";
  private static final String KEY_OLLAMA_DOMAIN = "ollamaDomain";
  private static final String KEY_OLLAMA_RESPONSE_LENGTH = "ollamaResponseLength";
  private static final String KEY_OLLAMA_THINK = "ollamaThink";
  private static final String KEY_ANTHROPIC_EFFORT = "anthropicEffort";
  private static final String KEY_ANTHROPIC_MAX_TOKENS = "anthropicMaxTokens";
  private static final String KEY_ANTHROPIC_FALLBACK = "anthropicFallback";
  private static final String KEY_ANTHROPIC_THINK_FIRST = "anthropicThinkFirst";
  private static final String KEY_ANTHROPIC_RELEVANCE_THRESHOLD = "anthropicRelevanceThreshold";
  private static final String KEY_GEMINI_THINKING_LEVEL = "geminiThinkingLevel";
  private static final String KEY_AI_SPENDING_LIMIT_COOLDOWN_MINUTES =
      "aiSpendingLimitCooldownMinutes";
  private static final int DEFAULT_AI_SPENDING_LIMIT_COOLDOWN_MINUTES = 30;
  private static final String KEY_AI_FALLBACK_MODEL = "aiFallbackModel";
  private final AiProviderConfiguration aiProviderConfiguration;
  private final ThreadLocal<AiModelRoute> aiModelRouteOverride = new ThreadLocal<>();
  // Set for the configuration of an automatic review (see ignoreSelectedAiModel).
  private volatile boolean selectedAiModelIgnored;

  public Configuration(
      OneOffRequestContext context,
      GerritApi gerritApi,
      PluginConfig globalConfig,
      PluginConfig projectConfig,
      String gerritUserEmail,
      Account.Id userId) {
    super(context, gerritApi, globalConfig, projectConfig, gerritUserEmail, userId);
    aiProviderConfiguration = new AiProviderConfiguration(this);
  }

  /** Gemini {@code thinking_level} values that every Gemini 3 and later model accepts. */
  public enum GeminiThinkingLevel {
    LOW,
    MEDIUM,
    HIGH
  }

  public enum AgentSpecializationLevel {
    SINGLE_AGENT,
    SCOPED_AGENTS,
    SPECIALIZED_AGENTS
  }

  public enum TopicReviewScope {
    PROJECT_BRANCH,
    SUBMITTED_TOGETHER
  }

  /** What the on-demand grep and tree tools cover (get_content can always open any file). */
  public enum CodeContextSearchScope {
    /** Only the files changed by the patch set, as upstream. */
    CHANGED_FILES,
    /** The whole repository at the patch set, with bounded results. */
    REPOSITORY
  }

  public String getAiToken() {
    return aiProviderConfiguration.getAiToken();
  }

  public String getGerritUserName() {
    return getValidatedOrThrow(KEY_GERRIT_USERNAME);
  }

  public String getAiDomain() {
    return aiProviderConfiguration.getAiDomain();
  }

  public String getAiModel() {
    return aiProviderConfiguration.getAiModel();
  }

  public Map<AiAgentRole, String> getAiAgentModels() {
    return AiAgentModelConfiguration.resolve(this);
  }

  public List<String> getAiProviders() {
    return aiProviderConfiguration.getAiProviders();
  }

  public List<String> getAiModels() {
    return aiProviderConfiguration.getAiModels();
  }

  public List<String> getAiModels(boolean includeMockAiModels) {
    return aiProviderConfiguration.getAiModels(includeMockAiModels);
  }

  public String getAiModelsDefault() {
    return aiProviderConfiguration.getAiModelsDefault();
  }

  public List<String> getAiPricing() {
    return splitListIntoItems(KEY_AI_PRICING, List.of());
  }

  /** Global-only daily budget, in USD, for the estimated AI cost of the whole site (0 = none). */
  public double getAiBudgetDailyUsd() {
    return parseBudget(
        KEY_AI_BUDGET_DAILY_USD, globalConfig.getString(KEY_AI_BUDGET_DAILY_USD, null));
  }

  /** Global-only monthly budget, in USD, for the estimated AI cost of the whole site (0 = none). */
  public double getAiBudgetMonthlyUsd() {
    return parseBudget(
        KEY_AI_BUDGET_MONTHLY_USD, globalConfig.getString(KEY_AI_BUDGET_MONTHLY_USD, null));
  }

  /**
   * Monthly budget, in USD, for the estimated AI cost of one project (0 = none). Read with project
   * inheritance, so it can be set on a parent project, and falls back to the global value.
   */
  public double getAiBudgetProjectMonthlyUsd() {
    return parseBudget(
        KEY_AI_BUDGET_PROJECT_MONTHLY_USD, getString(KEY_AI_BUDGET_PROJECT_MONTHLY_USD, null));
  }

  public AiModelRoute getSelectedAiModelRoute() {
    return aiProviderConfiguration.getSelectedAiModelRoute();
  }

  public Optional<AiModelRoute> getDefaultAiModelRoute() {
    return aiProviderConfiguration.getDefaultAiModelRoute();
  }

  public Optional<AiModelRoute> getDefaultRealAiModelRoute() {
    return aiProviderConfiguration.getDefaultRealAiModelRoute();
  }

  public Optional<AiModelRoute> resolveMockAiFallbackRoute(String responseText) {
    return DevMockAiConfigurationBridge.resolveFallbackRoute(
        this, responseText, getAiModels(), getAiModelsDefault());
  }

  public boolean isSelectedMockAiModelRoute() {
    return DevMockAiConfigurationBridge.isSelectedMockAiModelRoute(this, getSelectedAiModelRoute());
  }

  public <T> T withAiModelRoute(AiModelRoute route, Callable<T> callable) throws Exception {
    AiModelRoute previousRoute = aiModelRouteOverride.get();
    aiModelRouteOverride.set(route);
    try {
      return callable.call();
    } finally {
      if (previousRoute == null) {
        aiModelRouteOverride.remove();
      } else {
        aiModelRouteOverride.set(previousRoute);
      }
    }
  }

  /**
   * Makes this configuration ignore the model chosen in the Review Agent chat ({@code
   * selectedAiModel} of the change's dynamic configuration). Automatic reviews call it: a model
   * picked for one chat question must not stay the model of every later automatic review of the
   * change. Chat replies and explicitly requested reviews keep the chosen model.
   */
  public void ignoreSelectedAiModel() {
    selectedAiModelIgnored = true;
  }

  public boolean isSelectedAiModelIgnored() {
    return selectedAiModelIgnored;
  }

  /**
   * Returns a task that runs with the model route override of the calling thread ({@link
   * #withAiModelRoute}), for work handed to another thread: the agents of a multi-agent review run
   * on an executor.
   */
  public static <T> Callable<T> withCurrentAiModelRoute(Configuration config, Callable<T> task) {
    Optional<AiModelRoute> route =
        config == null ? Optional.empty() : config.getAiModelRouteOverride();
    if (route == null || route.isEmpty()) {
      return task;
    }
    return () -> config.withAiModelRoute(route.get(), task);
  }

  Optional<AiModelRoute> getAiModelRouteOverride() {
    return Optional.ofNullable(aiModelRouteOverride.get());
  }

  public AiProviderType getAiProviderType() {
    return aiProviderConfiguration.getAiProviderType();
  }

  // The default system prompt/instructions are specified in the bundled skills and are passed as a
  // parameter
  public String getAiSystemPromptInstructions(String defaultAiSystemPromptInstructions) {
    return getString(KEY_AI_SYSTEM_PROMPT_INSTRUCTIONS, defaultAiSystemPromptInstructions);
  }

  public Optional<String> getConfiguredAiSystemPromptInstructions() {
    String value = getString(KEY_AI_SYSTEM_PROMPT_INSTRUCTIONS);
    return value == null || value.isBlank() ? Optional.empty() : Optional.of(value);
  }

  // If the default system prompt/instructions are not available in the caller's scope (e.g., when
  // displaying the configuration after a command request), they are retrieved from the bundled
  // skill.
  public String getAiSystemPromptInstructions() {
    return getAiSystemPromptInstructions(ReviewAgentSkills.section("review-common", "System"));
  }

  public boolean getAiReviewPatchSet() {
    return getBoolean(KEY_REVIEW_PATCH_SET, DEFAULT_REVIEW_PATCH_SET);
  }

  /** Whether review messages end with the review's token usage and estimated cost. */
  public boolean getAiReviewUsageInMessage() {
    return getBoolean(KEY_AI_REVIEW_USAGE_IN_MESSAGE, DEFAULT_AI_REVIEW_USAGE_IN_MESSAGE);
  }

  public boolean getAiReviewCommitMessages() {
    return getBoolean(KEY_REVIEW_COMMIT_MESSAGES, DEFAULT_REVIEW_COMMIT_MESSAGES);
  }

  public boolean getAiFullFileReview() {
    return getBoolean(KEY_FULL_FILE_REVIEW, DEFAULT_FULL_FILE_REVIEW);
  }

  public CodeContextPolicies getCodeContextPolicy() {
    return getEnum(KEY_CODE_CONTEXT_POLICY, DEFAULT_CODE_CONTEXT_POLICY, CodeContextPolicies.class);
  }

  public List<String> getCodeContextProject() {
    return splitListIntoItems(KEY_CODE_CONTEXT_PROJECT, DEFAULT_CODE_CONTEXT_PROJECTS);
  }

  public int getMaxReviewLines() {
    return getInt(KEY_MAX_REVIEW_LINES, DEFAULT_MAX_REVIEW_LINES);
  }

  public int getPatchContextLines() {
    return Math.max(
        0,
        Integer.parseInt(
            getString(KEY_PATCH_CONTEXT_LINES, String.valueOf(DEFAULT_PATCH_CONTEXT_LINES))));
  }

  /**
   * Changed text files up to this size are sent with their whole content as context, instead of
   * {@link #getPatchContextLines()} lines around each hunk; 0 (default) turns it off.
   */
  public int getPatchFullFileMaxBytes() {
    return Math.max(0, getInt(KEY_PATCH_FULL_FILE_MAX_BYTES, DEFAULT_PATCH_FULL_FILE_MAX_BYTES));
  }

  /**
   * Line budget of the patch sent to the AI. A longer patch gets less context around its hunks,
   * file by file, until it fits: whole files first, then 25 and 10 lines, then {@link
   * #getPatchContextLines()}. 0 (default) turns it off.
   */
  public int getPatchContextBudgetLines() {
    return Math.max(0, getInt(KEY_PATCH_CONTEXT_BUDGET_LINES, DEFAULT_PATCH_CONTEXT_BUDGET_LINES));
  }

  /**
   * Whether a review group whose changes are all in one project (a relation chain) is reviewed
   * change by change, each with the others as context, instead of as one merged patch; groups
   * across projects stay merged.
   */
  public boolean getReviewGroupSplitSingleProject() {
    return getBoolean(
        KEY_REVIEW_GROUP_SPLIT_SINGLE_PROJECT, DEFAULT_REVIEW_GROUP_SPLIT_SINGLE_PROJECT);
  }

  /**
   * With {@link #getReviewGroupSplitSingleProject()}, a single-project group is split only when its
   * reviewable changes add and remove more lines than this (context not counted); smaller chains
   * stay one merged review. 0 (default) splits every single-project group.
   */
  public int getReviewGroupSplitMinChangedLines() {
    return Math.max(
        0,
        getInt(
            KEY_REVIEW_GROUP_SPLIT_MIN_CHANGED_LINES,
            DEFAULT_REVIEW_GROUP_SPLIT_MIN_CHANGED_LINES));
  }

  /**
   * Whether the commit-message reviewer may call the on-demand code context tools. Without them it
   * answers from the commit message and the patch in one request.
   */
  public boolean getCommitMessageReviewTools() {
    return getBoolean(KEY_COMMIT_MESSAGE_REVIEW_TOOLS, DEFAULT_COMMIT_MESSAGE_REVIEW_TOOLS);
  }

  /**
   * Whether the scoped commit-message reviewer also gets the configured {@code directive} rules,
   * which are usually about code; its own rules are {@code commitMessageDirective}.
   */
  public boolean getCommitMessageReviewDirectives() {
    return getBoolean(
        KEY_COMMIT_MESSAGE_REVIEW_DIRECTIVES, DEFAULT_COMMIT_MESSAGE_REVIEW_DIRECTIVES);
  }

  /** Whether automatic reviews also cover Work In Progress changes; manual reviews always do. */
  public boolean getAiReviewWorkInProgress() {
    return getBoolean(KEY_AI_REVIEW_WORK_IN_PROGRESS, DEFAULT_AI_REVIEW_WORK_IN_PROGRESS);
  }

  /**
   * Label voted on every change that a review completed, for example {@code AI-Review}, so that the
   * reviewed patch sets are visible and searchable; empty (default) votes nothing.
   */
  public String getAiReviewedLabel() {
    return getString(KEY_AI_REVIEWED_LABEL, "").trim();
  }

  public int getAiReviewedLabelValue() {
    return getInt(KEY_AI_REVIEWED_LABEL_VALUE, DEFAULT_AI_REVIEWED_LABEL_VALUE);
  }

  public List<String> getEnabledFileExtensions() {
    return splitConfigRemoveDots(
        getString(KEY_ENABLED_FILE_EXTENSIONS, DEFAULT_ENABLED_FILE_EXTENSIONS));
  }

  public List<String> getDisabledFileExtensions() {
    return splitConfigRemoveDots(
        getString(KEY_DISABLED_FILE_EXTENSIONS, DEFAULT_DISABLED_FILE_EXTENSIONS));
  }

  public List<String> getDirective() {
    return splitListIntoItems(KEY_DIRECTIVES, DEFAULT_DIRECTIVES);
  }

  public List<String> getCommitMessageDirective() {
    return splitListIntoItems(KEY_COMMIT_MESSAGE_DIRECTIVE, DEFAULT_COMMIT_MESSAGE_DIRECTIVES);
  }

  /** Glob patterns of generated files, which the AI gets as a placeholder instead of a diff. */
  public List<String> getGeneratedFilePattern() {
    return splitListIntoItems(KEY_GENERATED_FILE_PATTERN, DEFAULT_GENERATED_FILE_PATTERNS);
  }

  public boolean getAiProjectInstructionsInReviews() {
    return getBoolean(
        KEY_AI_PROJECT_INSTRUCTIONS_IN_REVIEWS, DEFAULT_AI_PROJECT_INSTRUCTIONS_IN_REVIEWS);
  }

  public boolean isVotingEnabled() {
    return getBoolean(KEY_ENABLED_VOTING, DEFAULT_ENABLED_VOTING);
  }

  public boolean getConvertNeutralReviewScoreToPositive() {
    return getBoolean(
        KEY_CONVERT_NEUTRAL_REVIEW_SCORE_TO_POSITIVE,
        DEFAULT_CONVERT_NEUTRAL_REVIEW_SCORE_TO_POSITIVE);
  }

  /**
   * Replies scored below this relevance are dropped. Claude scores its findings lower than Gemini,
   * so the Anthropic provider has a threshold of its own.
   */
  public double getFilterCommentsRelevanceThreshold() {
    if (getAiProviderType() == AiProviderType.ANTHROPIC) {
      return getDouble(KEY_ANTHROPIC_RELEVANCE_THRESHOLD, DEFAULT_ANTHROPIC_RELEVANCE_THRESHOLD);
    }
    return getDouble(
        KEY_FILTER_COMMENTS_RELEVANCE_THRESHOLD, DEFAULT_FILTER_COMMENTS_RELEVANCE_THRESHOLD);
  }

  public String getAiRelevanceRules() {
    return getString(KEY_AI_RELEVANCE_RULES, DEFAULT_EMPTY_SETTING);
  }

  public String getAiReviewTemperature() {
    return getString(KEY_AI_REVIEW_TEMPERATURE, String.valueOf(DEFAULT_AI_REVIEW_TEMPERATURE));
  }

  public String getAiCommentTemperature() {
    return getString(KEY_AI_COMMENT_TEMPERATURE, String.valueOf(DEFAULT_AI_COMMENT_TEMPERATURE));
  }

  public boolean getMultiAgentMode() {
    if (getString(KEY_AGENT_SPECIALIZATION_LEVEL, null) != null) {
      return getAgentSpecializationLevel() != AgentSpecializationLevel.SINGLE_AGENT;
    }
    return getBoolean(KEY_MULTI_AGENT_MODE, DEFAULT_MULTI_AGENT_MODE);
  }

  public AgentSpecializationLevel getAgentSpecializationLevel() {
    if (getString(KEY_AGENT_SPECIALIZATION_LEVEL, null) == null) {
      return getBoolean(KEY_MULTI_AGENT_MODE, DEFAULT_MULTI_AGENT_MODE)
          ? AgentSpecializationLevel.SCOPED_AGENTS
          : AgentSpecializationLevel.SINGLE_AGENT;
    }
    return getEnum(
        KEY_AGENT_SPECIALIZATION_LEVEL,
        DEFAULT_AGENT_SPECIALIZATION_LEVEL,
        AgentSpecializationLevel.class);
  }

  public int getAiConnectionTimeout() {
    return getInt(KEY_AI_CONNECTION_TIMEOUT, DEFAULT_AI_CONNECTION_TIMEOUT);
  }

  public int getAiMaxMemoryTokens() {
    return getInt(KEY_AI_MAX_MEMORY_TOKENS, DEFAULT_AI_MAX_MEMORY_TOKENS);
  }

  public int getAiConnectionMaxRetryAttempts() {
    return getInt(KEY_AI_CONNECTION_MAX_RETRY_ATTEMPTS, DEFAULT_AI_CONNECTION_MAX_RETRY_ATTEMPTS);
  }

  public int getAiUploadedChunkSizeMb() {
    return getInt(KEY_AI_UPLOADED_CHUNK_SIZE_MB, DEFAULT_AI_UPLOADED_CHUNK_SIZE_MB);
  }

  public int getAiMaxConcurrentRequests() {
    return Math.max(
        0,
        getIntAllowingProjectZero(
            KEY_AI_MAX_CONCURRENT_REQUESTS, DEFAULT_AI_MAX_CONCURRENT_REQUESTS));
  }

  public int getAiMaxToolResponseRounds() {
    return Math.max(
        1, getInt(KEY_AI_MAX_TOOL_RESPONSE_ROUNDS, DEFAULT_AI_MAX_TOOL_RESPONSE_ROUNDS));
  }

  /**
   * The output token limit of the requests that ask for the final answer after the tool budget (the
   * request after the last tool round, the rejection round and the tool-free retries); 0 or less
   * sets none.
   */
  public int getAiFinalAnswerMaxOutputTokens() {
    return Math.max(
        0,
        getInt(KEY_AI_FINAL_ANSWER_MAX_OUTPUT_TOKENS, DEFAULT_AI_FINAL_ANSWER_MAX_OUTPUT_TOKENS));
  }

  public int getTopicPatchSetWaitMs() {
    return Math.max(0, getInt(KEY_TOPIC_PATCH_SET_WAIT_MS, DEFAULT_TOPIC_PATCH_SET_WAIT_MS));
  }

  public TopicReviewScope getTopicReviewScope() {
    return getEnum(KEY_TOPIC_REVIEW_SCOPE, DEFAULT_TOPIC_REVIEW_SCOPE, TopicReviewScope.class);
  }

  public CodeContextSearchScope getCodeContextSearchScope() {
    return getEnum(
        KEY_CODE_CONTEXT_SEARCH_SCOPE,
        DEFAULT_CODE_CONTEXT_SEARCH_SCOPE,
        CodeContextSearchScope.class);
  }

  public boolean getAiProviderZdr() {
    return getBoolean(KEY_AI_PROVIDER_ZDR, DEFAULT_AI_PROVIDER_ZDR);
  }

  public int getOllamaContextWindow() {
    return Math.max(
        1, getIntAllowingProjectZero(KEY_OLLAMA_CONTEXT_WINDOW, DEFAULT_OLLAMA_CONTEXT_WINDOW));
  }

  public int getOllamaResponseLength() {
    return Math.max(
        -1, getIntAllowingProjectZero(KEY_OLLAMA_RESPONSE_LENGTH, DEFAULT_OLLAMA_RESPONSE_LENGTH));
  }

  public String getOllamaDomain() {
    String ollamaDomain = getString(KEY_OLLAMA_DOMAIN);
    if (ollamaDomain != null && !ollamaDomain.isBlank()) {
      return ollamaDomain;
    }
    return OLLAMA_DOMAIN;
  }

  public boolean getOllamaThink() {
    return getBoolean(KEY_OLLAMA_THINK, DEFAULT_OLLAMA_THINK);
  }

  /** Claude {@code output_config.effort}: low, medium, high, xhigh or max. */
  public String getAnthropicEffort() {
    return getString(
        KEY_ANTHROPIC_EFFORT,
        isHaiku() ? DEFAULT_ANTHROPIC_HAIKU_EFFORT : DEFAULT_ANTHROPIC_EFFORT);
  }

  /** Claude {@code max_tokens}, thinking included. */
  public int getAnthropicMaxTokens() {
    return Math.max(
        1,
        getInt(
            KEY_ANTHROPIC_MAX_TOKENS,
            isHaiku() ? DEFAULT_ANTHROPIC_HAIKU_MAX_TOKENS : DEFAULT_ANTHROPIC_MAX_TOKENS));
  }

  /**
   * Haiku runs the small agents. At high effort it once spent 32000 output tokens on thinking about
   * the commit messages of six changes and gave no answer.
   */
  private boolean isHaiku() {
    String model = getAiModel();
    return model != null && model.startsWith("claude-haiku");
  }

  /** Server-side refusal fallback ({@code fallbacks: "default"}) on the models that have one. */
  public boolean getAnthropicFallback() {
    return getBoolean(KEY_ANTHROPIC_FALLBACK, DEFAULT_ANTHROPIC_FALLBACK);
  }

  /** Whether Claude's system prompt ends with Anthropic's line that asks it to think first. */
  public boolean getAnthropicThinkFirst() {
    return getBoolean(KEY_ANTHROPIC_THINK_FIRST, DEFAULT_ANTHROPIC_THINK_FIRST);
  }

  /**
   * Gemini {@code thinking_level} of the review and chat models (Gemini 3 and later); empty, the
   * default, leaves the model's own default. An unknown value is reported like other unknown enum
   * settings and ignored.
   */
  public Optional<GeminiThinkingLevel> getGeminiThinkingLevel() {
    String value = getString(KEY_GEMINI_THINKING_LEVEL, DEFAULT_EMPTY_SETTING).trim();
    if (value.isEmpty()) {
      return Optional.empty();
    }
    try {
      return Optional.of(GeminiThinkingLevel.valueOf(value.toUpperCase(Locale.ROOT)));
    } catch (IllegalArgumentException e) {
      getUnknownEnumSettings().add(KEY_GEMINI_THINKING_LEVEL);
      return Optional.empty();
    }
  }

  /**
   * Minutes for which automatic reviews on an AI provider pause after it refused a request for its
   * spending limit or credits; 0 disables the pause.
   */
  public int getAiSpendingLimitCooldownMinutes() {
    return Math.max(
        0,
        getInt(KEY_AI_SPENDING_LIMIT_COOLDOWN_MINUTES, DEFAULT_AI_SPENDING_LIMIT_COOLDOWN_MINUTES));
  }

  /**
   * The {@code provider/model} route that an automatic review retries once with when the selected
   * model is unavailable (spending limit, credits, overload); empty, the default, when unset, not a
   * valid route or without a token for its provider.
   */
  public Optional<AiModelRoute> getAiFallbackModelRoute() {
    String value = getString(KEY_AI_FALLBACK_MODEL, DEFAULT_EMPTY_SETTING).trim();
    if (value.isEmpty()) {
      return Optional.empty();
    }
    Optional<AiModelRoute> route = AiModelRoute.parse(value);
    if (route.isEmpty() || !aiProviderConfiguration.hasAiToken(route.get().provider())) {
      log.warn(
          "Ignoring aiFallbackModel `{}`: it must be a provider/model route of a provider with a"
              + " token in aiTokens",
          value);
      return Optional.empty();
    }
    return route;
  }

  public String getMockAiAddress() {
    return getString(KEY_MOCK_AI_ADDRESS, DEFAULT_MOCK_AI_ADDRESS);
  }

  public String getAiAdministratorsGroup() {
    return getString(KEY_AI_ADMINISTRATORS_GROUP).trim();
  }

  public List<String> getSelectiveLogLevelOverride() {
    return splitListIntoItems(
        KEY_SELECTIVE_LOG_LEVEL_OVERRIDE, DEFAULT_SELECTIVE_LOG_LEVEL_OVERRIDE);
  }

  public String getAiReviewApplicableIf() {
    return getString(KEY_AI_REVIEW_APPLICABLE_IF, DEFAULT_EMPTY_SETTING).trim();
  }

  public String getStoreUrl() {
    return getString(KEY_STORE_URL, DEFAULT_EMPTY_SETTING).trim();
  }

  public String getStoreUsername() {
    return getString(KEY_STORE_USERNAME, DEFAULT_EMPTY_SETTING).trim();
  }

  public String getStorePassword() {
    return getString(KEY_STORE_PASSWORD, DEFAULT_EMPTY_SETTING).trim();
  }

  public boolean isDefinedKey(String key) {
    return isDefinedKey(this.getClass(), key);
  }

  public Optional<List<String>> getValidDynamicConfigValues(String key) {
    if (KEY_CODE_CONTEXT_POLICY.equals(key)) {
      return Optional.of(Arrays.stream(CodeContextPolicies.values()).map(Enum::name).toList());
    }
    if (KEY_AGENT_SPECIALIZATION_LEVEL.equals(key)) {
      return Optional.of(Arrays.stream(AgentSpecializationLevel.values()).map(Enum::name).toList());
    }
    if (KEY_TOPIC_REVIEW_SCOPE.equals(key)) {
      return Optional.of(Arrays.stream(TopicReviewScope.values()).map(Enum::name).toList());
    }
    if (KEY_CODE_CONTEXT_SEARCH_SCOPE.equals(key)) {
      return Optional.of(Arrays.stream(CodeContextSearchScope.values()).map(Enum::name).toList());
    }
    return Optional.empty();
  }

  public TreeMap<String, String> dumpConfigMap() {
    return dumpConfigMap(this.getClass());
  }

  private static double parseBudget(String key, String value) {
    if (value == null || value.isBlank()) {
      return DEFAULT_AI_BUDGET_USD;
    }
    try {
      double budget = Double.parseDouble(value.trim());
      return Double.isFinite(budget) && budget > 0 ? budget : DEFAULT_AI_BUDGET_USD;
    } catch (NumberFormatException e) {
      log.warn("Ignoring invalid {} value `{}`: not a number", key, value);
      return DEFAULT_AI_BUDGET_USD;
    }
  }

  private int getIntAllowingProjectZero(String key, int defaultValue) {
    if (projectConfig.getString(key) != null) {
      return projectConfig.getInt(key, defaultValue);
    }
    return globalConfig.getInt(key, defaultValue);
  }
}
