# Accel — IntelliJ Plugin

Plugin ID: `com.workflow.orchestrator.plugin` | Kotlin 2.1.10 | IntelliJ Platform 2025.1+

Accel eliminates context-switching between Jira, Bamboo, SonarQube, and
Bitbucket by consolidating sprint management, CI builds, code-quality feedback, and pull
requests into a single "Workflow" tool window inside IntelliJ IDEA, alongside an embedded
ReAct coding agent. The agent runs against a dual LLM-provider seam — it can talk to a
Sourcegraph Cody Enterprise instance **or** call the native Anthropic API directly — and
ships with file, shell, web-fetch/web-search, and document-reading tools, plan mode,
skills, and sub-agents.

## Requirements

- **IntelliJ IDEA 2025.1+** (Ultimate is recommended; some integrations rely on
  bundled Ultimate plugins such as Spring and Database).
- **JDK 21** (selected automatically by the Gradle toolchain).
- An **LLM provider** for the agent and AI features: either access to a Sourcegraph Cody
  Enterprise instance or a native Anthropic API key. Configure one in Settings.
- **Self-hosted service endpoints** for the integrations you use: Atlassian Jira, Bamboo,
  and Bitbucket (Server / Data Center), SonarQube Server, and (optionally) a Sonatype
  Nexus Docker registry. The plugin is a thin client; it does not host these services.

## Build & Run

```bash
./gradlew buildPlugin        # build the installable ZIP → build/distributions/
./gradlew verifyPlugin       # check IntelliJ Platform API compatibility
./gradlew runIde             # launch a sandbox IDE with the plugin loaded
./gradlew :<module>:test     # run one module's tests (e.g. :core, :agent, :jira)
```

Install a built ZIP via **Settings → Plugins → ⚙ → Install Plugin from Disk…**, then
restart the IDE.

## Configuration

Settings live under **Settings → Tools → Accel** (Connections, Workflow
Mapping, Advanced). Credentials (tokens, passwords) are stored in the OS keychain via
IntelliJ's `PasswordSafe` and are never written to plain XML.

## Modules

The plugin is a modular monolith of 11 Gradle submodules. Feature modules depend **only on
`:core`** and communicate across module boundaries through an `EventBus`
(`SharedFlow<WorkflowEvent>`) — never by importing each other. Within a module, code is
layered `api/ → service/ → ui/ → listeners/`.

| Module | Purpose |
|---|---|
| `:core` | Shared infrastructure: auth, HTTP client factory, settings, event bus, polling, tool-window shell, onboarding, PSI context, AI commit messages, and the internal LLM provider seam |
| `:jira` | Sprint dashboard, Start Work / branch creation, commit-prefix injection, and time tracking |
| `:bamboo` | Build dashboard, background build polling, log parsing, and CVE remediation |
| `:sonar` | Coverage gutter markers, `ExternalAnnotator` inline warnings, quality tab, and fix intentions |
| `:pullrequest` | PR dashboard, creation and merge via the Bitbucket API |
| `:agent` | Embedded ReAct coding agent: dual LLM provider (Sourcegraph Cody / native Anthropic), tool registry, plan mode, skills, sub-agents, context management, and a JCEF-based chat UI |
| `:document` | Binary/document text extraction (PDF, Office, HTML) via Tika/POI/PDFBox, backing the agent's document-reading tool |
| `:web` | Web-fetch and web-search tools for the agent, with an approval gate, allowlist, egress filtering, and audit log |
| `:mock-server` | Mock Sourcegraph / Bitbucket / Anthropic servers so the plugin can run and be tested without live corporate backends |
| `:konsist` | Konsist architecture tests (module boundaries, layering, plugin-split contracts) enforced in CI |
| `:variant-example` | A worked example that composes this repo's own modules into a single standalone plugin ZIP, demonstrating the fork/specialization packaging model |

## Forking & Contributing

This repository is the **public core**. Company- or deployment-specific work belongs in a
fork — see [FORKING.md](FORKING.md) for the public-core / company-fork model and the
composite-build packaging pattern. To contribute to the public core, read
[CONTRIBUTING.md](CONTRIBUTING.md) and the engineering reference in [CLAUDE.md](CLAUDE.md).

## License

Distributed under the Apache License 2.0 (see [LICENSE](LICENSE)). Third-party attribution
notices are aggregated in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
