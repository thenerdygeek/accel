# Forking & Customization Guide

This plugin is distributed as a **public core** ("Plugin A") that companies **fork and
customize**. The design goal is that a fork is a **thin overlay**: company-specific behavior
lives behind extension points and configuration so that **upstream changes merge cleanly**
and the fork rarely (ideally never) edits core files. See
[docs/adr/0002-public-core-per-company-fork-model.md](docs/adr/0002-public-core-per-company-fork-model.md)
for why this model exists, and [docs/STABLE-API.md](docs/STABLE-API.md) for the terse
contract this guide walks through.

This guide is the contract for that model: what is stable to build on, what is internal and
may change, how to overlay customizations, how the LLM-provider seam works, and how to merge
upstream. It also carries a one-page manifest of "who owns this feature" decisions from this
project's own internal split into an open engine (A) plus a private company overlay (B) —
useful as a worked example and as a checklist if you're deciding what belongs in your fork.

## The golden rule

> **Add, don't edit.** Implement the stable `:core` (or `:agent`, for the one EP that lives
> there) interfaces in your own module and register them in your fork's `plugin.xml`, or drop
> a new package (LLM providers — see below). Editing files under `:core`, `:agent`, or the
> feature modules directly turns every upstream merge into a conflict.

This project's own fork proves the pattern: a separate, private "Company Edition" repository
depends on this one through a Gradle composite build (see "A worked example: composing a
standalone fork via Gradle composite build" below), overlaying company configuration and
company-only feature modules without editing a single file under `:core` or `:agent`. This
repository also ships `:variant-example`, an in-tree proof that the identical composition
builds, before a fork wires it across a real repository boundary.

## Stable surface (safe to build on)

The fork-facing surface is the set of **extension points** declared in the root
`src/main/resources/META-INF/plugin.xml` (`<extensionPoints>` block). There are **18** today.
Every interface lives in `:core` except one (`agentToolContributor`, in `:agent`) — a fork
implementing it needs `:agent` on its compile classpath too.

Each EP is annotated one of two ways in code (`com.workflow.orchestrator.core.api`):
- **`@StableApi(since = "…")`** — the base maintainer avoids source/binary-incompatible
  changes without a deprecation cycle. Build on these with confidence.
- **`@InternalApi`** — public (so a fork *can* implement it) but **unfrozen by policy**: the
  shape may change without a deprecation cycle, and your implementation recompiles in
  lockstep with upstream. Still far cheaper to maintain than editing core.
- **Unannotated** — the 11 EPs that predate the `@StableApi`/`@InternalApi` split (added
  before 0.86). [docs/STABLE-API.md](docs/STABLE-API.md) documents these as stable by policy;
  in-code annotation of them is a pending follow-up, tracked there, not here.

| Extension point (`com.workflow.orchestrator.*`) | Interface | Status |
|---|---|---|
| `tabProvider` | `core.toolwindow.WorkflowTabProvider` | stable (unannotated) |
| `branchNameAiGenerator` | `core.ai.BranchNameAiGenerator` | stable (unannotated) |
| `jiraTicketProvider` | `core.workflow.JiraTicketProvider` | stable (unannotated) |
| `textGenerationService` | `core.ai.TextGenerationService` | stable (unannotated) |
| `agentChatRedirect` | `core.ai.AgentChatRedirect` | stable (unannotated) |
| `sessionHistoryReader` | `core.services.SessionHistoryReader` | stable (unannotated) |
| `createPrLauncher` | `core.bitbucket.CreatePrLauncher` | stable (unannotated) |
| `openPrLister` | `core.workflow.OpenPrLister` | stable (unannotated) |
| `latestBuildLookup` | `core.workflow.LatestBuildLookup` | stable (unannotated) |
| `chainKeyResolver` | `core.workflow.ChainKeyResolver` | stable (unannotated) |
| `plugin.sonarProjectPickerLauncher` | `core.services.SonarProjectPickerLauncher` | stable (unannotated) |
| `authProvider` | `core.auth.AuthProvider` | `@StableApi(since="0.86")` |
| `workflowConfig` | `core.config.WorkflowConfig` | `@StableApi(since="0.86")` |
| `featureRegistry` | `core.capability.FeatureRegistry` | `@StableApi(since="0.86")` |
| `configPreset` | `core.config.ConfigPreset` | `@InternalApi` |
| `llmProviderAvailability` | `core.config.LlmProviderAvailability` | `@InternalApi` |
| `agentToolContributor` | `agent.tools.contribution.AgentToolContributor` | `@InternalApi` |
| `autoDetectConstantsSink` | `core.autodetect.AutoDetectConstantsSink` | `@InternalApi` |

Purpose of the four newest ones (real, shipped, and in active use by the private Company
Edition today, but not yet listed in `docs/STABLE-API.md`'s table — that's a gap in that doc
worth closing separately, not a decision that they're any less real):
- **`configPreset`** — supply your company's *default values* for a handful of tier-1 settings
  (see "Company values via `ConfigPreset`" below) without touching `PluginSettings`.
- **`llmProviderAvailability`** — grant/withhold a configured LLM provider (e.g. "is Sourcegraph
  actually reachable for this company") without editing the agent's brain-selection code.
- **`agentToolContributor`** — register additional agent tools (`AgentTool` instances) from your
  overlay; the base plugin still owns tool registration, schema, and lifecycle.
- **`autoDetectConstantsSink`** — receive the raw Bamboo-plan constants map A's auto-detect pass
  resolves for a scope (see "Practice residuals — resolved" in the appendix below), so you can
  consume build-variable keys A itself has no opinion on.

Also stable (contracts, not EPs):
- **Service architecture:** core interface → `ToolResult<T>` (`T` in `core/model/`) → feature
  impl → agent tool wrapper. See
  [docs/adr/0004-agent-service-architecture.md](docs/adr/0004-agent-service-architecture.md).
- **Module layering** (`api/ → service/ → ui/ → listeners/`; feature modules depend only on
  `:core`), enforced by `:konsist`. See
  [docs/adr/0001-module-layering.md](docs/adr/0001-module-layering.md).
- **Credentials via PasswordSafe**, never XML (see "Settings & credentials" below).

## Internal surface (may change without notice)

- Anything not listed above: feature-module internals, UI panels, the agent loop/controller
  (`AgentController`, `AgentService`, `AgentLoop`), tool implementations, persistence formats.
- The god-classes targeted for decomposition (`AgentController`, `AgentService`, `AgentLoop`,
  `PrDetailPanel`, large tools) — do not build a fork on their internals; if you need a seam
  into one of them, request it upstream instead of editing it directly.

## A worked example: composing a standalone fork via Gradle composite build

This repository shipped an in-tree `:plugin-b` module through most of its life, demonstrating
the **add-on** pattern: a second plugin that `<depends>` on the base plugin and shares its
classloader (`compileOnly` on `:core`/`:agent`; company-only modules bundled
`isTransitive = false` since A's classes resolve at *runtime* through the base plugin's parent
classloader). That pattern is still architecturally valid — IntelliJ's `<depends>` mechanism
supports it natively — but this repository no longer carries a worked example of it: the
project's own fork took a different, standalone shape instead (below), and `:plugin-b` was
retired once that fork was self-hosting its own overlay.

A fork doesn't have to share A's classloader. It's equally possible to build a **standalone**
plugin — no dependency on the base plugin at install time — by wiring a separate repository to
this one through a Gradle **composite build** instead of an in-repo add-on module:

```kotlin
// the fork's settings.gradle.kts, checked out as a sibling of this repo
includeBuild("../intellij-workflow-orchestrator") {
    dependencySubstitution {
        listOf("core", "document", "agent", "jira", "bamboo", "sonar", "pullrequest", "web")
            .forEach { substitute(module("com.workflow.orchestrator:$it")).using(project(":$it")) }
    }
}
```

The fork's `build.gradle.kts` then depends on `implementation("com.workflow.orchestrator:core")`
etc. (resolved through the substitution above, not `project(":core")`), composes its own overlay
module(s) — self-hosted as the fork's own local Gradle subprojects, not substituted through A —
and a fused `plugin.xml`, and pins the two repos as sibling checkouts. The EP-registration story
in this guide (`ConfigPreset`, `WorkflowConfig`, `agentToolContributor`, the LLM-provider
packages) is unaffected either way — only the module *wiring* differs. This is no longer a
hypothetical: this project's own private Company Edition repository builds its own standalone
edition of the plugin exactly this way today, layering its own company-only feature modules and
config overlay on top of A's composed classes. See
`docs/superpowers/specs/2026-07-07-specialization-platform-phase1.md` §8.2 for the full design —
this composite wiring is "Way 2," the day-one consumption model; publishing versioned artifacts
("Way 3") is a later phase behind its own stabilization gate.

Nothing under `:core` or `:agent` is edited to make this composition work. That's the golden
rule in practice, not theory.

**Want to see the packaging pattern build without checking out a second repo first?** This
repository ships `:variant-example` — a same-build "second root" that composes this repo's *own*
modules (`:core`, `:jira`, `:bamboo`, `:sonar`, `:pullrequest`, `:agent`, `:web`) into a second,
standalone-installable plugin ZIP with its own id (`com.workflow.orchestrator.example`), no
`<depends>` on the base plugin, and no company-specific code at all. `./gradlew
:variant-example:buildPlugin` builds it in one command — the in-repo "composite-of-self" proof
that the second-root packaging shape works, before a fork wires the identical composition across
an `includeBuild` boundary as above. See `variant-example/README.md` for the packaging notes.
`:variant-example` replaces an earlier in-tree prototype (`variant-company/`) that additionally
fused in the company `:automation`/`:handover` modules and a `companyb/*` config overlay; that
prototype's real successor is the separate, private Company Edition repository referenced above —
carrying company-specific content in this public repo would leak it into every fork.

## How to overlay a customization

1. **Create an overlay module in your fork** (own Gradle module, own `plugin.xml`, own plugin
   ID). If you're taking the add-on shape, `<depends>` on the base plugin ID
   (`com.workflow.orchestrator.plugin`) and depend at compile time only (`compileOnly`) on
   `:core` (and `:agent`, if you implement `agentToolContributor`). If you're taking the
   standalone-composite shape (what this project's own fork does — see above), depend on the
   composite-substituted coordinates (`implementation("com.workflow.orchestrator:core")` etc.)
   instead.
2. **Implement** the relevant interface(s) from the stable-surface table above.
3. **Register** your implementation in your overlay's `plugin.xml`:
   ```xml
   <extensions defaultExtensionNs="com.workflow.orchestrator">
       <tabProvider implementation="com.acme.workflow.AcmeTabProvider"/>
       <configPreset implementation="com.acme.workflow.AcmeConfigPreset"/>
   </extensions>
   ```
4. **Bundle any company-only feature modules** if your overlay ships whole new modules. In the
   add-on/shared-classloader shape, bundle them non-transitively
   (`implementation(project(":yourModule")) { isTransitive = false }`) so their classes ship
   once, not duplicated across the base plugin's and your plugin's classloaders. In the
   standalone-composite shape, your modules are ordinary local Gradle subprojects of your own
   build — no special transitivity flag needed, since there's no shared classloader to
   deduplicate against.
5. **Externalize company-variable values** (server URLs, auth schemes, feature toggles,
   default branch, commit-format conventions) as configuration via `ConfigPreset`/
   `WorkflowConfig`/settings, not hardcoded edits to `PluginSettings`'s neutral defaults.

## Company values via `ConfigPreset`

A handful of tier-1 settings ship with **neutral defaults** in the base plugin, but a company
fork usually wants its own conventions applied automatically on a fresh install (default
target branch, the Bamboo Docker-tag build-variable name, quick-clipboard chip presets, a
copyright header template, a default LLM provider). Rather than editing `PluginSettings`, a
fork implements `core.config.ConfigPreset` (`@InternalApi`, EP `configPreset`):

```kotlin
class CompanyBConfigPreset : ConfigPreset {
    override val order: Int get() = 0   // lowest order wins; beats the base's no-op default
    override fun bambooBuildVariableName(): String = "BUILD_ARTIFACT_TAGS"
    override fun quickClipboardChips(): List<String> = listOf("chip.one", "chip.two", …)
    override fun defaultTargetBranch(): String = "develop"
    override fun defaultLlmProvider(): String? = "sourcegraph"
    // copyrightTemplate(): return null to decline (no placeholder text inserted) — a
    // preset returns null for anything it has no opinion on; the base's neutral default wins.
}
```

`core.settings.ConfigPresetSeeder` (base plugin, not your fork) applies these values **once
per install** and **per-field-guarded**: it only writes a field if it still holds the base
plugin's neutral default, so user edits and upgrade-time values are never clobbered, and a
value your preset stops supplying is never silently re-seeded from a stale stamp. An
install with no `ConfigPreset` (the base plugin alone) never stamps the seeded flag, so a
later fork install still seeds correctly.

Note `defaultLlmProvider()` is consumed by a **separate** seeder inside `:agent` (`:core`
cannot write to `AgentSettings`, an `:agent`-owned persistent state) — the mechanism is the
same one-shot-guarded shape, just split across the module boundary.

## Settings & credentials

- **`ConnectionSettings`** (app-level) holds service base URLs only (Jira/Bamboo/Bitbucket/
  Sonar/Sourcegraph/Anthropic) — all blank by default in the base plugin.
- **`PluginSettings`** holds tier-1 conventions (default branch, branch-name pattern, status
  names, commit format, clipboard chips, Bamboo build-variable name) with neutral defaults;
  your `ConfigPreset` seeds your company's values into it once, as above.
- **Secrets never live in settings XML or `plugin.xml`.** `core.auth.CredentialStore` wraps
  IntelliJ's `PasswordSafe`; every HTTP client resolves its token through it
  (`Authorization: Bearer <token>` for Jira/Bamboo/Bitbucket/Sonar, `Basic` for Nexus, `token`
  for Sourcegraph). A fork supplying its own auth scheme (SSO/SAML/custom) implements
  `core.auth.AuthProvider` (`@StableApi`, EP `authProvider`) rather than touching
  `CredentialStore` or hardcoding a header.
- **Settings UI:** pages live under *Tools → Accel*
  (`projectConfigurable id="workflow.orchestrator"` in the root `plugin.xml`). A fork adds its
  own page as a child by setting `parentId="workflow.orchestrator"` on its own
  `projectConfigurable` registration — no custom EP is needed on this side; the platform
  resolves the parent/child relationship automatically. This project's own Company Edition
  does exactly this (`CompanyBSettingsConfigurable`, registered in that repo's own fused
  `plugin.xml`).

## The LLM-provider story

### Before the provider seam (historical)

Provider choice was a single settings string, `AgentSettings.llmProvider`
(`"anthropic"` | `"sourcegraph"`). `agent/brain/BrainFactory.kt` (the agent chat brain) and
`core/ai/LlmBrainFactory.kt` (the non-agent text-generation path) each branched directly on that
string — there was no per-provider package and no registry. A separate EP,
`llmProviderAvailability` (`core.config.LlmProviderAvailability`), let a fork **grant** the
Sourcegraph path (`CompanyBLlmProviderAvailability.grantsSourcegraph() = true`); without a
grant, `resolveEffectiveProvider` coerced any configured provider to `"anthropic"`.

**Adding a genuinely new provider meant editing these branchy factories directly** — a
dozen call sites across `AgentService`/`AgentController` keyed off an
`isNativeAnthropicProvider()` check tied to the same hardcoded string. That was exactly the
"editing core" the golden rule tells you to avoid, and it was the one real gap in an otherwise
EP-driven fork story. It's now closed — see below.

### The provider seam (landed WS-1, 2026-07-07)

LLM providers are **plain Kotlin packages plus an internal registry** in `:core` — deliberately
not a `plugin.xml` extension point, because a company fork is expected to add or remove
providers freely, and a provider often carries no state a settings page needs to expose
generically. Spec: `docs/superpowers/specs/2026-07-07-provider-architecture-hardening.md`.

- One interface family, `core.ai.providers.LlmProviderFactory` (`core/ai/providers/LlmProviderFactory.kt`),
  and one plain object, `core.ai.providers.ProviderRegistry`, both `:core`. `ProviderRegistry.all`
  is a `listOf(...)` — not an `ExtensionPointName` — the single edit point for adding or removing
  a provider.
- **`SourcegraphProviderFactory`** (`core/ai/providers/SourcegraphProviderFactory.kt`) and
  **`AnthropicProviderFactory`** (`core/ai/providers/anthropic/AnthropicProviderFactory.kt`) are
  the two registered providers today. Each declares a `ProviderCapabilities` (native
  tool-calling? thinking? streaming shape? vision?) so callers can eventually adapt off
  declarations instead of a provider-name string compare (WS-1 defines the shape; WS-2 wires
  the first consumers).
- **Not yet fully co-located.** `AnthropicDirectBrain` (the native chat brain) and
  `AnthropicProviderFactory` live under `core/ai/providers/anthropic/`, but
  `AnthropicModelCatalog(Service)`, `AnthropicHttpClient`, `AnthropicTextBrain`, and
  `AnthropicNativeProtocol` still live at `core/ai/` — there is no module boundary inside
  `:core` forcing the move, so full co-location under `providers/anthropic/` is deferred to WS-2
  (done opportunistically when those files are next touched anyway). Deleting
  `core/ai/providers/anthropic/` today removes the factory and its registration but **not**
  those supporting classes.
- **Add a provider:** drop a new package implementing `LlmProviderFactory` + declaring its
  capabilities, append **one line** to `ProviderRegistry.all`. The settings dropdown
  (`AgentParentConfigurable`) already enumerates `ProviderRegistry.all`, so no settings-code
  change is needed for the entry itself. **Caveat (today, pre-WS-2/WS-3):** a third provider id
  will list and persist in the dropdown but silently coerce to Anthropic at construction —
  `resolveConfiguredFactory` (`core/ai/providers/LlmProviderFactory.kt`) still hardcodes a
  two-id coercion (`"sourcegraph"` survives only when granted; everything else, including your
  new id, coerces to `"anthropic"`). Adding a genuinely new provider today also requires
  generalizing that coercion, its `:agent` mirror `resolveEffectiveProvider`
  (`agent/brain/BrainFactory.kt`), and the equivalence pin between them — scheduled for
  WS-2/WS-3, not yet done.
- **Remove a provider (the compliance-fork recipe — full effect lands with the WS-2
  co-location above):** delete the provider's package under `core/ai/providers/<name>/`, remove
  its line from `ProviderRegistry.all`, rebuild. **Verify by absence**, in your own CI: a
  one-line grep/jar-check such as `! unzip -l dist.zip | grep -qi anthropic`. Until the WS-2
  co-location lands, an Anthropic-removing compliance fork must also delete the still-`core/ai/`
  supporting classes named above — check `ProviderLiteralWhitelistTest`'s KDoc
  (`konsist/…/ProviderLiteralWhitelistTest.kt`) for the current list of surviving couplings.
  This audit is the fork's to own; the base plugin does not (and will not) enforce fork-hygiene
  — forks may fiddle by design.
- **The legacy gate survives, on purpose, through WS-1.** `AgentService.isNativeAnthropicProvider()`
  is still live at the def plus exactly 4 surviving call sites — locate via
  `grep isNativeAnthropicProvider AgentService.kt` (currently: `selectModelCatalog`,
  `sharedCatalog` construction, resume `availableModels`, `nativeActive`); WS-2 deletes it once
  those sites migrate onto `ProviderRegistry.configured().isNative`. A behavioral pin
  (`ProviderEquivalencePinTest`) asserts the two gates never disagree in the meantime.

This is a deliberate departure from the EP pattern used everywhere else in this guide: no
overlay module, no `plugin.xml` registration, just a package you add or delete and one line in
a list you edit directly. Everything else in this guide (the `ConfigPreset`/`WorkflowConfig`/
tool-contribution EPs, the settings/credentials story, the merge workflow below) is unaffected
by this work — providers are purely an engine-internal (A-side) concern.

## Merging upstream cleanly

```bash
# one-time
git remote add upstream git@github.com:thenerdygeek/intellij-workflow-orchestrator.git

# each sync
git fetch upstream
git rebase upstream/main      # or: git merge upstream/main

# the agent module has a build-cache trap on suspend-signature changes — always
# re-run its tests without the cache after a rebase that touches :agent
./gradlew :agent:test --rerun --no-build-cache
./gradlew verifyPlugin
```

Because your changes live in your own overlay module(s), your own LLM-provider package(s), and
`plugin.xml` extension registrations, conflicts should be limited to `plugin.xml` extension
blocks, `settings.gradle.kts` (module list), and `gradle.properties` (version). If you find
yourself resolving conflicts inside `:core`/`:agent`/feature-module source files, that
customization belongs behind an extension point (or, for LLM providers, its own package) —
file an upstream request for a seam rather than continuing to edit core.

## What belongs upstream vs. in your fork

| In your fork | Upstream (open a PR/issue) |
|---|---|
| Company SSO/SAML, licensing, entitlement | New extension points / seams |
| Company server URLs, auth schemes, tier-1 convention values (via `ConfigPreset`) | Bug fixes, security fixes |
| Company-only tabs/tools/feature modules via EPs | Generally useful features |
| Company-only LLM providers, or removing ones you don't want (delete-the-package recipe) | New reference LLM providers useful to everyone (e.g. an OpenAI-compatible one) |

See [CONTRIBUTING.md](CONTRIBUTING.md) for upstream contribution mechanics.

---

## Appendix: the A-vs-B content manifest

This project itself went through exactly this split — an open engine ("A", this repository:
the root plugin + `:core`/`:agent`/reference-connector modules) plus a private company overlay
("B", a separate, non-public repository that consumes A via the composite-build pattern
described above). The split was originally prototyped in-tree via an add-on module
(`:plugin-b`, standing in for what a real two-repo split would look like) before the physical
separation completed; that module is retired now that B is its own self-hosting repository.
The table below records, per feature, which side it landed on and why — useful both as a
worked example of applying this guide's principles, and as a reference for anyone doing a
similar split. Rows marked **TBD** are not yet classified; do not treat their absence as a
decision.

| Feature | Home | Rationale |
|---|---|---|
| `:automation` (Docker-tag build/queue, drift detection, tag history) | **B** | Whole module carved to the company overlay (Phase 2a); self-hosted as a native subproject in B's own build; A ships none of it. |
| `:handover` (Jira closure, QA clipboard, copyright card UI) | **B**, except copyright year-logic (below) | Whole module carved to the company overlay (Phase 2b); self-hosted as a native subproject in B's own build. |
| Copyright **year-arithmetic logic** (`CopyrightFixService`) | **A** (`core/copyright`) | Generic date math, not a company convention — kept in `:core` even though the rest of `:handover` moved to B; B's copyright *card UI* binds to it at runtime. |
| Copyright **card UI** (the handover tab's copyright-fix card) | **B** | Presentation is part of the carved `:handover` module. |
| Bamboo integration — the branch→chainKey **resolution mechanism** (`ChainKeyResolver` EP + default impl) | **A** | A generic capability: "resolve which Bamboo chain builds this branch," independent of any one company's branching convention. |
| Bamboo — the **plan-per-branch convention** + the `bambooBuildVariableName` **value** (e.g. `"BUILD_ARTIFACT_TAGS"`) | **B** (via `ConfigPreset`) | The mechanism above is generic; *this specific* branch-naming convention and *this specific* build-variable name are one company's choice, seeded as a value, not built as code. |
| `ConfigPreset` **mechanism** (the EP + `ConfigPresetSeeder`'s one-shot/per-field-guard logic) | **A** (`core/config`, `core/settings`) | The seeding logic is generic infrastructure any fork can reuse. |
| `ConfigPreset` **values** (quick-clipboard chips' Docker entries, default branch `develop`, `bambooBuildVariableName`, default LLM provider, `epicLinkFieldId`, `requirePrTicketLink`) | **B** (`CompanyBConfigPreset`) | One company's conventions, supplied as data through the generic mechanism above. The last two fields were added by the Jira/PR practices carve — the base plugin ships both neutral (`epicLinkFieldId=""`, `requirePrTicketLink=false`). |
| `:sonar` module | **A** | Entire module is generic/clean — no company-specific coupling found. |
| Jira, Bitbucket/PR, Bamboo reference connectors (run-config parsing, PR dashboard, sprint/branching) | **A** | De-conventioned, configurable reference implementations for the supported stack; ship in A minus the Docker-specific pieces (below). |
| Agent engine (ReAct loop, `ContextManager`, sub-agents, plan mode, skills, monitor framework, JCEF chat UI, ~88 built-in tools) | **A** | The core value of the open engine; no company coupling. |
| LLM-provider seam itself (the engine, Sourcegraph + Anthropic-direct implementations) | **A** | Engine-level capability; per-company **credentials/keys** are a tier-1 *setting*, not owned by either side. |
| Personas — all 12 bundled personas, including `devops-engineer` | **A** | Generic role prompts (`agent/src/main/resources/agents/*.md`), all shipped by `:agent`, which A depends on directly. `devops-engineer` (Docker/Bamboo/Maven/AWS/CI-CD discovery) reads the same as the other 11 — verified against its full text, no company URL, build-variable name, or team convention is baked in. An earlier pass classified it as company-proprietary and split it into a separate row; that was aspirational, not actual — it was never B-exclusive, so this manifest folds it back into the generic-personas row rather than continue promising a split that doesn't exist. |
| `agentToolContributor` **mechanism** (the EP; tool registration/schema/lifecycle) | **A** | Generic extension mechanism; A retains ownership of the fat `AgentTool` type so B never imports `AgentService` directly. |
| Company-only agent tools contributed through `agentToolContributor` | **B** | Today the Company Edition registers only a placeholder no-op tool (`CompanyBToolContributor`) proving the mechanism; a real company fork would register its proprietary tools here. |
| `WorkflowConfig` **mechanism** (the EP; `baseUrl(service)` resolution) | **A** | Generic override point. |
| `WorkflowConfig` **values** (which URLs it resolves to) | Neither — **tier-1 setting** | URLs are user-supplied through Settings, not owned by A or B; `CompanyBWorkflowConfig` currently delegates identically to the base default and exists mainly to prove the override mechanism works. |

### Practice residuals — resolved

The classification above is the current state; every residual this section used to track is now
closed. The docker-tag carve (`449ab0709`/`487b982b5`/`85c6536d7`, plus the later dedicated carve
that removed the field itself) resolved the full gap:

- The `DockerTagsProvider` socket — **resolved**: it was dead code (zero callers) and is deleted,
  along with the `:bamboo` supertype/override that implemented it.
- The `WorkflowEvent` Docker-specific event field — **resolved**: renamed to the neutral
  `triggerPayloadJson` in A; a fork's own model is free to keep a Docker-specific field name on
  its own side.
- The `HttpFormPost` mention tied to Docker tag posting — **resolved**: KDoc anecdote neutralized
  to generic form-POST wording.
- The `RepoConfig` / `RepositoriesConfigurable` / `PluginSettings` Docker-specific field + UI,
  and `core/autodetect/AutoDetectOrchestrator.kt`'s `DOCKER_TAG_NAME` → field mapping — **fully
  carved out of `:core`.** `dockerTagKey` no longer exists anywhere in A. In its place, A exposes
  a generic `core.autodetect.AutoDetectConstantsSink` extension point
  (`@InternalApi`, EP `autoDetectConstantsSink`): after every auto-detect pass, A broadcasts the
  raw detected Bamboo-plan constants map (`PROJECT_KEY`, `PLAN_KEY`, and whatever other
  bamboo-specs build variables the plan declares) to every registered sink — A itself keeps no
  opinion on which keys matter, and ships zero sinks (the broadcast is a no-op alone). A fork that
  cares about a specific build-variable key (a Docker tag name, or anything else) registers a
  sink, and owns its own settings store, settings UI, and any migration entirely on its own side.

Two related company-practice residuals outside the Docker rule, reconciled the same pass: Jira's
`issueType`→branch-prefix vocabulary and the `startWork` status name both **ride A's generic
defaults** (`PluginSettings.issueTypeToPrefixMap`, `ticketTransitionDefaultStartWorkStatusName`),
which already reproduce the company's mapping out of the box. Neither gets a `ConfigPreset`
override — that would need a new `:core` interface method for a mapping the default already
covers, so preset-overridability of these two fields is an explicitly deferred follow-up, not a
gap in the current split.

A live audit of the rest of the codebase against this manifest would still plausibly surface more
rows; treat this table as a living checklist to extend, not a final, exhaustively-verified
inventory.
