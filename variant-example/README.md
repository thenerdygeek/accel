# `:variant-example` — in-repo composite-of-self worked example

A **standalone, installable** plugin ZIP that composes this repo's **own modules only** into
one fused artifact — the in-repo proof that the "second root" packaging pattern (see
[FORKING.md](../FORKING.md), "A worked example: composing a standalone fork via Gradle composite
build") actually builds, before a downstream fork wires the identical composition across an
`includeBuild` repository boundary. This is a demonstration module, not a shipped product edition.

- every root plugin module — `:core`, `:agent`, `:jira`, `:bamboo`, `:sonar`, `:pullrequest`,
  `:web` (and `:document`, pulled transitively via `:agent`);
- **no** company-only modules (`:automation`/`:handover`) and **no** `companyb/*` overlay —
  those live in the separate, private Company Edition repository (see FORKING.md).

| | |
|---|---|
| Plugin id | `com.workflow.orchestrator.example` |
| Display name | Accel - Example Variant |
| Version | same as root (`gradle.properties` → `pluginVersion`) |
| Build | `./gradlew :variant-example:buildPlugin` → `variant-example/build/distributions/*.zip` |

## ⚠ MUTUAL EXCLUSION — install EXACTLY ONE Accel plugin per IDE

This variant **re-registers** the base plugin's identical `@State` storages
(`WorkflowAiSettings`/`workflow-ai.xml`, `PluginSettings`, `ConnectionSettings`, `AgentSettings`),
the tool-window id `"Workflow"`, ~all of its services, and its extension points. It therefore
**cannot be installed alongside** the base **Accel** plugin
(`com.workflow.orchestrator.plugin`).

Installing this variant together with the base plugin causes duplicate-registration failures at
load. The constraint is **not tooling-enforced** — the operator must install only one. On-disk
settings and PasswordSafe keys are shared with the base plugin by design (same storage keys), so
switching between editions preserves configuration.

## How it is built (packaging notes for maintainers)

This subproject is a **second root**: like the root project it applies the full
`org.jetbrains.intellij.platform` plugin and composes A's own module set into one fused plugin
via `intellijPlatformComposedJar`. It has **no `<depends>` on the base plugin** and no parent
classloader.

- **Transitive composition.** This variant is standalone — no `<depends>` on the base plugin, so
  no parent classloader to resolve `:core`/okhttp/etc. from at runtime. It must bundle the
  **full transitive** module set into one classloader, exactly the way the root plugin does, or
  it would `NoClassDefFoundError` on `:core` at runtime. This is also how the actual Company
  Edition packages itself — it's a standalone composite build (see FORKING.md), not the
  shared-classloader add-on shape the now-retired in-tree `:plugin-b` module used, so it needs
  the same full transitive composition this variant demonstrates, plus its own overlay classes
  on top.
- **Descriptor.** `src/main/resources/META-INF/plugin.xml` is the root descriptor's full
  `<extensions>` body **unchanged** (this variant composes exactly the root's own module set, so
  there is nothing to add or remove), under this variant's own `<id>`, and **without** the
  `<depends>` on the base plugin.
- **No overlay classes, no sqlite.** Unlike the Company Edition, this variant has no source of its
  own and no `:automation` module, so it needs neither compileOnly `kotlinx.*` deps nor the
  trimmed sqlite-jdbc jar.

## Gates

`:variant-example:buildPlugin` + `verifyPluginStructure` + a jar-content smoke (the ZIP must
contain the core/agent/jira/bamboo/sonar/pullrequest classes **and** the runtime libraries such as
okhttp, and must **not** contain any `companyb` class or a fork-specific value like a hardcoded
Bamboo build-variable name. The Marketplace **Plugin Verifier** (`verifyPlugin`) is disabled for
this variant — composed second-root plugins trip verifier checks that assume a single, Marketplace-published descriptor, the same reason it's disabled for the Company Edition's own build.
