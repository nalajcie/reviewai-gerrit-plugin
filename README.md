# AI Code Review Gerrit Plugin

> **This is a fork** of [amarula/reviewai-gerrit-plugin](https://github.com/amarula/reviewai-gerrit-plugin),
> maintained by Phoenix Systems for its Gerrit. Branch `phoesys/main` is upstream `main` plus the changes below.
> Bug fixes go upstream as pull requests; the features are kept here. Every addition is off by default, so with no
> new settings the plugin behaves like upstream.

## Fork additions

| Setting | What it adds |
|---|---|
| `commitMessageDirective` | Mandatory rules that apply only to the commit-message review, so code reviewers don't report them against code. |
| `aiProjectInstructionsInReviews` | Adds the target branch's `.gerrit/ai-instructions.md` to patch-set reviews, not only to chat replies. |
| `topicReviewScope = SUBMITTED_TOGETHER` | Reviews everything Gerrit submits together (a topic across repositories, e.g. a superproject gitlink bump and its submodule changes) as one review, with per-repository path prefixes and readable submodule updates. See [Multi-Project Review Groups](docs/configuration.md#multi-project-review-groups). |
| `codeContextProject` | Read-only extra repositories (coding standards, shared headers, specifications) that the ON_DEMAND tools can browse under `reviewai-context/<project>/`. |
| `aiBudgetDailyUsd`, `aiBudgetMonthlyUsd`, `aiBudgetProjectMonthlyUsd` | Budgets on the estimated cost: automatic reviews stop at 100 %, manual requests at 120 %. Admin endpoint `ai-usage` reports the spend. See [AI Budgets](docs/configuration.md#ai-budgets). |
| telemetry | A `project` field on review-run and cost metrics, plus `ai_request/project_count`. See [telemetry](docs/telemetry.md). |
| `generatedFilePattern` | Generated files (globs) reach the AI only as a placeholder: "generated code, not for review" with their line counts, no content and no comments; a change of only generated files is skipped. In one review group, generated model tables were 86 % of the patch. |
| `codeContextSearchScope = REPOSITORY` | ON_DEMAND `grep` and `tree` cover the whole repository at the patch set instead of only the changed files, with bounded results; the tool descriptions state the scope. See [codeContextSearchScope](docs/configuration.md#optional-parameters). |
| `commitMessageReviewDirectives = false` | The commit-message agent gets only its own rules (`commitMessageDirective`), not the code `directive`s. It also always gets the hunks with `patchContextLines` of context instead of the whole files of `patchFullFileMaxBytes`. |
| `commitMessageReviewTools = false` | The commit-message agent answers in one request, without tools; with them it could spend all its tool rounds reading sources. |
| `directive = "[*.c, *.h] ..."` | File-scoped directives: a rule that starts with globs in brackets is sent only when the patch changes a matching file. |
| Grouped tools | `grep` takes several strings and context lines, `get_content` several files with line ranges and an index of definitions for long files, so the model needs fewer rounds and reads less. |
| `aiAgentModels` fallback | When the model assigned to an agent role fails or answers nothing, the review's own model answers for that role. If the commit-message agent still has no answer, the code review is published without it. |
| Feedback classifier | Not called without comments, unless the specialized agents are on: with a label in `aiReviewApplicableIf` every review sent one such request for nothing. |
| Repeated tool calls | A `get_content` or `grep` on a file that `get_content` already returned whole gets a pointer to that result: the model ran 9 searches in a file it already had. |
| `patchFullFileMaxBytes` | Changed text files up to this size go into the patch with their whole content, instead of `patchContextLines` around each hunk; `get_content` for them points back to the patch. Off by default. The model otherwise saw 3 lines around each hunk and spent its tool rounds fetching the changed files. |
| `patchContextBudgetLines` | Context gating: a line budget for the patch sent to the AI. Above it, the file whose shortening saves the most lines gets 25, then 10, then `patchContextLines` lines of context (whole files stay whole while the patch fits); changed lines are never dropped. The patch lists the shortened files and `get_content` returns them. `maxReviewLines` counts changed lines (upstream 4.2.2), so the budget, not `maxReviewLines`, bounds the context sent. Every review message and the Review Agent panel say what was sent ("Sent to the AI: the merged patch of 4 changes, 7 changed files in 1447 patch lines (about 8.7k tokens); …"). Off by default. On 50 real review groups a 3000-line budget cut the patch lines by 40 % (groups over 5000 lines: 12 → 5). See [patchContextBudgetLines](docs/configuration.md#optional-parameters). |
| `aiReviewedLabel`, `aiReviewedLabelValue` | Votes a label (e.g. `AI-Review+1`) on every change a review completed, every member of a review group included; with a `copyCondition` limited to trivial rebases it shows which patch sets the AI has not seen. A refused vote does not lose the review. Deferred and group reviews skip patch sets that carry the vote, so CI voting `Verified` again does not repeat a review. |
| context-only group members | Automatic reviews send a review group member that is only context (already reviewed, or in a project without review) as a list of its changed files with line counts instead of its diff; `get_content` still reads them. `/review --topic` sends them in full. |
| `reviewGroupSplitSingleProject` | Reviews a review group that lies in one project (a relation chain) change by change instead of as one merged patch; cross-project groups stay merged, and with `reviewGroupSplitMinChangedLines` only chains with more changed lines than that are split. Merged reviews of an 8-change chain reported findings only on its first change. Merged reviews now also ask the model to review every member with the same care. |
| `aiReviewWorkInProgress` | Automatic and deferred reviews also cover Work In Progress changes (the plugin skips them in code, so dropping `-is:wip` from `aiReviewApplicableIf` alone does nothing). |
| `aiReviewUsageInMessage` | Ends the review message with the review's models, number of AI requests, input/output tokens and estimated cost. |
| tool budget | Every tool result tells the model how many tool rounds are left; calls past `aiMaxToolResponseRounds` are rejected with a request for the final answer. If that brings more tool calls or an empty reply, the model is asked again (twice at most) in a fresh request without tools that carries the tool results as text. The last round and the rejection round keep the review model, its tools and `toolChoice=AUTO`, so Gemini's implicit cache still applies (`NONE` or another thinking level always missed it); only the tool-free retries use `thinking_level=LOW` on Gemini 3. These final-answer requests are limited to `aiFinalAnswerMaxOutputTokens` output tokens when set (off by default); an answer cut before its JSON object is complete is asked for again. |
| Review Agent action | "Review With Related Changes" runs `/review --topic`; its hover text shows the `maxReviewLines` limit. |
| `/help` | Lists only the commands the user can run in this build and role. |
| Review Agent chat | Waits up to 10 minutes for an answer (was 2). An answer that is still running when the panel stops waiting is filled in when the conversation is opened again. Notes from the running review (what is sent to the AI, a group reviewed change by change) are shown at once and add up; a review dropped for a newer patch set says so. When the answer is in, the change view reloads (Gerrit's `reload` event), so new comments and votes show without a page reload. |
| review without comments | Says what was reviewed and on which patch set ("ReviewAI reviewed the code and the commit message of patch set 11 and found no new issues."), instead of "No update to show for this Change Set", so nobody requests the same review again. A review whose only comments are on the commit message also says the code had no new issues; "Review With Related Changes" on a change without related changes says only it was reviewed. |
| group review over `maxReviewLines` | A review group whose members change more lines than `maxReviewLines` is reviewed change by change (each with the others as context), and the review messages say so; a failing member does not stop the others. |
| requested reviews | `/review` runs also where `aiReviewPatchSet = false` and on WIP changes; when it cannot run (disabled author, merge commit) it posts why instead of "No update to show". |
| `aiTokens = Anthropic/…`, `anthropicEffort`, `anthropicMaxTokens`, `anthropicFallback` | An Anthropic (Claude) provider on the official Anthropic Java SDK: Claude Opus 5.5, Sonnet 5.5 and Haiku 5.5 with effort instead of temperature, `tool_choice` auto, prompt caching (system breakpoint + automatic), thinking blocks passed back in the tool loop, server-side refusal fallback, cache-read/cache-write cost tracking and a distinct message when the credits are used up. See [Anthropic Provider](docs/configuration.md#anthropic-provider). |
| `geminiThinkingLevel`, Gemini 4, Helium | `geminiThinkingLevel = LOW/MEDIUM/HIGH` sets Gemini's `thinking_level` on every request of the review and chat models (Gemini 3 and later; unset keeps the model's default), so the implicit cache, keyed on the thinking configuration, keeps hitting within a conversation. Gemini 4 Hydrogen and Neon are in the default model list and the price catalog, and get the Gemini 3 treatment (no temperature, thought signatures kept, `thinking_level` on the final-answer requests) by major version instead of by the `gemini-3` prefix. See [geminiThinkingLevel](docs/configuration.md#optional-parameters). |
| `aiSpendingLimitCooldownMinutes` | After a provider refuses a request for its spending limit or credits (Gemini spending cap, depleted prepaid credits, HTTP 402, used-up Claude credits), automatic reviews on it pause for 30 minutes (logged at INFO) instead of failing on every patch set; a successful request ends the pause. A failed automatic review posts its error once per patch set. See [Provider Spending Limits](docs/configuration.md#provider-spending-limits-fork). |
| `aiFallbackModel` | An automatic review whose model is unavailable (spending limit, credits, 429/5xx after the retries) runs once more with this `provider/model`, within the budgets, and its message names the model that reviewed. While the selected provider is paused after a spending limit, automatic reviews use the fallback directly. Off by default. See [Provider Spending Limits](docs/configuration.md#provider-spending-limits-fork). |
| Maven dev build | `mvn -Pdev package` builds the development variant (`DevModule`: `/show`, `/directives`, `/configure`, `--debug`). |

Bug fixes also in this fork, submitted upstream:

- With `codeContextPolicy=NONE`, commit-message reviews dropped the first `directive` (merged upstream).
- In `SPECIALIZED_AGENTS` mode, `directive` values didn't reach the reviewing agents.

Fixes kept in this fork for now (fork-specific code paths or not yet proposed upstream):

- An answer with a second JSON object or text after it is read from its first value; an unreadable answer of the
  concern review keeps the earlier concerns unchanged for that run instead of failing the review. In a review group
  reviewed member by member, one member's error message was also published on the next member.
- Gemini 3 and later get no `temperature` (`aiReviewTemperature`, `aiCommentTemperature` are ignored for them): their
  sampling is fixed, and Google announced that upcoming models reject requests that set `temperature`, `top_p`, `top_k`
  or `thinking_budget`. The plugin sends none of these; the only thinking setting is `thinking_level`.
- Gemini 3: tool rounds failed with "Function call is missing a thought_signature"; the Gemini client now keeps and
  resends thought signatures (`returnThinking`, `sendThinking`).
- Gemini 3 thinking tokens are billed as output but were not in the cost estimate (LangChain4j reports them only in the
  total). The estimate now bills `total - input` as output, and each priced response is logged with its token usage.
- Commit-message comments ended up at patch-set level: `/COMMIT_MSG` is now anchored in reviews (not only in suggest
  mode), replies of the commit-message agent are pinned to the commit message (in a merged review group to the member
  whose commit message they quote, else whose patch contains the names they mention; each member section of the
  merged patch names its `Commit message path:`), `COMMIT_MSG` without the slash is accepted, and a comment is anchored to the lines
  it quotes (e.g. the subject) instead of the whole message; suggested edits still cover the whole message.
- `get_content` returned binary files as text (a 500 KB flash loader added 155k tokens to every later request) and did
  not limit size; binary and LFS files are now reported without content and text is cut at 64 KB.
- A review stage answered `{}` (no `replies`) and merging it with the commit-message replies threw a
  NullPointerException; `{}` after tool rounds is now also asked again like an empty reply.
- Group reviews used the comments of the last group member for the reviewed change ("Pending review feedback comment is
  missing from Gerrit" on `/review --topic`).
- Merge commits failed the review: Gerrit refuses their `git format-patch` ("Revision has more than 1 parent"). Merges
  are not reviewed now, and a merge in a review group gets a patch header built from the commit.
- Empty `grep`/`tree` results now say that they only cover the changed files, instead of `CONTEXT NOT PROVIDED`, which
  made the model retry the same search.
- Replies to threads of an older patch set were posted on the current one with the old file path; when the file was
  gone, Gerrit refused the whole review ("file X not found in revision") and none of the replies appeared. Replies now go
  to the patch set of the comment they answer, and any other comment on a file the revision lacks is posted at
  patch-set level, naming the file and line.
- The commit-message agent sometimes reported code problems, which were pinned to `/COMMIT_MSG` and repeated the code
  agent's comments. Its prompt now leaves the code to the code reviewer, and a reply on a code file that neither talks
  about the commit message nor quotes it is dropped.
- Gemini's implicitly cached input tokens (`cachedContentTokenCount`, billed at the `cachedInput` price) are dropped by
  LangChain4j 1.13, so every input token was estimated at full price. The Gemini HTTP client now reads them, and the
  `AI usage for …` log line shows `cached=`.
- `codeContextProject` repositories with at most 40 files are listed with their file sizes in the prompt, so the model
  no longer spends a `tree` round to find out what they contain.
- The code agent's patch kept commit-message trailers after the `Change-Id` (`(cherry picked from commit …)`,
  `Signed-off-by`), and it then reported that the commit message "only contains the cherry-pick reference" or was empty.
  Every commit message is now cut through its `---` line (in a merged review group, each member's), and the code agent
  is told that another agent reviews the commit message.
- Gerrit's own UI prompts (the commit-message agent's role, and the code agent's when `aiSystemPromptInstructions` is
  not set) were downloaded from gerrit.googlesource.com on every review; a failed download (HTTP 503) logged a warning
  each time. They now come from a copy of Gerrit's `prompts.ts` bundled with the plugin; the
  `reviewai.gerritUiPromptUrl` system property still downloads them, falling back to the bundled copy.
- An invalid concern summary of the review-feedback classifier (or a dismissal without a rationale) failed the whole
  review; it is now ignored with a warning. A Gemini answer without candidates (blocked prompt, `promptFeedback` only)
  threw a NullPointerException; it is now an empty answer, which is asked again once.
- A user without the AI Review permission who asked ReviewAI something (a mention, `/review`, a reply in its thread)
  got no answer at all; the denial was only logged. They now get one short reply per change saying the permission is
  missing. The plugin's own comments no longer go through the permission check (one INFO line per bot comment).
- A model chosen in the Review Agent chat (for example a Pro model for one question) stayed the model of every later
  automatic review of the change. Automatic and deferred reviews now use `aiModelsDefault`; chat replies and requested
  reviews keep the chosen model.
- Every failed review said "Unable to connect to AI server", also when the plugin itself failed (an
  IllegalStateException or a NullPointerException while handling the answer). Such errors now say that the review
  failed because of an internal error of the plugin, and that the details are in the Gerrit log.
- Reviews spent one tool round per lookup (each round resends the whole conversation). The review prompt now asks for
  every lookup of a round as several tool calls in one reply, and the tool budget note follows only the last result of
  a round. Gemini parallel calls are sent back in the documented shape: LangChain4j 1.13 put each function response in
  its own user turn and joined the thought signatures of all calls into the first one; the Gemini HTTP client now sends
  the responses of one round in one turn and each call with its own signature.
- An answer whose JSON held Markdown escapes such as `\*` or `\_` (invalid JSON escapes) was repaired by keeping the
  backslash, so comments showed `\*` and a code snippet like `uint32_t \*flag` no longer matched the code. The
  backslash before punctuation is now dropped; before a letter (`\d`, `C:\Users`) it is still kept.
- Claude: every request carried prompt-cache breakpoints, also single-shot requests without tools that nothing reads
  again (a cache write costs 1.25x the input price). Only requests with tools and later turns of a conversation are
  cached now.
- A final answer whose JSON object was broken (an unescaped quote in its first reply) still counted as JSON because a
  later reply object read on its own, so it was not asked for again and the review failed with "Unterminated object".
  An answer that names the format's first required key (`replies`, `concerns`, ...) but has no readable object with it
  is now asked for once more without tools and with the response format (Claude: `output_config.format`).

Build (Maven, production variant; add `-Pdev` for the development variant):

```bash
docker run --rm -u $(id -u):$(id -g) -e MAVEN_CONFIG=/var/maven/.m2 -v $HOME/.m2:/var/maven/.m2 \
  -v "$PWD":/src -w /src maven:3.9.9-eclipse-temurin-21 \
  mvn -B -Duser.home=/var/maven -Dmaven.repo.local=/var/maven/.m2/repository -DGerrit-ApiVersion=3.14.2 clean package
```

---

## Features

This plugin adds ReviewAI support to Gerrit through the Review Agent sidebar, giving users a standard chatbot interface
inside the Gerrit change page. From the sidebar, users can ask questions about the Change, select the AI model, and keep
conversation history tied to the review.

ReviewAI can also review Patch Sets automatically, posting feedback as Gerrit comments and, optionally, a vote. Users
can continue the discussion in Gerrit comments by mentioning `@{gerritUserName}` or `@{gerritEmailAddress}`
(provided that `gerritEmailAddress` is in the form `gerritUserName@<any_email_domain>`), trigger reviews with
`/review`, and view command help with `/help` or `/help <command>`.

## Commercial Support

For commercial support, please contact Amarula Solutions at https://www.amarulasolutions.com/quotation/

## Getting Started

### Build

Bazel builds use the API and Java toolchain configured by the Gerrit source checkout. Use a checkout matching the
Gerrit version you plan to deploy to, such as Gerrit 3.14.2 with Java 21 or Gerrit 3.15.0-rc1 with Java 25.
With the plugin under `plugins/reviewai-gerrit-plugin` in that checkout, link its Bazel dependencies, update the module
lockfile, and build the production plugin:

```bash
cd /path/to/gerrit/plugins
rm external_plugin_deps.MODULE.bazel
ln -s reviewai-gerrit-plugin/external_plugin_deps.MODULE.bazel external_plugin_deps.MODULE.bazel

cd ..
bazelisk mod deps --lockfile_mode=update
bazelisk build //plugins/reviewai-gerrit-plugin:reviewai-gerrit-plugin
```

Run Bazel builds and tests from the Gerrit checkout root, so they use Gerrit's workspace and toolchain
settings. To target another Gerrit version, use a checkout of that version.

The generated JAR is available under Gerrit's `bazel-bin/plugins/reviewai-gerrit-plugin/` directory. See
[Development and Debugging](docs/development.md) for the development build and test commands.

### Install

Upload `reviewai-gerrit-plugin.jar` to the `$gerrit_site/plugins` directory.

### Minimal Configuration

Create an AI user in Gerrit, then add the following settings to `$gerrit_site/etc/gerrit.config`:

```ini
[plugin "reviewai-gerrit-plugin"]
    gerritUserName = {gerritUserName}
    aiTokens = OpenAI/{openAiToken}
```

`aiProviders` and `aiModels` are optional. If omitted, the plugin exposes the default OpenAI model routes. Sensitive
values such as `aiTokens` should be stored in `$gerrit_site/etc/secure.config`. See
[Configuration](docs/configuration.md) for provider routes, project-level settings, and the complete parameter
reference.

### Verify

After restarting Gerrit, confirm that its logs contain an entry similar to:

```text
INFO com.google.gerrit.server.plugins.PluginLoader : Loaded plugin reviewai-gerrit-plugin, version ...
```

The Gerrit plugin page should also show `reviewai-gerrit-plugin` as enabled.

## Usage Examples

### Review Agent Sidebar

The Review Agent is available from the Gerrit change page sidebar. It provides quick actions for full reviews, as well
as scoped Patch Set and Commit Message reviews.

<kbd><img src="images/reviewai-sidebar.png?raw=true" alt="Review Agent sidebar"></kbd>

### Code Context

On Gerrit 3.15, choose **Add Context → Changed file** in the change-page chat sidebar to open a
floating picker. Select one file and click **Attach file**, then send a chat message to include
that file's whole contents as additional context. The native removable context chip shows its
pinned revision and is consumed when the message is accepted. Cancel, Escape, or clicking outside
the picker closes it without changing the attachment. Conversation
history records the attachment, and regenerating the answer reuses the original file and revision.
Only changed, regular UTF-8 text files up to 64 KiB are supported; deleted and binary files are
excluded. Attachments apply to chat messages, not review or configuration commands. Line-range
selection and repository-wide browsing are not available yet.

### Model Selection

The sidebar allows users to select the AI provider and model used for the review. In this fork the selection applies
to chat replies and requested reviews; automatic reviews keep `aiModelsDefault`.

<kbd><img src="images/reviewai-sidebar-model_dropdown.png?raw=true" alt="ReviewAI model selection"></kbd>

### Automatic Reviews

When a Patch Set is submitted, ReviewAI can automatically review the change and publish findings. In this example, the
review produces a `Code-Review -1` recommendation.

See [Review Agent Architecture](docs/architecture/review-agents.md) for the agent-specialization levels and the concern
lifecycle across successive Patch Sets.

See [CI Integration](docs/ci-integration.md) to defer reviews until Jenkins, SonarQube, or another CI system has
voted on the Patch Set.

<kbd><img src="images/reviewai-sidebar-review.png?raw=true" alt="ReviewAI Patch Set review"></kbd>

Voting is disabled by default. Enable it globally or per project with the `enabledVoting` configuration option.

### Follow-up Interaction

Users can continue the conversation with ReviewAI from the sidebar. In this example, the user asks for a full commit
message based on the previous review, and ReviewAI replies in the same conversation.

<kbd><img src="images/reviewai-sidebar-message_reply.png?raw=true" alt="ReviewAI follow-up message"></kbd>

### Gerrit Change Log

ReviewAI comments are published directly in Gerrit, including patch-set-level feedback and inline comments on the
affected files. This keeps review feedback and further AI interactions available in the Gerrit change log.

<kbd><img src="images/reviewai-gerrit_change_log-review.png?raw=true" alt="ReviewAI comments in Gerrit change log"></kbd>

More examples of AI code reviews and inline discussions are available on the
[ReviewAI project page](https://wiki.amarulasolutions.com/opensource/products/chatgpt-gerrit.html).

## AI Providers

ReviewAI supports OpenAI, Gemini, DeepSeek, MoonShot, and Ollama through provider/model routes such as
`OpenAI/gpt-5.4` and `Ollama/llama3.2`. OpenAI is the default provider; OpenAI, Gemini, DeepSeek, and MoonShot require
provider tokens, while Ollama does not.

See [Configuration](docs/configuration.md#ai-provider-routes) for model selection, tokens, default routes, and custom
endpoints.

## Commands

Messages and commands can be entered directly in the Review Agent sidebar:

```text
> Explain the purpose of this change.

> /review

> /review --scope=commit_message

> /suggest

> /help
```

They can also be sent through traditional Gerrit comments by addressing the configured AI user, for example
`@gpt /review`.

See the [Command Reference](docs/commands.md) for every command, option, scope, and the AI Moderator and ReviewAI
Administrator roles.

## Documentation

- [Review Agent Architecture](docs/architecture/review-agents.md)
- [AI Request Coordination](docs/architecture/request-coordination.md)
- [Configuration](docs/configuration.md)
- [Command Reference](docs/commands.md)
- [Development and Debugging](docs/development.md)
- [Telemetry](docs/telemetry.md)

## License

Apache License 2.0
