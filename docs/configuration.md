# Configuration

You have the option to establish global settings, or independently configure specific projects. If you choose
independent configuration, the corresponding project settings will override the global parameters.

## Global Configuration

To configure these parameters, you need to modify your Gerrit configuration file (`gerrit.config`). The file format is
as follows:

```
[plugin "reviewai-gerrit-plugin"]
    # Required parameters
    gerritUserName = {gerritUserName}
    aiTokens = OpenAI/{openAiToken}
    ...

    # Optional parameters
    aiProviders = OpenAI
    aiProviders = MoonShot
    aiModels = OpenAI/gpt-5.2
    aiModels = MoonShot/moonshot-v1-8k
    aiModelsDefault = OpenAI/gpt-5.2
    aiPricing = OpenAI/custom-model,input=1.00,cachedInput=0.10,output=5.00
    aiAdministratorsGroup = Administrators
    aiSystemPromptInstructions = {aiSystemPromptInstructions}
    ...
```

### Secure Configuration

It is highly recommended to store sensitive information such as `aiTokens` in the `secure.config` file. Please edit
`$gerrit_site/etc/secure.config` and include the following details:

```
[plugin "reviewai-gerrit-plugin"]
    aiTokens = OpenAI/{openAiToken}
    aiTokens = MoonShot/{moonShotToken}
```

If you wish to encrypt the information within the `secure.config` file, you can refer
to: https://gerrit.googlesource.com/plugins/secure-config

## Project Configuration

To add the following content, please edit the `project.config` file in `refs/meta/config`:

```
[plugin "reviewai-gerrit-plugin"]
    # Optional parameters
    aiProviders = {providerRoute}
    aiModels = {providerModelRoute}
    aiPricing = {providerModelPricing}
    aiSystemPromptInstructions = {aiSystemPromptInstructions}
    ...
```

### AI Review Permission

ReviewAI uses Gerrit's native **AI Review** permission for the specific change. On Gerrit 3.15, grant this permission
to the intended groups on the destination branches through the project's Access settings, or inherit the grant
from a parent project. By default, without an applicable grant, REST requests are rejected and automatic reviews
are skipped.
For event-triggered reviews, the permission is checked for the comment author or patch set uploader.

Gerrit's `GerritBackendFeature__allow_ai_review_for_registered_users` feature flag also applies to ReviewAI through
the native permission backend. Events whose author cannot be resolved and failed permission checks do not start
reviews.

On Gerrit 3.14 (fork) the same native check applies, with Gerrit 3.14's default-allow model for `aiReview`: without
any `aiReview` rule everyone may use it; once an ALLOW rule applies to the branch, only the allowed groups may; DENY
and BLOCK rules are honoured in both cases. In a review group (`topicReviewScope = SUBMITTED_TOGETHER`), a member is
reviewed only when the event user may AI-review that member's change; otherwise it is context only.

In this fork, a user without the permission who addresses ReviewAI explicitly (mentions it, for example with
`/review`, or replies in a ReviewAI comment thread) gets one short reply on the change saying that the permission is
missing; later requests on the same change are only logged. Other events of such users stay silent. The ReviewAI
user's own comments are ignored before the permission check, so they no longer log a denial.

### Secure Configuration

Please ensure **strict control over the access permissions of `refs/meta/config`** if sensitive information such as
`aiTokens` is configured in the `project.config` file within `refs/meta/config`.

## Shared PostgreSQL Storage

By default, ReviewAI stores its persisted state in an H2 database under the plugin data directory. Deployments with
multiple Gerrit primaries can instead configure one shared PostgreSQL database so that each node sees the same plugin
state.

Database settings are global only. Add the connection URL and, when required by the database, the username to
`$gerrit_site/etc/gerrit.config` on every Gerrit node:

```ini
[plugin "reviewai-gerrit-plugin"]
    storeUrl = jdbc:postgresql://db-host:5432/reviewai
    storeUsername = reviewai
```

Store the password in `$gerrit_site/etc/secure.config` rather than `gerrit.config`:

```ini
[plugin "reviewai-gerrit-plugin"]
    storePassword = {databasePassword}
```

A `storeUrl` beginning with `jdbc:postgresql:` selects the PostgreSQL dialect. If `storeUrl` is absent or blank, the
plugin continues to use its local H2 database. Project-level configuration cannot override these settings.

