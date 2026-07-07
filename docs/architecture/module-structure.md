# Module Structure

## Module Dependency Diagram

```mermaid
graph TD
    root["<b>:root</b><br/>Plugin Shell<br/><i>plugin.xml, build config</i>"]
    core["<b>:core</b><br/>Shared Infrastructure<br/><i>auth, HTTP, events, settings, UI shell</i>"]
    jira["<b>:jira</b><br/>Sprint & Tickets<br/><i>dashboard, branching, time tracking</i>"]
    bamboo["<b>:bamboo</b><br/>CI Builds<br/><i>dashboard, polling, CVE remediation</i>"]
    sonar["<b>:sonar</b><br/>Code Quality<br/><i>coverage, issues, gutter markers</i>"]
    pr["<b>:pullrequest</b><br/>Pull Requests<br/><i>PR dashboard, creation, review</i>"]
    agent["<b>:agent</b><br/>AI Coding Agent<br/><i>ReAct loop, tool registry, JCEF chat UI</i>"]
    document["<b>:document</b><br/>Document Extraction<br/><i>PDF/Office/HTML &rarr; markdown</i>"]
    web["<b>:web</b><br/>Web Tools<br/><i>fetch, search, approval gate</i>"]
    mock["<b>:mock-server</b><br/>Test Support<br/><i>mock API responses for testing</i>"]

    root --> core
    root --> jira
    root --> bamboo
    root --> sonar
    root --> pr
    root --> agent
    root --> web

    jira --> core
    bamboo --> core
    sonar --> core
    pr --> core
    web --> core
    document --> core
    agent --> core
    agent -.->|"DocumentExtraction<br/>(exception)"| document

    style core fill:#264f78,stroke:#569cd6,color:#d4d4d4
    style jira fill:#2d4a22,stroke:#6a9955,color:#d4d4d4
    style bamboo fill:#2d4a22,stroke:#6a9955,color:#d4d4d4
    style sonar fill:#2d4a22,stroke:#6a9955,color:#d4d4d4
    style pr fill:#2d4a22,stroke:#6a9955,color:#d4d4d4
    style web fill:#2d4a22,stroke:#6a9955,color:#d4d4d4
    style document fill:#2d4a22,stroke:#6a9955,color:#d4d4d4
    style agent fill:#4a2d6b,stroke:#b07ed6,color:#d4d4d4
    style root fill:#4e3a24,stroke:#ce9178,color:#d4d4d4
    style mock fill:#3b3b3b,stroke:#808080,color:#d4d4d4
```

## Module Responsibilities

| Module | Responsibility |
|---|---|
| `:core` | Shared infrastructure: authentication, HTTP client factory, event bus, plugin settings, tool window shell, onboarding, notifications, the internal LLM provider seam, and service interfaces |
| `:jira` | Sprint dashboard (scrum + kanban), Start Work flow, branch creation, commit prefix injection, time tracking, and Jira ticket operations |
| `:bamboo` | Build dashboard with stage list and log viewer, background build polling, build status bar widget, project tree badges, and CVE remediation |
| `:sonar` | Quality tab (overview, issues, coverage), severity-coded gutter markers, ExternalAnnotator for inline warnings, editor banners, and coverage badges |
| `:pullrequest` | PR dashboard with list and detail views, PR creation via Bitbucket API, and PR status tracking |
| `:agent` | AI coding agent with a ReAct loop, a tool registry across file/shell/web/document/IDE categories, a dual LLM provider (Sourcegraph Cody or native Anthropic) built via the `:core` provider seam, LLM-controlled delegation (`delegate_task` spawning `WorkerSession`), an interactive JCEF chat UI, plan mode, skills, cross-session auto-memory, and budget-enforced context compression. First module to use JCEF (embedded Chromium). |
| `:document` | Binary/document text extraction (PDF, Office, HTML) via Tika, POI, and PDFBox, rendered to markdown for the agent's document-reading tool |
| `:web` | Web-fetch and web-search tools for the agent, with an approval gate, allowlist editor, egress filtering, and audit log |
| `:mock-server` | Mock Sourcegraph / Bitbucket / Anthropic servers for integration testing without live backends |
| `:konsist` | Konsist architecture tests (module boundaries, layering, plugin-split contracts) run in CI |
| `:variant-example` | A worked example that composes this repo's own modules into a single standalone plugin ZIP, demonstrating the fork/specialization packaging model |

## Dependency Rules

