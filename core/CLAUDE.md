# :core Module

Shared infrastructure for all feature modules. No feature module imports another feature module — everything goes through :core.

## Event Bus

`EventBus` uses `SharedFlow<WorkflowEvent>`. Key events:

- `TicketChanged` — active Jira ticket changed (Start Work, branch switch)
- `BranchChanged` — git branch changed
- `BuildFinished` / `BuildLogReady` — Bamboo build terminal state / log fetched
- `QualityGateResult` / `CoverageUpdated` — SonarQube status changes
- `HealthCheckStarted` / `HealthCheckFinished` — pre-commit health check lifecycle
- `AutomationTriggered` / `AutomationFinished` / `QueuePositionChanged` — automation queue
- `PullRequestCreated` / `PullRequestMerged` / `PullRequestDeclined` / `PullRequestApproved` / `PrSelected` — PR lifecycle
- `TicketDetected` — ticket detected from branch but dismissed (shows banner in Sprint tab)
- `JiraCommentPosted` — handover event
- `TabAvailabilityChanged(tabTitle)` — requests a tool-window tab rebuild; `WorkflowToolWindowFactory`
  filters tabs via `WorkflowTabProvider.isAvailable(project): Boolean = true` (default shown) and
  eager-materializes the first visible tab. Emit ONLY when a tab should be hidden (a `true` verdict
  is already reflected by the fail-open default and does not need a rebuild). **Exception (ISSUE-5):**
  `AgentParentConfigurable.apply()` also emits `TabAvailabilityChanged("Agent")` on an Anthropic
  key add/remove to force a SHOW/recover — the keyless-booted Agent tab gates on the key at
  panel-build time and would otherwise need an IDE restart. This intentionally stretches the
  "emit only to hide" rule; the collector rebuilds unconditionally so a show-request is safe.

## ToolResult<T>

Universal return type for service operations. `data: T` for UI, `summary: String` for logging/notifications, `isError: Boolean`, optional `hint: String`.

## Caching

Dev-status responses (`/rest/dev-status/1.0/issue/detail`) are cached for 60s via `CachePolicyRegistry`.
`DevStatusCacheInvalidator` (project-scoped service, started by `DevStatusCacheInvalidatorActivity`) subscribes to
`EventBus.events` and calls `HttpResponseCache.invalidateByPrefix("/rest/dev-status/1.0/issue/detail")` on
`BranchChanged`, `PullRequest{Created,Merged,Declined,Approved}`, and `TicketChanged` — collapsing own-action
freshness latency from 60s to ~0ms. Teammates' changes are still bounded by the TTL.
HTTP-mutation-driven eviction (POST/PUT/DELETE responses) is handled separately by `MutationInvalidationInterceptor`.

## HttpClientFactory

Shared `ConnectionPool(5, 3min)` base client. Per-service clients via `clientFor(ServiceType)` with correct auth scheme:
- `BEARER` — Jira, Bamboo, Bitbucket, SonarQube
- `TOKEN` — Sourcegraph

Includes `RetryInterceptor` on all clients.

## SmartPoller

Activity-aware polling: `baseIntervalMs` (default 30s), `maxIntervalMs` (default 300s). Backoff 1.5x on no-change, resets on change. Jitter +/-10%. Visibility gating (4x interval when IDE unfocused or tab hidden).

**Connectivity gate.** At the top of each loop iteration, if `networkProbe.state != ONLINE` the poller suspends on `awaitOnline(maxIntervalMs)` instead of firing into a dead tunnel; on reconnect it resets backoff and applies a per-poller jittered stagger (0..baseInterval) to avoid a reconnect stampede. The `networkProbe` constructor param defaults to `NetworkStateService.getInstanceOrNull()`; it precedes `action` so existing trailing-lambda call sites are unaffected.

**Overlap guard (B13, 2026-06-10 perf audit).** `setVisible(true)`'s immediate resume poll and the poll loop both run `action()` under a shared `pollMutex`, so the visibility resume can never fire a duplicate HTTP refresh CONCURRENTLY with an in-flight loop poll — it serializes behind it instead. `currentBackoff` is `@Volatile` (mutated from both contexts). The lock is uncontended on the loop's hot path, so the delay math (focus gate, debounce, jitter) is unchanged. Pinned by `SmartPollerOverlapGuardTest`.

## NetworkStateService