The PostgreSQL JDBC driver is not bundled with the plugin. Download a compatible
[pgJDBC driver](https://jdbc.postgresql.org/download/) JAR and install it in Gerrit's `lib` directory on every Gerrit
node before starting the plugin. For example:

```bash
GERRIT_SITE_PATH=/path/to/gerrit
PGJDBC_JAR=/path/to/postgresql-{version}.jar

install -m 0644 "$PGJDBC_JAR" "$GERRIT_SITE_PATH/lib/"
```

Adding a JAR to `$gerrit_site/lib` requires a full Gerrit restart; reloading only the plugin does not rebuild Gerrit's
runtime classpath. For an installation managed by `gerrit.sh`, restart it with:

```bash
"$GERRIT_SITE_PATH/bin/gerrit.sh" restart
```

The database, user, and privileges must also be provisioned in advance; ReviewAI creates and updates only its own
tables. All Gerrit primaries must use the same connection settings, have the JDBC driver installed, and be able to
reach the database.

Switching `storeUrl` does not copy existing data from H2. It initializes the ReviewAI schema in PostgreSQL and leaves
the local H2 data unchanged. If existing conversations and other persisted plugin state must be retained, migrate the
data during a maintenance window before enabling PostgreSQL on all nodes.

## AI Provider Routes

The plugin supports multiple AI providers through LangChain. The Review Agent exposes each configured provider/model
combination using `/` syntax.

Supported providers are:

- OpenAI
- DeepSeek
- MoonShot
- Gemini
- Anthropic (Claude; fork, see [Anthropic Provider](#anthropic-provider))
- Ollama

Model and token settings are grouped by the provider part of the route. If a provider is configured without explicit
models, the plugin exposes the built-in defaults for that provider.

```
[plugin "reviewai-gerrit-plugin"]
    aiProviders = OpenAI
    aiProviders = DeepSeek
    aiProviders = MoonShot
    aiProviders = Ollama

    aiModels = OpenAI/gpt-5.4
    aiModels = OpenAI/gpt-4.1
    aiModels = DeepSeek/deepseek-v4-flash
    aiModels = MoonShot/moonshot-v1-8k
    aiModels = llama3.2
    aiModelsDefault = OpenAI/gpt-5.4

    aiTokens = OpenAI/{openAiToken}
    aiTokens = DeepSeek/{deepSeekToken}
    aiTokens = MoonShot/{moonShotToken}
```

With this configuration, the Review Agent exposes `OpenAI/gpt-5.4`, `OpenAI/gpt-4.1`,
`DeepSeek/deepseek-v4-flash`, `MoonShot/moonshot-v1-8k`, and `Ollama/llama3.2`.
Ollama does not require an `aiTokens` entry. A bare model can also be configured as `aiModels = llama3.2`. When no
configured token-backed provider identifies the bare model route, the plugin guesses `Ollama/llama3.2`. If a bare model
matches a configured or default model for a token-backed provider that has a token, that provider route is used.

## Anthropic Provider

Fork addition. Claude models run through the official Anthropic Java SDK (`com.anthropic:anthropic-java`, Messages
API), behind the same LangChain4j tool loop as the other providers.

```ini
# secure.config
[plugin "reviewai-gerrit-plugin"]
    aiTokens = Anthropic/{anthropicApiKey}

# gerrit.config
[plugin "reviewai-gerrit-plugin"]
    aiProviders = Anthropic
    aiModels = Anthropic/claude-sonnet-5-6
    aiModelsDefault = Anthropic/claude-sonnet-5-6
    anthropicEffort = high
    anthropicMaxTokens = 32000
    anthropicFallback = true
```

Without `aiModels`, the provider offers `Anthropic/claude-opus-5-6`, `Anthropic/claude-sonnet-5-6` and
`Anthropic/claude-haiku-5-5`. The endpoint is `https://api.anthropic.com`; `aiDomain` replaces it only when it is not
another provider's default endpoint (a proxy URL with or without `/v1`). `aiConnectionTimeout` is the SDK request
timeout and `aiConnectionMaxRetryAttempts` its retry count (the SDK retries 429, 529 and 5xx with backoff).

- `anthropicEffort`: `output_config.effort`, how much Claude thinks: `low`, `medium`, `high`, `xhigh` or `max`. The
  default is `high` (Sonnet 5.5's API default), for Haiku `medium` (its API default; it runs small agents). At `medium`, Sonnet 5.5 answered reviews with no thinking and no tool
  calls: the model decides per request whether to think, and it often skips thinking before a JSON-only answer at
  `low` and `medium`. Thinking itself is adaptive and always on: the plugin never sends `thinking`, `temperature`, `top_p` or `top_k` (the 5.5 models reject
  sampling parameters and thinking budgets). The fresh requests for the final answer after the tool budget use `low`.
- `anthropicMaxTokens`: `max_tokens` of every request, thinking included. The default is `32000`, for Haiku `12000`. An answer that
  reaches it is logged at WARN; a tool call it cut off is dropped.
- `anthropicThinkFirst`: end Claude's system prompt with "Think the problem through before you answer.", Anthropic's
  advice for JSON answers that need working out (at `high` it brings accuracy close to `xhigh`). The default is `true`.
- `anthropicRelevanceThreshold`: replaces `filterCommentsRelevanceThreshold` while Claude runs the review. Claude
  rates its findings lower than Gemini (real issues came back at 0.25-0.5), so the default is `0.4`. A model chosen in
  the Review Agent panel or as `aiModelsDefault` uses it; an agent routed to Claude only through `aiAgentModels` keeps
  the default provider's threshold.
- `anthropicFallback`: server-side refusal fallback (`fallbacks: "default"`, beta header
  `server-side-fallback-2026-07-01`) on Opus 5.x, Sonnet 5.5 and 5.6 and Fable 5.x; Haiku has none. When a safety classifier
  declines a request, the API runs it on the model Anthropic recommends for that category and returns that answer
  (logged at INFO with the serving model). The default is `true`. A refusal that is not retried (or a refusal by the
  fallback model too) is logged at WARN with its category and gives no answer, like an unreadable one.

Requests:

- `tool_choice` is `auto` (or `none`): forced tool use (`any`/`tool`) returns 400 on the 5.5 and 5.6 models.
- Prompt caching: one `cache_control` breakpoint on the system prompt (tools render before it) plus top-level automatic
  caching, so every tool round reads the prefix the previous round wrote. The system prompt and the tool definitions
  are the same bytes in every round. Cache entries live 5 minutes. Only requests that can be continued get the
  breakpoints: requests with tools and later turns of a conversation (a chat with an earlier answer). A single-shot
  request without tools (for example the review-feedback classifier) has none, because a cache write costs 1.25x the
  input price and nothing would read it.
- Structured answers: a request without tools gets the JSON schema as `output_config.format`; with tools the JSON answer
  is read from the text, as for Gemini. An answer without a readable JSON object in the required format (also one whose
  answer object is broken while an object inside it reads) is asked for once more without tools, with the schema as
  `output_config.format`. Forced tool use is not an option: the 5.5 and 5.6 models reject it. An answer of a 5.6 model that never
  matched the schema (`stop_reason: schema_enforcement_failed`) counts as no answer.
- Thinking blocks (and their signatures) are sent back unchanged within a review's tool loop. The thinking blocks of
  earlier turns (before the last user message, for example a stored chat history) are left out, because Claude rejects
  a thinking block once anything before it changed, and the plugin's chat memory drops its oldest messages beyond
  `aiMaxMemoryTokens`.

Errors: a 429 or 529 (overloaded) after the SDK retries says "The AI service is overloaded or temporarily unavailable".
A request refused because the organization's credit balance is too low (400, or a 402 billing error) is logged at ERROR
and the review message says "Claude API credits are used up; the review will run again after the credits refresh or an
admin adds credits".

Pricing: the built-in catalog has the three models (see [Telemetry](telemetry.md#built-in-pricing)). As `aiPricing`
lines, with the 5-minute cache write at 1.25x input and Haiku's price above 100K prompt tokens as the long tier:

```ini
[plugin "reviewai-gerrit-plugin"]
    aiPricing = Anthropic/claude-opus-5-6,input=4,cachedInput=0.20,cacheWrite=5,output=20
    aiPricing = Anthropic/claude-sonnet-5-6,input=2,cachedInput=0.10,cacheWrite=2.50,output=10
    aiPricing = Anthropic/claude-haiku-5-5,input=0.10,cachedInput=0.01,cacheWrite=0.125,output=0.50,longThreshold=100000,longInput=0.50,longCachedInput=0.05,longCacheWrite=0.625,longOutput=2.50
```

A response served by the fallback model is priced at the requested model's rates (the estimate can be off by the
difference). Token counts for the chat memory are estimated locally (cl100k count + 30 %, the newer Claude tokenizer's
overhead); the cost uses the counts the API reports.

## AI Pricing Overrides

`aiPricing` overrides a built-in price or adds pricing for a custom model route used by estimated-cost telemetry. It is
a repeatable setting with one entry per exact provider/model route. All prices are in USD per one million tokens:

```ini
[plugin "reviewai-gerrit-plugin"]
    aiPricing = <Provider>/<model>,input=<price>,output=<price>[,cachedInput=<price>][,cacheWrite=<price>][,longThreshold=<tokens>,longInput=<price>,longCachedInput=<price>,longCacheWrite=<price>,longOutput=<price>]
```

Chiama| Field | Required | Meaning and default |
| --- | --- | --- |
| `input` | Yes | Regular input-token price. |
| `output` | Yes | Output-token price. |
| `cachedInput` | No | Cached-input price; defaults to `input`. |
| `cacheWrite` | No | Cache-write price; defaults to `input`. |
| `longThreshold` | No | Positive input-token boundary above which long-context prices apply. |
| `longInput` | No | Long-context input price; defaults to `input`. |
| `longCachedInput` | No | Long-context cached-input price; defaults to `cachedInput`. |
| `longCacheWrite` | No | Long-context cache-write price; defaults to `longInput`. |
| `longOutput` | No | Long-context output price; defaults to `output`. |

For example, the following entry adds a custom route with cache and long-context pricing:

```ini
[plugin "reviewai-gerrit-plugin"]
    aiModels = OpenAI/custom-model
    aiPricing = OpenAI/custom-model,input=1.00,cachedInput=0.10,cacheWrite=1.25,output=5.00,longThreshold=200000,longInput=2.00,longCachedInput=0.20,longCacheWrite=2.50,longOutput=7.50
```

The route is matched exactly. For example, pricing for `OpenAI/gpt-5.4` is not automatically applied to
`OpenAI/gpt-5.4-2026-06-15`; the snapshot needs its own entry. Prices must be zero or positive. An invalid entry is
ignored and logged, leaving any valid built-in price unchanged.

Entries from `gerrit.config` and a project's `project.config` are combined. If both scopes define the same route, the
project entry is applied last and takes precedence. Ollama and mock routes are excluded from cost tracking. See
[Telemetry](telemetry.md#cost-calculation) for the built-in catalog, calculation rules, and exported cost
metrics.

## AI Budgets

Optional budgets cap the estimated AI cost. They use the same estimate as the cost telemetry, so they only count
provider/model routes with known pricing (built-in or `aiPricing`); Ollama and mock routes cost nothing. All values are
in USD. A budget that is unset or `0` has no limit, which is the default.

```ini
[plugin "reviewai-gerrit-plugin"]
    aiBudgetDailyUsd = 20
    aiBudgetMonthlyUsd = 300
    aiBudgetProjectMonthlyUsd = 50
```

- `aiBudgetDailyUsd`: Global-only budget for the whole site per UTC day. Read only from `gerrit.config`.
- `aiBudgetMonthlyUsd`: Global-only budget for the whole site per UTC calendar month. Read only from `gerrit.config`.
- `aiBudgetProjectMonthlyUsd`: Budget per project and UTC calendar month. It is read with project inheritance, so it
  can be set once on a parent project (for example, `All-Projects` or a shared parent) and overridden by a child
  project. A value in `gerrit.config` is the default for projects that do not set one.

The estimated cost of every AI response is stored in the ReviewAI database (H2 or the shared PostgreSQL storage),
aggregated by UTC day and project, so the spend survives plugin reloads and Gerrit restarts.

When a budget is exhausted:

- Automatic reviews (new patch sets and deferred reviews) are skipped from 100 % of the budget. The plugin logs one
  `INFO` line naming the budget, its configured value and the estimated spend.
- Manual requests (`/review` and other commands addressed to the AI, and Review Agent chat) are still allowed up to
  120 % of the budget. Above that, the AI is not called and a short warning is posted to the change instead.

Budgets are checked before a request starts, so a single large request can take the spend above the budget. The
estimate is not an invoice; see [Telemetry](telemetry.md#cost-calculation). Administrators can read the current spend
from the [usage endpoint](telemetry.md#ai-usage-endpoint).

### Provider Spending Limits (fork)

A provider can refuse requests because the account cannot spend more: Gemini's monthly spending cap or depleted
prepaid credits (HTTP 402, or 429 with "exceeded its monthly spending cap" or "prepayment credits are depleted"), or
used-up Claude credits. Every automatic review would then fail with the same error, so:

- `aiSpendingLimitCooldownMinutes`: after the first such failure, automatic reviews (new patch sets and deferred
  reviews) on that provider pause for this many minutes. The default is `30`; `0` disables the pause. Each skipped
  review logs one `INFO` line with the end of the pause. A request to the provider that succeeds (for example a
  `/review` after an administrator raised the limit) ends the pause early. Requested reviews and chat replies are
  never paused; they report the error. The pause is held in memory, per provider, and a restart clears it.
- A failed automatic review posts its error message once per patch set, whatever the error; later automatic attempts
  on the same patch set only log it. Requested reviews always get the error message.
- `aiFallbackModel`: a `provider/model` route (for example `Anthropic/claude-sonnet-5-6`) whose provider has a token
  in `aiTokens`. Unset by default (no fallback). When an automatic review fails because its model is unavailable (a
  spending limit, used-up credits, or HTTP 429/5xx after the retries), it runs once more with this model, unless the
  fallback's provider is paused too or a budget (see [AI Budgets](#ai-budgets)) stops automatic requests. While the
  selected model's provider is paused, automatic reviews use the fallback model directly instead of being skipped.
  The review message then says "Reviewed with <fallback> because <model> was unavailable (spending limit)" (or
  "overloaded"). Requested reviews and chat replies never fall back. Roles routed with `aiAgentModels` keep their
  model (unless it fails, see below); the comment relevance threshold stays that of the selected model's provider. A fallback that fails too is
  logged, and the review reports the first failure.

## Per-Agent Models

Use `aiAgentModels` in `gerrit.config` or a project's `project.config` to assign a provider/model to a review role:

```ini
[plugin "reviewai-gerrit-plugin"]
    aiModels = OpenAI/<review-model>
    aiModels = Gemini/<security-model>
    aiModels = DeepSeek/<commit-message-model>
    aiModelsDefault = OpenAI/<review-model>
    aiAgentModels = SECURITY=Gemini/<security-model>
    aiAgentModels = COMMIT_MESSAGE=DeepSeek/<commit-message-model>
```

The model names in this example are placeholders. Each assigned route must appear in the effective `aiModels` list;
credentials continue to use `aiTokens`. Unknown roles, malformed routes, and duplicate assignments for a role within
one configuration scope are errors detected before model execution.

Supported roles are `CODE`, `COMMIT_MESSAGE`, `CORRECTNESS`, `TESTABILITY`, `CODE_QUALITY`, `DOCUMENTATION`, `SECURITY`,
`ROUTER`, `FEEDBACK_CLASSIFIER`, `TRIAGE`, `CONSOLIDATION`, `HISTORICAL_REPETITION`, `CONFLICT_RESOLUTION`, and
`VERIFICATION`. `CODE` covers the combined reviewer in `SINGLE_AGENT` mode and the Patch Set reviewer in `SCOPED_AGENTS`
mode. An assignment only affects roles invoked by the selected specialization level. Specialist assignments also apply
when that reviewer reassesses stored concerns or finds new issues; concern ownership remains independent of the model.

Project assignments override global assignments by role, retaining assignments for other roles. To make a role inherit
the request's model instead of a global assignment, configure `aiAgentModels = SECURITY=REQUEST` in the project.
Unassigned roles also inherit the request's selected model, which falls back to `aiModelsDefault`. When the assigned
model fails (an outage, a spending limit) or gives an empty answer, the request's own model answers that role instead (fork), so a small agent
on a cheap provider cannot lose the whole review; this is logged at WARN. Assignments are
captured when the review client is created and applied independently within each parallel invocation and its tool loop.
Token estimators use each provider's fixed estimator model and are cached separately by provider.

In the Development build, Dynamic Configuration accepts assignments as a JSON array:

```text
/configure --aiAgentModels=["SECURITY=Gemini/<configured-model>","COMMIT_MESSAGE=REQUEST"]
```

Replace the model placeholder with a route from `aiModels`. Use `/configure --reset --aiAgentModels` to remove the
change's dynamic assignments and return to the static configuration.

When only small agents (`COMMIT_MESSAGE`, `FEEDBACK_CLASSIFIER`, `ROUTER`) have assignments, the sidebar keeps the full
model menu, because the chosen model still reviews the code (fork). With any other assignment, the menu contains one entry showing the current request model
and the distinct customized models. Assignments using `REQUEST` inherit the current model and add no extra model to
the list. Clearing the assignments restores the normal model choices. Invalid assignments appear as a configuration
error in the menu, keeping the sidebar available to correct the configuration.

Conversational replies and suggestion generation continue using the request's selected model; the router
may use its own assignment and reconstructs its context for each call. Review steps preceding suggestion generation can
use agent assignments. A custom `aiDomain` still applies to every selected provider, so leave it unset when using different
providers' standard endpoints.

## Conditional AI Review Trigger

`aiReviewApplicableIf` delays automatic AI review until a Gerrit submit-requirement expression matches the change.
The expression uses Gerrit's submit-requirement query syntax, so Gerrit evaluates label votes and other change
conditions instead of the plugin implementing its own comparison rules.

If this option is unset or empty, Patch Sets are reviewed immediately as before. The option can be set globally or in
a project's configuration. For example, to wait until CI has voted `Verified+1` or higher:

```ini
[plugin "reviewai-gerrit-plugin"]
    aiReviewApplicableIf = label:Verified>=1
```

Multiple conditions can be combined in one expression. The following waits for both CI verification and a positive
Code-Review vote:

```ini
[plugin "reviewai-gerrit-plugin"]
    aiReviewApplicableIf = label:Verified>=1 AND label:Code-Review>=1
```

Gerrit label expressions can also check maximum and minimum votes, voter identity, and vote counts. For example, this
condition requires the maximum `Verified` vote and rejects a minimum-vote veto:

```ini
[plugin "reviewai-gerrit-plugin"]
    aiReviewApplicableIf = label:Verified=MAX AND -label:Verified=MIN
```

Branch, file, footer, author, and other predicates supported by Gerrit submit requirements can be combined with label
conditions. `is:submittable` cannot be used because Gerrit disallows recursive submit-requirement evaluation. Refer to
the [Gerrit submit-requirement expression documentation](https://gerrit-documentation.storage.googleapis.com/Documentation/3.13.1/config-submit-requirements.html#query_expression_syntax)
for the available operators and escaping rules.

When a Patch Set is created, the plugin evaluates the expression before starting its review. If it does not match, the
Patch Set is skipped. A later label vote causes the expression to be evaluated again; when it becomes applicable, the
plugin starts the deferred review automatically. Each change in a topic review is evaluated independently. Invalid
expressions and evaluation failures are logged and fail closed, so they do not start an AI review.

### Condition Labels and CI Awareness

When `aiReviewApplicableIf` references labels, ReviewAI supplies the current value, possible values, and configured
description of each Condition Label to the review workflow. ReviewAI derives the review scopes a passing vote proves
from the wording of that description and states them in the prompt as a `Covers` entry (compilation, automated tests,
static analysis, security scanning, documentation). A covered scope is conclusive: agents do not report findings there
that rest on missing or inconclusive evidence, such as a search that returned no match or a declaration they could not
see. Direct evidence in the patch — a syntax error, a removed declaration, an incompatible signature — may still be
reported, a label whose votes conflict covers nothing, and a label name alone is never treated as proof for an
unrelated concern.

During a follow-up review, conclusive label evidence can mark a tracked concern as fixed. At specialization level 2,
the feedback classifier can also exclude a specialized agent for the current review, but only when a positive label's
description covers that agent's complete scope. See
[User Feedback Classification](architecture/review-agents.md#user-feedback-classification) for the classification,
agent-selection, and persistence rules.

Currently, deferred reevaluation is driven by label-bearing `comment-added` events. Conditions that become true only
after another event, such as deleting a veto vote or changing WIP, topic, or hashtag state, are applied on the next
Patch Set or label-vote event rather than immediately.

## Multi-Project Review Groups

With `change.submitWholeTopic = true`, Gerrit submits a topic that spans several repositories as one unit, for example
a superproject change that moves gitlinks together with the submodule changes those gitlinks point to. By default each
repository is reviewed on its own, so the AI never sees the other half of such a change. Set
`topicReviewScope = SUBMITTED_TOGETHER` to review the whole group instead:

```ini
[plugin "reviewai-gerrit-plugin"]
    topicReviewScope = SUBMITTED_TOGETHER
    topicPatchSetWaitMs = 10000
```

- The group is the set of open changes that Gerrit's `submitted_together` returns for the triggering change, in any
  project. A group of one change is reviewed as a normal change.
- Automatic and deferred reviews wait `topicPatchSetWaitMs` for the other events of the group, then review it once per
  set of change and Patch Set numbers. A group contained in a larger group of the same batch is dropped. A manual
  review of a topic skips the wait and the deduplication.
- With `aiReviewApplicableIf`, the group is reviewed only when every reviewable member matches the expression of its
  own project. A vote on any member re-evaluates the group.
- Members whose project has no AI review permission, denies it on the branch, or sets `aiReviewPatchSet = false` are
  sent as read-only context and receive no comments or votes.
- Automatic and deferred reviews (fork) also send as read-only context the members whose current Patch Set was
  already reviewed: it carries the `aiReviewedLabel` vote (a vote copied by the label's `copyCondition` counts), or
  another review of it is running. A deferred review whose members were all reviewed does not run, so a condition
  label voted again on the same Patch Sets (for example `Verified` from every CI build of a relation chain) does not
  repeat the review. The change of a new Patch Set event is always reviewed; `/review` always reviews.
- In automatic and deferred reviews (fork), a read-only context member is sent without its diff: its section lists its
  changed files with their added and removed line counts (gitlink updates as their `submodule` line), and the AI can
  read any of them with `get_content` on the prefixed path. A 2-line change in a 25-change group otherwise carried the
  diffs of 24 reviewed changes in every request. A requested review (`/review --topic`, "Review With Related Changes")
  sends every member in full. The "Sent to the AI" line counts the members sent as a file list.
- Paths in the merged patch are prefixed with `reviewai-topic-change-<N>/<project>/`, and the patch starts with a list
  of the members (prefix, change number, project, branch and subject). Replies are published on the member they refer
  to. The ON_DEMAND tools resolve prefixed paths to that member's repository at its current Patch Set.
- Gitlink updates are kept and rendered as `submodule <path>: <old> -> <new>`, followed by
  `(= change <N> in <project>)` when the new commit is the current revision of another member.
- The merged patch is fitted to `patchContextBudgetLines` (when set). When the members it carries in full change more
  lines than `maxReviewLines` (added and removed lines, counted like for a single change), each reviewable member is
  reviewed on its own, the triggering change first, with the member list prepended and the
  other members as context. A member whose review fails does not stop the others. The review message says so.
- Each member section starts with `ReviewAI origin: <prefix>` and `Commit message path: <prefix>COMMIT_MSG`.
  Commit-message replies are published on the member of that path. A reply with a plain `/COMMIT_MSG` goes to the member
  whose commit message it quotes, else to the one whose patch contains the names it mentions (`msp_init()`, `snake_case`
  identifiers), else to the triggering change (logged: "names no member").
- Merge commits are not reviewed (a requested review says why); as members they get a patch header built from the
  commit and their diff against the first parent.

## Optional Parameters

- `aiProviders`: Selects provider routes to expose. The default value is `OpenAI`.
- `aiModels`: Selects model routes by provider. When no models are configured for an exposed provider, the plugin
  exposes built-in defaults.
- `aiModelsDefault`: Selects the default model by provider/model route, such as `OpenAI/gpt-5.4`. This model is used
  for automatic Patch Set reviews and as the initial Review Agent dropdown value when no model has been selected yet.
  If unset or not found in the expanded `aiModels` list, the first available provider/model route is used.
  In this fork automatic reviews (of a new patch set, or deferred until a label is set) always use this model: a
  model chosen in the Review Agent dropdown applies only to chat replies and to reviews requested with `/review` or
  the panel.
- `aiPricing`: Repeatable exact provider/model pricing override used by estimated-cost telemetry. See
  [AI Pricing Overrides](#ai-pricing-overrides).
- `aiAgentModels`: Repeatable `ROLE=provider/model` assignment for review agents. Unassigned roles use the request's
  selected model, falling back to `aiModelsDefault`. See [Per-Agent Models](#per-agent-models).
- `aiBudgetDailyUsd`, `aiBudgetMonthlyUsd`, `aiBudgetProjectMonthlyUsd`: Optional estimated-cost budgets in USD. See
  [AI Budgets](#ai-budgets).
- `aiTokens`: Provides provider tokens. Configure these as `OpenAI/{token}`, `DeepSeek/{token}`,
  `MoonShot/{token}`, and so on. Ollama does not require a token.
- `aiDomain`: Defines the base endpoint for the selected provider. By default, it uses the provider’s standard domain:
  `https://api.openai.com` (OpenAI), `https://generativelanguage.googleapis.com` (Gemini),
  `https://api.deepseek.com` (DeepSeek), `https://api.moonshot.ai` (Moonshot), or `http://localhost:11434` (Ollama).
  Override only when you need a custom endpoint; leaving it unset lets the plugin pick the provider default
  automatically. For the OpenAI provider, endpoints whose hostname is `api.openai.com` use the Responses API.
  Custom hosts use OpenAI-compatible Chat Completions through LangChain, regardless of `aiProviderZdr`.
  This also applies to custom proxies that support the Responses API. Paths such as `/v1` and trailing slashes
  do not affect API selection. Custom hosts use local conversation history and do not call OpenAI Conversations.
- `mockAiAddress`: Configures a custom address for a mock AI server. When set, a `mock-ai` model is added for each
  configured provider route, such as `OpenAI/mock-ai`, `MoonShot/mock-ai`, or `Ollama/mock-ai`. Selecting one of these
  models keeps the same provider and token behavior as the corresponding live model route, but sends AI requests to the
  configured mock server address instead. Because mock models are appended to the regular model list, they can be
  selected through `aiModelsDefault` like any other model.
- `aiSystemPromptInstructions`: You can customize the default instructions ("Act as a PatchSet Reviewer") to your
  preferred prompt.
- `aiReviewTemperature`: Specifies the temperature setting for AI when reviewing a Patch Set, with a default
  setting of 0.2. Higher values like 0.8 will make the output more random, while lower values like 0.2 will make it more
  focused and deterministic. Some model families do not support temperature; for those models, the plugin omits the
  temperature parameter. This includes Gemini 3 and later (fork): they use fixed sampling (temperature, `top_p` and
  `top_k` have had no effect since Gemini 3.6 Flash), and Google announced that upcoming Gemini models reject requests
  that set them, so the plugin never sends a temperature to these models and ignores both temperature keys for them.
  The plugin sends no `thinking_budget`, `top_p` or `top_k` to Gemini either; the only thinking setting it sends is
  `thinking_level`: `geminiThinkingLevel` when set, and LOW on the final-answer request after the tool budget (see
  `aiMaxToolResponseRounds`).
- `aiCommentTemperature`: Specifies the temperature setting for AI when replying to a comment, with a default setting of
  1.0. Not sent to models that do not support temperature (see `aiReviewTemperature`).
- `geminiThinkingLevel` (fork): Gemini `thinking_level` of the review and chat models: `LOW`, `MEDIUM` or `HIGH`
  (case does not matter). Unset, the default, sends none, so each model thinks at its own default level (3.8 Flash at
  medium, Gemini 4 and Helium at high). It applies to Gemini 3 and later, names without a version such as
  `gemini-helium` included, and is ignored for older models. The level is the same on every request of a conversation, tool rounds included, because Gemini's
  implicit cache is keyed on the thinking configuration: a request with another level is billed at the full input
  price. Only the tool-free final-answer retries after the tool budget use `LOW`. Gemini 4 caches only implicitly;
  the plugin creates no explicit caches. An unknown value is reported like other unknown settings and ignored.
- `aiReviewPatchSet`: Set to true by default. When switched to false, it disables the automatic review of Patch Sets as
  they are created or updated. A review requested with `/review` (or the Review Agent panel) still runs (fork).
- `reviewGroupSplitSingleProject` (fork): The default value is false. When true, a review group whose changes are all
  in one project (a relation chain) is reviewed change by change, each with the member list and the other members as
  context, instead of as one merged patch. Groups across projects stay merged. In merged reviews of long chains the
  model reported findings almost only on the first change.
- `reviewGroupSplitMinChangedLines` (fork): The default value is 0. With `reviewGroupSplitSingleProject`, a
  single-project group is split only when its reviewable changes add and remove more lines than this (context lines
  not counted). Smaller chains stay one merged review, which is cheaper: a split chain of 5 changes of 10-18 lines each
  took 23 AI requests, mostly whole-file context.
- `aiReviewWorkInProgress` (fork): The default value is false. When true, automatic and deferred reviews also cover Work
  In Progress changes, so that for example `aiReviewApplicableIf = label:Verified>=1` reviews a change as soon as CI
  verifies it, WIP or not. A review requested with `/review` always runs on WIP changes.
- `aiReviewedLabel` (fork): Empty by default. A label, for example `AI-Review`, that the plugin votes
  `aiReviewedLabelValue` (default 1) on every change a review completed: automatic, deferred and requested reviews,
  including reviews without findings and every member of a review group. Replies in comment threads,
  commit-message-only reviews and failed reviews vote nothing. The label must exist and the AI user must be allowed to
  vote it; when Gerrit refuses the vote, the review is posted without it and a warning is logged. Give the label a
  `copyCondition` (for example `changekind:NO_CHANGE OR changekind:TRIVIAL_REBASE OR changekind:NO_CODE_CHANGE`) so
  that it is kept on trivial rebases and dropped on new code. Deferred and group reviews skip a Patch Set that carries
  the vote (see "Multi-project review groups").
- `aiReviewCommitMessages`: The default value is true. When enabled, this option also verifies if the commit message
  matches with the content of the Change Set.
- `aiReviewApplicableIf`: Gerrit submit-requirement expression that must match before an automatic AI review starts.
  See [Conditional AI Review Trigger](#conditional-ai-review-trigger).
- `storeUrl`: Global-only external JDBC URL. A `jdbc:postgresql:` URL enables shared PostgreSQL storage; when unset,
  ReviewAI uses its local H2 database. See [Shared PostgreSQL Storage](#shared-postgresql-storage).
- `storeUsername`: Global-only username for the external database, if its authentication configuration requires one.
- `storePassword`: Global-only password for the external database, if required. Store it in `secure.config`.
- `aiAdministratorsGroup`: Gerrit group whose members can use administrator-only ReviewAI commands and view
  administrator-only details with the Development build. If this option is not set, or the configured group does not
  exist in Gerrit, the plugin falls back to the Gerrit Administrators group.
- `directive`: Directives are mandatory instructions written in plain English that AI must adhere to during its reviews.
  A directive can be limited to files (fork): `directive = "[*.c, *.h] Conditions must be boolean."` is sent only when
  the patch changes a file that matches one of the globs, so a Python project does not get the rules of the C code. A
  glob without a slash matches the file name in any directory; `[osd/**]` matches a directory.
  You can provide a single directive or multiple directives.

  Example of multiple directive configuration:

```
directive = Be constructive, respectful and concise
directive = End each reply with \"Hope this helps!\"
```

**NOTE**: Double quotes need to be escaped in directives content.

- `commitMessageDirective`: Mandatory rules, like `directive`, that apply only to the review of the commit message.
  They are added to the commit message review requirement of the unified `SINGLE_AGENT` prompt, the `SCOPED_AGENTS`
  commit-message agent and the `SPECIALIZED_AGENTS` `COMMIT_MESSAGE` agent, and are left out of every Patch Set code
  prompt, so rules such as subject length or required trailers are not reported against code. They have no effect when
  `aiReviewCommitMessages` is false. As with `directive`, the values from `gerrit.config` and from the project
  configuration are combined; within the project hierarchy, the nearest project that sets the key replaces the values
  of its parents.

```
commitMessageDirective = "Subject: 'module: summary', at most 72 characters, no trailing period."
commitMessageDirective = "A ticket trailer (for example Bug: 123) is required."
```

- `commitMessageReviewTools` (fork): The default value is true. When false, the `SCOPED_AGENTS` commit-message agent,
  follow-up reviews included, gets no ON_DEMAND tools and no tool instructions, and answers from the commit message
  and the patch in one request. With tools it sometimes read build files and sources for all its rounds (10 rounds,
  680k input tokens on one review group) to judge a message that the patch already explains.
- `commitMessageReviewDirectives` (fork): The default value is true. When false, the `SCOPED_AGENTS` commit-message
  agent does not get the `directive` rules, which are mostly about code; it keeps its built-in rules and
  `commitMessageDirective`. Move directives about commit structure (for example the order of commits in a topic) to
  `commitMessageDirective` before turning this off.

- `enabledFileExtensions`: This limits the reviewed files to the given types. Default file extensions are "py, java, js,
  ts, html, css, cs, cpp, c, h, php, rb, swift, kt, r, jl, go, scala, pl, pm, rs, dart, lua, sh, vb, bat".

  **NOTE**: Extensions without a leading dot (e.g., 'py') are also accepted. Exact file names (e.g., 'Jenkinsfile',
  'Makefile', 'CMakeLists.txt') can also be listed to include extensionless or specific files. Dotfiles (e.g.,
  '.gitignore', '.editorconfig') are supported as well. Use `ALL` to enable every file.
- `disabledFileExtensions`: This excludes the given file types from review. It accepts the same extension, exact file
  name, and dotfile formats as `enabledFileExtensions`. Disabled entries take precedence over enabled entries. The
  default is empty. Use `ALL` to disable every file.
- `generatedFilePattern` (fork): Repeatable. Glob patterns (Java `PathMatcher` syntax, matched against the path from
  the repository root; a leading `**/` also matches at the root) of generated files, such as code generated from a
  model. A changed file that matches is not sent to the AI: the patch keeps its `diff --git` line followed by a
  placeholder saying that it is generated code not for review, with its added and removed line counts. The file takes
  no comments, and a change that changes only generated files (or files outside `enabledFileExtensions`) is skipped
  like one without reviewable files. Review messages count the placeholders in the "Sent to the AI" line. The ON_DEMAND
  tools can still read these files. The default is empty. Generated data tables are dense: in a 25-change review group
  they made up 86 % of the patch and doubled the tokens the line count suggested.

```
generatedFilePattern = **/generated/**
generatedFilePattern = **/*.pb.c
```
- `enabledVoting`: Initially disabled (false). If set to true, allows AI to cast a vote on each reviewed Patch Set by
  assigning a score.
- `convertNeutralReviewScoreToPositive`: Enabled by default (true). When enabled, a neutral final review score (`0`)
  is submitted as `+1` when the permitted voting range allows it. Set it to false to keep neutral reviews at `0`.
- `filterCommentsRelevanceThreshold`: Any review comment assigned a relevance score by AI below this threshold will not
  be shown. The default threshold is set at 0.6.
- `aiRelevanceRules`: This option allows customization of the rules AI uses to determine the relevance of a task.
- `aiProjectInstructionsInReviews`: Disabled by default (false). The file `.gerrit/ai-instructions.md` at the tip of
  the target branch is always added to the prompts that answer comments and requests. When this option is enabled, it
  is also added, as a separate "Project Instructions" section, to every prompt that reviews a Patch Set: the unified
  review, the scoped and specialized agents, concern review and the new-issue finder. Suggest prompts are unchanged.
  Because the file is read from the target branch, a change that edits it is reviewed with the previous version.
- `selectiveLogLevelOverride`: This setting allows for overriding the log level of specific messages, ensuring they are
  logged even if their level is above the current setting. This is useful for debugging without the need to set the
  overall log level to DEBUG, which could result in excessive DEBUG messages from sources like gerrit and other plugins.
  Some usage examples can be found at [Selective Production Logging](development.md#selective-production-logging) section.
- `aiFullFileReview`: Enabled by default. Activating this option sends both unchanged lines and changes to AI for
  review, offering additional context information. Deactivating it (set to false) results in only the changed lines
  being submitted for review.
- `maxReviewLines`: The default value is 1000. This sets a limit on the number of changed lines a review may
  cover — the lines a change adds or removes, counted across the whole change. Diff headers, hunk headers and
  unchanged context lines are not counted, so a change spanning many files is measured by what it changes rather
  than by how many files it touches. On a re-review of a change, the limit applies to the changes since the last
  review, since that is what the review reads.
- `patchContextLines`: The default value is 3. This sets how many unchanged context lines are included around each
  changed hunk in the patch passed to AI. Set it to 0 to include only changed lines.
- `patchFullFileMaxBytes` (fork): The default value is 0 (off). Changed text files up to this size (bytes of the new
  version) are included in the patch with their whole content as context, so the model does not have to fetch them
  with `get_content`; larger files keep `patchContextLines`. The `get_content` tool description says so, and a
  `get_content` call for such a file returns a note pointing to the patch. The context lines do not count towards
  `maxReviewLines`, which counts changed lines only; `patchContextBudgetLines` bounds them. (`aiFullFileReview` only affects the Gerrit diff used to place comments, not the patch sent to
  the model.) Whole files are for the code reviewer: the `SCOPED_AGENTS` commit-message agent and its follow-up stages
  get the hunks with `patchContextLines` of context, since a commit message is judged from what changed (it got up to
  140k input tokens per request with whole files).
- `patchContextBudgetLines` (fork): The default value is 0 (off). Line budget of the patch sent to the AI. When the patch
  (with whole files from `patchFullFileMaxBytes`) is longer, files get less context around their hunks, file by file,
  the file that saves the most lines first: 25 lines, then 10, then `patchContextLines`, until the patch fits.
  Changed lines are never dropped. The patch then starts with a note listing the shortened files, `get_content`
  returns them. (`maxReviewLines` counts changed lines, which fitting never drops.) The same budget applies to the incremental patch of a
  follow-up review. Every review message ends with what was sent, for example
  `Sent to the AI: the merged patch of 3 changes, 14 changed files in 2728 patch lines (about 22k tokens); changed
  files up to 64 KB with their whole content, and to fit the budget of 3000 lines (patchContextBudgetLines) 4 files
  with 25 lines of context.`
- `codeContextPolicy`: Defines the code context policy used when AI needs repository context outside the formatted
  patch. The default value is `ON_DEMAND`.
  The currently supported policies are:
    - **ON_DEMAND**: Lets the model request repository context during review through tool calls for listing the file
      tree (`tree`), searching references (`grep`), and reading file content (`get_content`). What `tree` and `grep`
      cover is set by `codeContextSearchScope` (the files changed by the Patch Set, or the whole repository at that
      Patch Set), and the tool descriptions tell the model which scope applies, so a miss in the changed files is not
      read as "not declared anywhere". Searches honor `enabledFileExtensions` and `disabledFileExtensions`, and
      oversized `grep` results are truncated with an explicit notice. Every lookup consumes a tool-response round, so
      leave room in `aiMaxToolResponseRounds`.
    - **NONE**: Does not expose repository context tools. Reviews and interactions rely on the formatted patch and
      Gerrit discussion history only.
- `codeContextProject`: Repeatable. Additional repositories that the ON_DEMAND tools can read, as
  `<project>[:<ref>]`. The ref defaults to `refs/heads/master`; a bare branch name is expanded to `refs/heads/<branch>`.
  Each project is resolved once per review to the commit its ref points to and exposed read-only under the path prefix
  `reviewai-context/<project>/`: `tree` lists it (at most 2000 entries), `get_content` reads text files up to 512 KiB,
  and `grep` searches it when its `path` argument points into it (at most 5000 files and 200 matches). Binary files,
  Git LFS pointers, submodules and larger files are skipped. A project is exposed only when the Gerrit AI user can read
  the ref; other entries are skipped with a warning in the log. The files are marked as not part of the change, and the
  AI is told never to comment on them. Use it for shared headers, coding standards or specifications that reviews
  should be able to consult. Values from `gerrit.config` and from the project configuration are combined; within the
  project hierarchy, the nearest project that sets the key replaces the values of its parents. Has no effect with
  `codeContextPolicy = NONE`.

```
codeContextProject = shared/coding-standards
codeContextProject = platform/headers:release-2.0
```
- `aiMaxConcurrentRequests`: Maximum number of concurrent requests sent to AI models across review workflows. The
  default value is `0`, which means unlimited. See
  [AI Request Coordination](architecture/request-coordination.md#concurrency-boundaries) for the distinction between
  model-request concurrency and durable request execution.
- `aiMaxMemoryTokens`: Maximum number of tokens retained in LangChain memory per Change, Patch Set, and review scope.
  The default value is 16K. The window also holds the prompt of the current request: a prompt larger than this value
  is evicted, and the provider receives an empty request (Gemini: `contents is not specified`). With
  `aiFullFileReview` and `maxReviewLines` in the thousands, set it well above the prompt size (for example `200000`);
  it limits the window, not the spend.
- `aiMaxToolResponseRounds`: Maximum number of tool-response continuation rounds allowed for one AI review request.
  This applies when ON_DEMAND code context tools are enabled and defaults to 3. Each round resends the whole
  conversation. In this fork every tool result ends with the number of rounds left, and tool calls requested after the
  last round are rejected with a request for the final answer (at most two more requests), so an exhausted budget still
  produces a review. The last round and the rejection keep the review model and `toolChoice=AUTO`: on Gemini a request
  with `toolChoice=NONE` or another thinking level never hits the implicit cache, so it is billed at the full input
  price for the whole conversation, and Gemini 3 calls tools under `NONE` anyway.
- `aiFinalAnswerMaxOutputTokens` (fork): Output token limit of the requests that ask for the final answer once the tool
  budget is used up: the request after the last tool round, the rejection round and the tool-free retries. The
  default is `0` (no limit). Other requests keep the provider's default. Without it, a model that wrote out
  its reasoning before the JSON answer produced 18k and 31k output tokens in one request. An answer cut at the limit
  without a complete JSON object is asked for again (once more, without tools and with the same limit), like an answer
  without a readable JSON object. On Gemini and Anthropic the limit includes the thinking tokens, and Gemini 3 final
  answers often think for 20-40k tokens, so measure before setting a low limit.
- `codeContextSearchScope` (fork): What the ON_DEMAND `grep` and `tree` tools cover. `CHANGED_FILES`, the default,
  covers only the files changed by the patch set (and the `codeContextProject` repositories), as upstream.
  `REPOSITORY` covers every file of the repository at the patch set: `grep` returns at most 30 matches, 3 per file,
  with lines cut at 160 characters, searches at most 5000 files, skips binary, LFS, excluded file types and files above
  512 KiB, and reports how many matches it left out; `tree` is no longer limited to the changed files. The tool
  descriptions tell the model which scope applies. `get_content` can read any file in both scopes; binary files are
  reported without content and text is cut at 64 KiB. Within one request, a `get_content` or `grep` on a file that
  `get_content` already returned whole is answered with a pointer to that earlier result instead of a new one.
  A `grep` call may pass upstream's `scope` argument (`change` or `project`) to override this setting for that call;
  the fork's tool description does not advertise it, so the model normally uses the configured scope.
- Tool arguments (fork): `grep` takes several `strings` (at most 10) in one call, each with its own result section, and
  `context` lines around the matches (0 to 10). `get_content` takes several `files`, each with an optional
  `start_line`/`end_line`, and returns numbered lines. Without a range, a file of up to 300 lines is returned whole; of a
  longer one the model gets the first 60 lines and an index of its definitions with line numbers. Whole files were
  about three quarters of all the tool output before. The older arguments `string` and `file_path` still work.
- `aiReviewUsageInMessage` (fork): When `true`, the review message ends with one line listing the models, the number of
  AI requests, the input and output tokens (thinking included) and the estimated cost of that review. A review group
  reports it once. The default value is `false`.
- `topicPatchSetWaitMs`: Time, in milliseconds, to wait when handling a Patch Set event for a change with a topic. This
  gives the plugin time to group related Patch Sets from the same topic and run an overall AI review. The default value
  is `3000` milliseconds.
- `topicReviewScope`: How changes of a topic are grouped for one review. `PROJECT_BRANCH`, the default, groups
  changes of the same project, branch and topic. `SUBMITTED_TOGETHER` reviews the set of changes that Gerrit submits
  together with the triggering change, across projects. See [Multi-Project Review Groups](#multi-project-review-groups).

### Optional Parameters Specific to Review Processing

- `multiAgentMode` (deprecated): This option allows for dividing the Patch Set review between two specialized agents:
  one focused to the Patch's code and another to the commit message. When this option is set to false (default value),
  the Patch Set review is unified into one single request processed by one agent instructed for both tasks.

- `agentSpecializationLevel`: Controls how review work is assigned to AI agents. This option overrides the deprecated
  `multiAgentMode` setting. Supported values are:
    * `SINGLE_AGENT`: Uses one agent to review both Patch Set code changes and the commit message. This is the default
      value and is equivalent to `multiAgentMode=false`.
    * `SCOPED_AGENTS`: Splits the review between dedicated Patch Set and Commit-Message agents. This is equivalent to
      `multiAgentMode=true`.
    * `SPECIALIZED_AGENTS`: Uses dedicated Patch Set review agents for correctness, testability, code quality,
      documentation, and security, based on prompts and workflow patterns imported from the Sashiko project
      (https://github.com/sashiko-dev/sashiko).

      When SPECIALIZED_AGENTS is selected, the Sashiko prompts override custom prompts, including those set through
      `aiRelevanceRules`, `aiSystemPromptInstructions`, `ai-instructions.md`, and prompts imported from Gerrit.

  See [Review Agent Architecture](architecture/review-agents.md) for the execution flow at each level, the concern
  lifecycle, and the differences between initial and subsequent reviews.

**NOTE**: Enabling these features may send multiple AI requests for a single review, which might increase AI API usage
costs.

### Optional Parameters Specific to OpenAI Provider

- `aiProviderZdr`: Enables Zero Data Retention (ZDR) mode for the OpenAI provider at `api.openai.com`. When set to
  `true`, the plugin uses the Responses API with `store: false`, keeps conversation state in local plugin memory,
  and replays encrypted reasoning items between tool-call rounds. OpenAI Conversations are not used.
  This applies to every OpenAI model.
  Custom OpenAI hosts always use Chat Completions, with conversation history kept locally.
  The default value is `false`.

### Optional Parameters Specific to Ollama

- `ollamaDomain`: Defines the Ollama server endpoint. The default value is `http://localhost:11434`.
- `ollamaContextWindow`: Sets Ollama `num_ctx`, the model context window size. The default value is 16K.
- `ollamaResponseLength`: Sets Ollama `num_predict`, the maximum generated response length. The default value is `-1`.
- `ollamaThink`: Sets Ollama `think`, enabling thinking mode for supported models. The default value is `false`.

### Advanced Connection Parameters

These parameters should only be modified by advanced users:

- `aiConnectionTimeout`: Timeout in seconds of one AI request, for every provider, with a default of 180 seconds. A
  request that times out is retried once; when the retry times out too, the review message says "The AI did not
  answer in time" (fork; it used to say "Unable to connect to AI server"). Thinking models answering a large review
  group can take more than two minutes for one request.
- `aiConnectionMaxRetryAttempts`: Determines the maximum number of retry attempts, defaulting to 2.
- `aiUploadedChunkSizeMb`: Sets the maximum size, in MB, of repository-content chunks built by the plugin when it needs
  to serialize repository files. The default value is 5 MB.