### Primary Rule
**Feature modules depend ONLY on `:core`, never on each other.**

All cross-module communication flows through the `EventBus` (a Kotlin `SharedFlow` in `:core`). If module A needs to react to something in module B, module B emits a `WorkflowEvent` and module A subscribes.

### Known Exception
`:agent` depends on `:document` because it reuses the document-extraction pipeline (PDF/Office/HTML → markdown) that backs its document-reading tool. This is a deliberate trade-off to avoid duplicating the extraction code; `:document` itself depends only on `:core`.

### Module Layering
Every feature module follows a consistent internal structure:

```
module/
  api/        -- HTTP client + DTOs (kotlinx.serialization)
  service/    -- Business logic (suspend functions, testable with mocks)
  ui/         -- Tool window panels, actions, gutter icons (IntelliJ UI DSL v2)
  listeners/  -- IDE event listeners (lightweight, delegate to services)
```

## Extension Points

The plugin defines custom extension points in `:core` for modular tab and feature registration:

| Extension Point | Interface | Purpose |
|---|---|---|
| `com.workflow.orchestrator.tabProvider` | `WorkflowTabProvider` | Register tool window tabs from feature modules (Sprint, Build, PR, Quality) |
| `com.workflow.orchestrator.connectionTester` | `ConnectionTester` | Register per-service connection test implementations (Jira, Bamboo, SonarQube, Bitbucket, Sourcegraph) |
| `com.workflow.orchestrator.healthCheck` | `HealthCheckContributor` | Register health check steps (Maven compile, tests, copyright, Sonar gate, CVE) |
| `com.workflow.orchestrator.statusBarWidget` | `WorkflowWidgetProvider` | Register status bar widgets (ticket, build, queue) |
| `com.workflow.orchestrator.settingsContributor` | `SettingsContributor` | Register settings sub-pages from feature modules |

All extension points are declared in `:core`'s `plugin.xml` and implemented by feature modules in their respective `plugin-*.xml` configuration files.

## Extension-Point Glue Folders

Several IntelliJ extension-point integrations live in folders that are neither `api/`, `service/`, `ui/`, nor `listeners/`:

| Folder | Purpose |
|---|---|
| `vcs/` | VCS checkin handler factories (pre/post-commit hooks) |
| `search/` | Search-everywhere contributors |
| `tasks/` | IntelliJ Tasks plugin integration (task repository) |
| `run/` | Run-configuration state and before-run providers |
| `settings/` | `SearchableConfigurable` settings pages |

**Rule:** These glue folders must delegate all HTTP and business logic to the module's `service/` layer. They must not instantiate `ApiClient` classes, create `OkHttpClient` instances, or call `runBlocking` in Swing callbacks.

**Phase 2 enforcement (2026-04-24):** The Phase 2 audit (`docs/architecture/phase2-violations-audit.md`) found and fixed violations in `:jira` (`vcs/`, `search/`, `tasks/`, `settings/`) and `:bamboo` (`run/`). After Phase 2:

- All Jira HTTP goes through `HttpClientFactory.clientFor(ServiceType.JIRA)` (shared pool, retry, auth interceptor).
- Phase 3 caching installs a cache interceptor at `HttpClientFactory`, which then covers all call sites without further changes.

## Cross-Module Communication

```mermaid
flowchart LR
    subgraph Emitters
        J[":jira"]
        B[":bamboo"]
        S[":sonar"]
        P[":pullrequest"]
        CO[":core"]
        AG[":agent"]
    end

    EB["EventBus<br/>(SharedFlow)"]

    subgraph Consumers
        J2[":jira"]
        B2[":bamboo"]
        S2[":sonar"]
        P2[":pullrequest"]
        AG2[":agent"]
        UI["Status Bar<br/>Widgets"]
    end

    J -->|TicketChanged| EB
    B -->|BuildFinished<br/>BuildLogReady| EB
    S -->|QualityGateResult| EB
    P -->|PullRequestCreated<br/>PullRequestMerged<br/>PrSelected| EB
    CO -->|BranchChanged<br/>HealthCheckStarted<br/>HealthCheckFinished| EB
    AG -->|AgentTaskStarted<br/>AgentTaskCompleted<br/>AgentTaskFailed<br/>AgentWorkerProgress| EB

    EB --> J2
    EB --> B2
    EB --> S2
    EB --> P2
    EB --> AG2
    EB --> UI

    style EB fill:#c47e1a,stroke:#dcdcaa,color:#1e1e1e
```