`core/network/NetworkStateService.kt` — application-level (`@Service(Service.Level.APP)`, constructor-injected `cs`) connectivity authority. Single coalesced `StateFlow<NetworkState>` (`ONLINE`/`OFFLINE`/`RECONNECTING`); the VPN tunnel is per-machine, so this is APP-scoped, not per-project. Three inputs: (1) **reactive** — `NetworkStateReportingInterceptor` on `HttpClientFactory.baseClient` calls `reportSuccess()` on any HTTP response (server reached, even 4xx/5xx) and `reportFailure(origin)` on `IOException` (transport down); covers every `HttpClientFactory` client (all feature pollers). (2) **active probe** — one backoff loop (`NetworkReachabilityProbe`, a short-timeout HEAD on its OWN OkHttpClient that bypasses the factory) discovers reconnection while everything is paused; re-arms in `finally` to dodge a TOCTOU stuck-OFFLINE race. (3) **wake watchdog** — a monotonic clock-gap detector (`isWakeGap`) flips to `RECONNECTING` + reprobes when a tick gap shows the machine slept. APIs: `checkNow(url)` (bounded probe, used by the agent), `awaitOnline(timeoutMs)` (pollers suspend here). **Coverage note:** the agent's LLM client (`SourcegraphChatClient`) and `BitbucketBranchClient` bypass `HttpClientFactory` (kept isolated), so they are NOT reactively reported — the agent path is covered by the active `checkNow()` probe at its retry seam instead. Spec: `docs/superpowers/specs/2026-05-26-network-connectivity-resilience-design.md`.

## Extension points

| EP | Interface | Purpose |
|---|---|---|
| `textGenerationService` | `core/ai/TextGenerationService` | Cross-module AI text generation (used by :bamboo and :pullrequest for PR descriptions + titles). |
| `createPrLauncher` | `core/bitbucket/CreatePrLauncher` | Entry point for PR creation. Registered by :pullrequest. Called only from :pullrequest PrDashboardPanel (the Build-tab Create PR button was removed in the 2026-04-27 PrBar redesign). Signature: `launch(project, scope)`. |
| `configPreset` | `core/config/ConfigPreset` | Application-level EP for a depending plugin (Plugin B) to supply company default VALUES into A's neutral settings. `public` + `@InternalApi` (unfrozen; B recompiles in lockstep). Lowest `order` wins (mirrors `WorkflowConfig`). A's `DefaultConfigPreset` registers `order = Int.MAX_VALUE` (all-null fallback); B registers `CompanyBConfigPreset` with `order = 0`. Seeding logic lives in A (`ConfigPresetSeeder`); B owns only the values. |

## Settings

- `ConnectionSettings` — application-level (shared across projects): service URLs (Jira, Bamboo, Bitbucket, SonarQube, Sourcegraph), Bitbucket username
- `PluginSettings` — project-level: plan keys, polling intervals, feature toggles, sonar project key

### Settings-group anchor (plugin split)

`workflow.orchestrator` is the stable **public** settings-group anchor for the "Workflow Orchestrator" page in Tools &rarr; Settings. Depending plugins (e.g. Plugin B) nest their own pages under this group by declaring `<projectConfigurable parentId="workflow.orchestrator" .../>` in their own `plugin.xml` — **no custom EP is needed** on Plugin A's side; the platform resolves the parent/child relationship automatically.

**Do not rename this id.** It is the unique identifier that Platform uses for the group node AND the parent lookup for any contributing plugin. Renaming it silently orphans every B-contributed page (they fall back to "Other Settings" without any error).

Pinned by `SettingsAnchorContractTest` (`:konsist`) — the test asserts that `WorkflowSettingsConfigurable` carries `id = "workflow.orchestrator"` in A's `plugin.xml` registration. Keep the test and the id in sync if the configurable is ever restructured.

### Commit message format

- `PluginSettings.commitMessageFormat` (`"conventional"` | `"plain"`, default `"conventional"`) — selects
  the AI commit-message style. `"conventional"` produces Conventional-Commits prefixed messages with
  ticket ID and type mapping; `"plain"` produces a bare imperative summary with no type prefix and no
  ticket context injected. Surfaced in Settings → Workflow Orchestrator → the Jira workflow page's "Commit Messages" group.

### Sub-agent settings

- `enableResearchSubagent: Boolean = true` (project-level) — gates the bundled `research` sub-agent persona; when false, `SpawnAgentTool` returns `RESEARCH_SUBAGENT_DISABLED` for both LLM-driven and slash-command invocations.

### PR creation settings

- `enableAiTitleGeneration: Boolean = true` (project-level) — controls the AI-sparkle icon inside the PR title field
- `jiraAcceptanceCriteriaFieldId: String? = null` (project-level) — Jira custom field ID for acceptance criteria (e.g. `customfield_10001`); used to enrich LLM context. Settings UI presents a dropdown sourced from `JiraService.getFields()` (5-min cached) with a textfield fallback when discovery fails.

### BitbucketBranchClient surface (extended 2026-05-07 audit)

`core.bitbucket.BitbucketBranchClient` adds eight methods + adopts two endpoint changes from the 2026-05-07 Bitbucket DC 9.4 audit. Source: `docs/research/2026-05-07-bitbucket-recommendations.md`.

| Method | Backing endpoint | Notes |
|---|---|---|
| `getDashboardPullRequests(role, state)` | `GET /rest/api/1.0/dashboard/pull-requests` | R-SWAP-1 / R-SWAP-2 — collapses per-repo iteration into 1 call. `PrListService.refresh()` adopts this for AUTHOR/REVIEWER buckets. |
| `getBlockerComments(p, r, prId, countOnly)` | `GET /pull-requests/{id}/blocker-comments?count=true` | R-SWAP-4 — replaces client-side `comments.filter { severity == BLOCKER }`. |
| `getPullRequestParticipants(p, r, prId)` | `GET /pull-requests/{id}/participants` | R-SWAP-5 — explicit endpoint with `state` + `lastReviewedCommit`. |
| `getCommitPullRequests(p, r, sha)` | `GET /commits/{sha}/pull-requests` | R-ADD-5 — reverse lookup; powers the Bamboo bridge. |
| `getCommitBuildStats(sha)` | `GET /rest/build-status/1.0/commits/stats/{sha}` | R-ADD-12 — `{successful, failed, inProgress}` counter. |
| `getLinkedJiraIssues(p, r, prId)` | `GET /rest/jira/1.0/.../pull-requests/{id}/issues` | R-ADD-11 — Atlassian Jira-link plugin. 404 → empty list (plugin not installed). |
| `getRequiredBuilds(p, r)` | `GET /rest/required-builds/latest/projects/{p}/repos/{r}/conditions` | R-ADD-15 — canonical path; v0 path under `/rest/api/1.0/` 404s on DC 9.4. |
| `listPrComments` (rewritten) | derived from `getPullRequestActivities` | R-1.1 — DC 9.4 rejects direct `/comments` listing; activities timeline carries every COMMENTED action. |
| `getMergeStrategies` (extended) | repo URL → project URL on 404 | R-1.2 — repo absence-of-override is 404, falls back to project-level setting. Resolution cached per session. |
| `getBranches` (extended) | now passes `&details=true` | R-SWAP-3 — branches return `metadata` (aheadBehind, latestCommit, jiraIssues, build) inline. |

The new methods all surface through `core.services.BitbucketService` (Phase 5: `getBlockerCommentsCount`, `getPullRequestParticipants`, `getPullRequestsForCommit`, `getCommitBuildStats`, `getLinkedJiraIssues`, `getRequiredBuilds`) with `ToolResult<T>` semantics; `:pullrequest`'s `BitbucketServiceImpl` adapts them to `core.model.bitbucket.{ParticipantData,BuildStatsData,JiraIssueRef,RequiredBuildsCondition}`. Agent wrappers in `:agent` (`BitbucketPrTool`, `BitbucketRepoTool`) expose them as actions.

### BitbucketBranchClient surface (extended 2026-05-07 write-ops audit, PR 6)

PR 6 of the write-ops fix plan (audit P1 findings #6 + #7) extends the client
surface for branch-aware default reviewers and commit-pinned inline comments:

- `getDefaultReviewersForBranch(repo, sourceBranch, targetBranch)` — resolves the
  default-reviewer conditions whose `sourceRefMatcher` AND `targetRefMatcher`
  both accept the branch pair, and returns the union of reviewers across the
  matching conditions only. Replaces the previous union-all logic for the
  PR-creation path. The `DefaultReviewerCondition` DTO now carries
  `sourceRefMatcher` / `targetRefMatcher` (with `RefMatcher.matches()` covering
  `BRANCH`, `MODEL_BRANCH`, `MODEL_CATEGORY`, `ANY_REF`, `PATTERN`); legacy
  `getDefaultReviewers` is retained for admin/preview callers that want every
  configured reviewer.
- `addInlineComment(..., diffType, fromHash, toHash)` — pins the comment to the
  specific diff range so it doesn't float when new commits land. AI-review
  pushes capture `toRef.latestCommit` at review-time and pass `diffType=COMMIT`
  + `toHash=<that commit>`; legacy callers that omit the new args keep the
  server-default `EFFECTIVE` behaviour.
- `PrActionService.updateDescription` now routes through
  `BitbucketBranchClient.modifyPullRequest` (same retry-on-409 pattern as
  `updateTitle` / `addReviewer` / `removeReviewer`), and the dialog caller
  drops the now-redundant `version` argument.
- `BitbucketServiceImpl.{addReviewer, removeReviewer, updatePrTitle}` (the
  agent entry points) now delegate to `PrActionService` for the primary repo
  and use `modifyPullRequest` directly for non-primary multi-repo coords —
  retry semantics flow through both paths instead of being duplicated.

### JiraService surface (extended 2026-05-07 write-ops audit, PR 5)

`addComment` now takes an optional `CommentVisibility` (`role`/`group` + name) so closure
comments can be restricted to a project role or Jira group; the `visibility` JSON block is
omitted entirely when null (Jira rejects `visibility: null`). `logWork` now takes optional
`started: OffsetDateTime` (formatted as Jira's `yyyy-MM-dd'T'HH:mm:ss.SSSZ`) and
`adjustEstimate: WorklogEstimateAdjustment` (lifts to `?adjustEstimate=…` query param when
non-AUTO). `getCommentVisibilityOptions(projectKey)` is the new lookup that backs the
visibility dropdown — fetches `/project/{key}/role` (name-keyed object) + `/groups/picker?query=`
in parallel and caches the merged result per project (same 5-min TTL as `permissionsCache`).
Pinned by `JiraApiClientCommentVisibilityWorklogTest` and `JiraServiceImplCommentAndWorklogTest`.

### JiraService surface (extended 2026-05-06 audit)

`core.services.JiraService` adds eleven methods to support permission-aware UI gating, on-demand custom-field discovery, history/remote-link/watcher panels, saved filters, and key-prefix mention search:

| Method | Backing endpoint | Cache |
|---|---|---|
| `getMyPermissions(projectKey?)` | `GET /rest/api/2/mypermissions` | 5 min, keyed `projectKey ?: "_global"` |
| `getFields()` | `GET /rest/api/2/field` | 5 min global; `JiraServiceImpl.invalidateFieldsCache()` for settings refresh button |
| `getRemoteLinks(key)` | `GET /rest/api/2/issue/{key}/remotelink` | none |
| `getWatchers(key)`, `addWatcher(key, user)`, `removeWatcher(key, user)` | `/rest/api/2/issue/{key}/watchers` (GET / POST `"user"` / DELETE) | none |
| `getMyselfExpanded()` | `GET /rest/api/2/myself?expand=groups,applicationRoles` | none |
| `getIssueSuggestions(query)` | `GET /rest/api/2/issue/picker` | none; flattens whichever sections come back |
| `getFavouriteFilters()` / `getFilter(id)` | `/rest/api/2/filter/favourite` and `/rest/api/2/filter/{id}` | none |
| `getTicketHistory(key)` | `GET /rest/api/2/issue/{key}?expand=renderedFields,changelog` | none; flattens histories × items into `TicketHistoryEntry` rows |

Models live in `core.model.jira.*` (`MyPermissionsData`, `JiraFieldData`, `RemoteLinkData`, `WatchersData`, `MyselfData`, `IssueSuggestion`, `FilterData`, `TicketHistoryEntry`).

`JiraApiClient` adds an HTML content-type guard: any 200 response with `Content-Type: text/html` (auth-expired login redirect) is mapped to `ApiResult.Error(AUTH_FAILED)` so the loop doesn't try to JSON-parse the login page.

### Settings migration (plugin split, Phase 1a; re-sourced from ConfigPreset, Phase 4)

`SettingsMigration` (`core/settings/SettingsMigration.kt`) is the version-gated, one-shot migration
run at startup by `SettingsMigrationStartupActivity`. `settingsSchemaVersion` (a `PluginSettings.State`
field) distinguishes upgraders (`>= 1`, stamped by the 0a build) from fresh installs (`== 0`).
`CURRENT_VERSION = 3`.

When A blanks a company-convention default to a neutral value, the migration seeds the value the
caller's `ConfigPreset` supplies for upgraders so behavior is preserved — necessary because
`BaseState` omits default-equal fields from XML (a user who never set the value has no record of
the old default on disk). `migrate(state, preset)` hardcodes no legacy literal itself: it reads
`preset.defaultTargetBranch()` / `preset.epicLinkFieldId()` and seeds only when the field still
equals its NEW neutral default — the signal it was omitted from the upgrader's XML rather than
explicitly chosen. A preset that returns null (A-alone; no company convention to preserve) is a
no-op, leaving the field on the neutral default. v1→v2 blanked `defaultTargetBranch` to
`NEUTRAL_DEFAULT_TARGET_BRANCH` (`"main"`); v2→v3 (practices carve) blanked `epicLinkFieldId` to
`""`. Pattern for future de-conventions: add a guarded `preset.xxx()?.let { state.xxx = it }` line
in `seedLegacyConventionDefaults` and bump `CURRENT_VERSION`. Seed ONLY init-default fields this
way; `init`-block-populated fields (e.g. `quickClipboardChips`) are always persisted and need no seeding.

### ConfigPreset EP + ConfigPresetSeeder (plugin split, Phase 2c; extended by the practices carve)

`core/config/ConfigPreset.kt` — application-level EP (`com.workflow.orchestrator.configPreset`).
A depending fork implements this to supply its own default VALUES into A's neutral `PluginSettings`
fields. A owns all seeding LOGIC; the fork owns only the values.

- **7 fields** (each returns null/false = "no opinion"): `bambooBuildVariableName()`,
  `quickClipboardChips()`, `defaultTargetBranch()`, `copyrightTemplate()`, `epicLinkFieldId()`,
  `requirePrTicketLink()`, `defaultLlmProvider()`. The last three were added by the Jira/PR
  practices carve and the LLM-provider seam. `defaultLlmProvider()` is consumed by a separate
  `:agent`-side seeder (`:core` cannot write `AgentSettings`), not by `ConfigPresetSeeder`.
- **Order resolution:** lowest `order` wins (same pattern as `WorkflowConfig`). A's `DefaultConfigPreset`
  registers `order = Int.MAX_VALUE` (all-null fallback). A depending fork registers its own preset
  with a lower `order`.
- **`ConfigPresetSeeder`** (`core/settings/ConfigPresetSeeder.kt`) is called in
  `SettingsMigrationStartupActivity` AFTER `SettingsMigration`. One-shot + guarded:
  - Sentinel `state.configPresetApplied` prevents re-seed on every restart.
  - Sentinel is stamped ONLY when at least one field is non-null; an A-alone install (all-null
    `DefaultConfigPreset`) never stamps it, so installing a fork's preset afterward still seeds.
  - Per-field guard: each field is written only if the persisted value still equals A's neutral
    baseline (user edits and upgrader values from `SettingsMigration` are never clobbered).

## Pre-commit checks

`core/healthcheck/` — an opt-in gate that runs before a Git commit (`HealthCheckCheckinHandlerFactory`).
Same feature in both plugin variants; no preset seeding.

- **Opt-in.** `PluginSettings.healthCheckEnabled` defaults **OFF** (the master switch). The commit-dialog
  checkbox ("Run pre-commit checks") pre-selects from it and only sets a nullable per-commit override
  when toggled — so `beforeCheckin` runs iff `runOverride ?: healthCheckEnabled`. Before this, the
  checkbox was hardcoded unchecked and was the ONLY gate, so the checks silently never fired even though
  `healthCheckEnabled` defaulted true; the flip to a false default needs **no `SettingsMigration`**
  (dormant → behavior-neutral, and a seed would be unsafe on a UI-editable field).
- **Checks.** `HealthCheckService.runChecks` runs the enabled built-ins (`MavenCompileCheck`,
  `MavenTestCheck`, `CopyrightCheck`, `SonarGateCheck` — each gated by its own `healthCheck*Enabled`
  flag AND changed-file classification) **concurrently**, then the enabled `precommitCustomChecks`
  **sequentially in list order**. Custom checks (`CustomCommandCheck`, built from
  `PrecommitCheckConfig{name,command,enabled}`) run an arbitrary command through the platform shell in
  the project root (secret-stripped env via `util/ProcessEnvironment`); non-zero exit or timeout = fail.
  They are opaque, so they are not changed-file-gated. Injectable `customCheckProvider` seam keeps the
  service tests hermetic.
- **Blocking.** One global `healthCheckBlockingMode` (`hard` = block / `soft` = warn / `off`) governs
  every check; a failed check (built-in or custom) flips the run result and the handler applies the mode.
- **UI.** `:bamboo` `BuildsAndHealthChecksConfigurable` ("Builds & Pre-commit Checks") — master toggle,
  blocking mode, built-in checkboxes, and a `ToolbarDecorator`/`ListTableModel` custom-check table. The
  table is outside the DialogPanel binding, so its modified/apply/reset are combined in the overrides.

## CredentialStore

Wraps `PasswordSafe`. Keys scoped by `ServiceType`. All tokens stored here, never in `workflowOrchestrator.xml`.

## StatusColors

JBColor constants with light/dark variants: SUCCESS (green), ERROR (red), WARNING (amber), INFO (grey), LINK (blue), MERGED (purple), SECONDARY_TEXT (dim grey), BORDER, CARD_BG, HIGHLIGHT_BG, WARNING_BG, SUCCESS_BG, INFO_BG. Includes `htmlColor(JBColor): String` utility for HTML rendering.

## TicketContext

`core/workflow/TicketContext.kt` — rich Jira ticket payload for LLM context. Fields: key, summary, description (renderedFields preferred), status, priority, issueType, assignee, reporter, labels, components, fixVersions, comments (List<TicketComment>), acceptanceCriteria. Fetched via `JiraTicketProvider.getTicketContext(key)`.

## TicketKeyExtractor

`core/util/TicketKeyExtractor.kt` — canonical regex helper for extracting ticket keys. `extractFromBranch(branchName)` returns the first match; `isValidKey(key)` validates exact format. Pattern: `[A-Z][A-Z0-9]+-\d+` (e.g., `PROJ-912`).

## PsiContextEnricher

`core/psi/PsiContextEnricher.kt` — enriches LLM context with PSI-derived metadata (module, language,
framework hints). Phase 1c: falls back to `ModuleUtilCore.findModuleForFile(vFile, project)` when the
primary discovery path yields nothing; the enriched field is `moduleName` (was `mavenModule` before
Phase 1a de-convention).

## Services

- `TicketTransitionService` — unified Jira transition orchestrator. Always fetches
  with expand=transitions.fields. Emits TicketTransitioned on success. 60s cache,
  invalidated on the event.
- `JiraSearchService` — user/label/version/component/group + autoCompleteUrl lookups
  used by the transition dialog widgets. Versions/components cached 5 min.
- `TransitionDialogOpener` — bridge interface so :core callers can open the
  transition dialog without depending on :jira/ui.
- `WorkflowContextService` (Phase 5) — single source of truth for active ticket,
  focused PR, editor-derived branch/repo/module across all 6 tool-window tabs and
  the agent. Exposes `StateFlow<WorkflowContext>` plus `activeTicketFlow` and
  `interactionModeFlow` projections. All mutators (`setActiveTicket`, `focusPr`,
  `onEditorRepoChanged`) are mutex-serialized; cascades produce one observable
  `WorkflowContext` transition per call (spec §4.4 single-merged-emission). Two
  EPs in `:core` (`openPrLister`, `latestBuildLookup`) bridge `:pullrequest` and
  `:bamboo` without module-cycle. `WorkflowEventMirror` (one-way bridge from
  legacy `EventBus` events into the service) is installed at startup by
  `WorkflowContextProjectActivity` so panels see a hydrated state on first
  subscribe (spec R8). Anchor (`activeTicket`) persisted via `PluginSettings`;
  focus chain (`focusPr → focusBuild → focusQualityScope`) is session-only.
  **Phase 7 / T-AutoSeed (2026-05-11):** `WorkflowContextService.init` calls
  `loadAnchorFromSettings()` which sets `activeTicket` synchronously from
  `PluginSettings.activeTicketId`, but does NOT trigger the `focusPr` cascade.
  `WorkflowContextProjectActivity.execute()` now calls `service.setActiveTicket(persistedAnchor)`
  (Option A) after `recomputeFromEditor()` and before installing `WorkflowEventMirror`.
  This fires the full cascade so `focusBuild` is populated on fresh IDE, enabling
  `BuildMonitorService` ambient polling without the user opening any tab. Without this,
  `focusBuild` stays null until the user manually opens the PR tab.
  Spec: `docs/architecture/workflow-context-design.md`. Plan:
  `docs/architecture/phase5-workflow-context-plan.md`. T-AutoSeed:
  `docs/architecture/phase7-handover-context-plan.md` § 6.

## Connector seams (plugin split, Phase 0b-2)

Neutral, vendor-agnostic seams layered ABOVE the concrete vendor services so a future
GitHub/GitLab/Jenkins connector is additive. Both are `public` + `@InternalApi` (unfrozen),
shape-reservation only (no consumer/registration yet — like `NativeProtocol` pre-Phase-4):

- `core/services/VcsHostClient.kt` — neutral VCS-host ops (branch/PR/review/file). Implemented by
  `BitbucketServiceImpl` (`:pullrequest`) alongside `BitbucketService` — identical JVM signatures, so
  zero extra methods. Excludes `getLinkedJiraIssues`/`getRequiredBuilds` (vendor-coupled).
  `typealias VcsUserData = BitbucketUserData`; comment ops use neutral `repoOwner`/`repoName` params.
  **No default values on any parameter** — declaring defaults here too would trigger Kotlin
  `MULTIPLE_DEFAULTS_INHERITED_FROM_SUPERTYPES` when `BitbucketServiceImpl` inherits from both
  `BitbucketService` (which has the defaults) and `VcsHostClient`; every existing call site passes
  args explicitly, so this is behavior-neutral.
  Phase 1c adds `getDefaultBranch(repoName)` and `getDefaultReviewersForBranch(sourceBranch,
  targetBranch, repoName)` as shape-reservations (no consumer yet).
- `core/services/CiService.kt` — neutral CI ops (build/trigger/log/test/pipeline list). Implemented by
  `BambooServiceImpl` (`:bamboo`) alongside `BambooService` via 7 explicit delegating methods (11 of 18 bind "for free" via identical JVM signatures).
  Neutral DTOs `PipelineData`/`CiGroupData` (`core/model/CiModels.kt`) replace `PlanData`/`ProjectData`;
  opaque `pipelineId`/`buildId` strings. Bamboo-specific ops (plan branches/variables/stage trigger/
  auto-detect) stay on `BambooService`. `ToolResult.mapData` (`core/services/ToolResultMapping.kt`)
  is the envelope-preserving remap helper used by the delegating methods. `getRecentBuilds` likewise
  declares no default for `maxResults` (same MULTIPLE_DEFAULTS reason; default stays on `BambooService`).

## LLM Provider Seam (plugin split, WS-1)

One internal interface family + a plain Kotlin registry replace the old per-provider branching
that used to live directly in `BrainFactory`/`LlmBrainFactory` — deliberately **not** an
`ExtensionPointName`; a fork adds or removes a provider by editing one `listOf(...)` directly
(see `FORKING.md` → "The LLM-provider story").

- **`core/ai/providers/LlmProviderFactory.kt`** — `@InternalApi` interface: `id`, `order`,
  `capabilities: ProviderCapabilities` (nativeToolCalling/thinking/streamingShape/vision — WS-2
  consumes these; WS-1 only carries the shape), `isNative`, `toolProtocol()`, `modelCatalog()`,
  `probeUrl()`, `fallbackChain()`, `defaultSubagentModel()`, `isAvailable()`,
  `suspend createChatBrain(ChatBrainContext)`, `suspend createTextBrain(TextBrainContext)`.
- **`object ProviderRegistry`** — `all = listOf(SourcegraphProviderFactory, AnthropicProviderFactory)`.
  Three resolution functions, each fed `:agent`-supplied inputs since `:core` cannot see
  `AgentSettings`:
  - `configured(configuredId, sourcegraphGranted)` — NON-NULL, coerced (`"sourcegraph"` survives
    only when granted; everything else coerces to `"anthropic"`). Answerable with NO credentials
    — resume/probe/catalog/model-list reads use this, never `available`.
  - `available(configuredId, sourcegraphGranted)` — `configured(...)` iff `isAvailable()`; else
    null. Gates chat-brain construction.
  - `availableForText(sourcegraphGranted)` — the non-agent AI-text path (`LlmBrainFactory`).
    Deliberately **independent** of the persisted `AgentSettings.llmProvider` setting: a
    Sourcegraph-granted+configured install gets Sourcegraph for commit messages/PR
    descriptions/insights even when the agent chat itself is set to Anthropic.
- **`core/services/AttachmentReader.kt`** — the seam that lets a native-provider chat brain live
  in `:core`: `readBytes(sha256)` / `findExtension(sha256)`, backed by `:agent`'s
  `AttachmentStore`/`SessionAttachmentAccess` without `:core` taking an `:agent` dependency.
  `AttachmentReader.NONE` is the no-session/text-only default.
- **`core/ai/providers/anthropic/AnthropicDirectBrain.kt`** + **`AnthropicProviderFactory.kt`** —
  the native Anthropic provider, moved into `:core` from `:agent` (its only `:agent` import,
  `SessionAttachmentAccess`, was severed behind `AttachmentReader`). `AnthropicModelCatalog(Service)`,
  `AnthropicHttpClient`, `AnthropicTextBrain`, and `AnthropicNativeProtocol` deliberately **stay at
  `core/ai/`** for now — there is no module boundary inside `:core` forcing the move, so
  `AnthropicProviderFactory` references them in place; full co-location under `providers/anthropic/`
  is a cosmetic WS-2 item, done opportunistically when those files are next touched.
- **`SourcegraphProviderFactory.kt`** — the XML-in-content provider; also owns the pure
  `resolveModel`/`ModelResolution` precedence (moved here from `agent/brain/BrainFactory` — `:core`
  cannot call back into `:agent`), pinned by the relocated `BrainModelResolutionTest`.
- **`agent/brain/BrainFactory`** (still `:agent`) is now a thin caller: resolves
  `ProviderRegistry.configured(...)`, assembles a `ChatBrainContext` from the `:agent`-only live
  inputs (settings, session attachment store, api-debug dir), delegates to
  `provider.createChatBrain(ctx)`. `core/ai/LlmBrainFactory` mirrors this for the non-agent text
  path via `availableForText(...)?.createTextBrain(...)`.
- **`isNativeAnthropicProvider()` — deleted (WS-2 T5).** `AgentService`'s legacy provider-name
  check reached zero call sites in WS-2 T4 — all four migrated onto the `:core` registry: the
  catalog-selection gates (`selectModelCatalog`/`sharedCatalog` construction) onto
  `resolveConfiguredProvider().isNative` in WS-2 T3, and the resume fence (`availableModels` via
  `resolveConfiguredProvider().listModels()`, `nativeActive` via `.isNative`) in WS-2 T4. WS-2 T5
  then deleted the unreferenced def itself, `agent/brain/BrainFactory.kt`'s `resolveEffectiveProvider`
  mirror, and `agent/…/providers/ProviderEquivalencePinTest` (the strangler-window pin that had
  asserted the two never disagreed across the full `llmProvider × sourcegraphGranted` matrix) in one
  commit. `resolveConfiguredFactory`'s generalized-coercion tests (`:core`'s `ProviderRegistryTest`)
  are now the sole pin on this behavior. The resume down-convert semantics the `nativeActive` gate
  feeds are pinned by `ResumeSliceMatrixTest`/`ToChatMessageProviderAwareTest`.
- **`konsist/…/ProviderLiteralWhitelistTest`** — fails the build if a NEW production file outside
  `core/ai/providers/` references a provider-name literal (`"anthropic"`/`"sourcegraph"`) or
  `AnthropicModelCatalog` directly, so future call sites route through the registry instead of
  growing new string-compare couplings. Ships with a frozen WS-1 whitelist of the surviving legacy
  sites (see the test's own KDoc); WS-2 tightens it to empty.

Spec: `docs/superpowers/specs/2026-07-07-provider-architecture-hardening.md`. Plan:
`docs/superpowers/plans/2026-07-07-provider-seam-ws1-plan.md`.

## Repo resolution

Multi-module / multi-repo projects (parent has no `.git`, each submodule has its own) need callers to pick the right `GitRepository` for the action they're performing. `RepoContextResolver` exposes:

- **`findRepositoryForPath(path: String): GitRepository?`** — preferred for action handlers that already know a file path (checked changes, focused PR's source branch tip, build's plan VCS root). Returns the deepest-matching repo. Use this when *any* user action names a file.
- **`resolveFromFile(file: VirtualFile): RepoConfig?`** — same idea, returns `RepoConfig` instead of `GitRepository`.
- **`resolveFromGitRepo(gitRepo)`** — when you already have the `GitRepository`, get the matching `RepoConfig`.
- **`resolveCurrentEditorRepoOrPrimary()` / `resolveFromCurrentEditor()` / `getPrimary()`** — *editor-or-primary fallback chain*. Always returns a repo, regardless of whether it matches what the user is actually doing. **Do not use these as a default.** Every call is guarded by `MultiRepoScopeInvariantTest`'s `editor-fallback-allowed` marker — the marker forces a per-site justification and is grep-able for audits. The 2026-04-27 sweep (`docs/architecture/repo-resolution-sweep-plan.md`) fixed 11 misuse sites and added the marker convention.

## Service & threading conventions (Phase 4)

Canonical patterns enforced across all modules. Migration history in `docs/architecture/phase4-prong-a-plan.md`, `phase4-prong-c-plan.md`, `phase4-prong-d-grep-plan.md`; status in `phase4-parked-prongs.md`.

- **Service-injected scope.** `@Service` constructors take `cs: CoroutineScope` (2024.1+ platform pattern). Do not allocate `CoroutineScope(SupervisorJob() + …)` inside services — the platform owns lifecycle. `HealthCheckService` and `DefaultBranchResolver` (and the 8 project services across modules) use this form. Non-`@Service` classes consolidate fire-and-forget launches onto a single field scope (e.g., `AgentController.controllerScope`).
- **`runBlocking` policy.** Never on EDT. On background threads (`Task.Backgroundable.run`, `executeOnPooledThread`, `runBackgroundableTask`, `ExternalAnnotator.doAnnotate`, `SearchEverywhereContributor.fetchWeightedElements`), use `runBlockingCancellable { … }` so `ProgressIndicator` cancel propagates.
- **Read actions.** `ReadAction.compute / ReadAction.run / runReadAction` are deprecated for 2026.1. From suspend code use `readAction { }` (writes-may-cancel) or `smartReadAction(project) { }` (waits for indexing) or `readActionBlocking { }` (write-priority blocking). Two intentional `runReadAction { }` survivors are documented in code with TODO for the 2026.1 platform bump: `jira/ui/CurrentWorkSection.kt:185` (non-suspend EDT MouseAdapter) and `agent/ide/IdeContextDetector.kt:114` (synchronous `@Service.init { }` chain).
- **Tool-window dispose cascade.** `WorkflowToolWindowFactory` wires `content.setDisposer(panel)` for tabs whose panel is `Disposable`, so dispose cascades from the tool window into panel children (`Disposer.register(this, child)` inside dashboards completes the chain).
