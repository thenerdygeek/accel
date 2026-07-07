# Data Flow Diagrams

## 1. Ticket to Build to Quality (Daily Developer Loop)

The core workflow: pick a ticket, write code, push, wait for build, check quality.

```mermaid
sequenceDiagram
    participant Dev as Developer
    participant Sprint as Sprint Tab
    participant Jira as Jira Server
    participant Git as Git (Local)
    participant BB as Bitbucket Server
    participant Build as Build Tab
    participant Bamboo as Bamboo Server
    participant Quality as Quality Tab
    participant Sonar as SonarQube Server

    Dev->>Sprint: Select ticket PROJ-123
    Sprint->>Jira: GET /rest/agile/1.0/.../issue
    Jira-->>Sprint: Ticket details
    Dev->>Sprint: Click "Start Work"
    Sprint->>BB: Create branch feature/PROJ-123-description
    BB-->>Sprint: Branch created
    Sprint->>Jira: POST /transitions (In Progress)
    Sprint->>Git: GitBrancher.checkoutNewBranch()

    Note over Dev: Developer writes code...

    Dev->>Git: Commit with prefix "PROJ-123: ..."
    Dev->>Git: Push to Bitbucket

    Note over Bamboo: CI build triggered by push

    Bamboo-->>Build: Polling detects new build
    Build->>Build: EventBus.emit(BuildFinished)

    Bamboo->>Sonar: SonarQube analysis runs
    Sonar-->>Quality: Quality data available
    Quality->>Sonar: GET /api/measures/component_tree
    Quality->>Quality: EventBus.emit(QualityGateResult)
    Quality->>Quality: EventBus.emit(CoverageUpdated)
```

## 2. Health Check to Commit Flow (Pre-Commit Gates)

The sequence of checks that run before a commit is allowed.

```mermaid
sequenceDiagram
    participant Dev as Developer
    participant VCS as VcsCheckinHandler
    participant HC as HealthCheckService
    participant Maven as Maven Runner
    participant Copy as Copyright Enforcer
    participant Sonar as SonarQube
    participant CVE as CVE Checker
    participant EB as EventBus

    Dev->>VCS: Click "Commit"
    VCS->>HC: runHealthChecks()
    HC->>EB: emit(HealthCheckStarted)

    par Parallel checks
        HC->>Maven: Incremental compile (changed modules)
        Maven-->>HC: compile result
    and
        HC->>Maven: Run tests (changed modules)
        Maven-->>HC: test result
    and
        HC->>Copy: Check copyright headers
        Copy-->>HC: copyright result
    and
        HC->>Sonar: GET quality gate status
        Sonar-->>HC: gate result
    and
        HC->>CVE: Scan pom.xml for vulnerabilities
        CVE-->>HC: CVE result
    end

    alt All checks pass
        HC->>EB: emit(HealthCheckFinished(passed=true))
        HC-->>VCS: Allow commit
        VCS-->>Dev: Commit succeeds
    else Any check fails
        HC->>EB: emit(HealthCheckFinished(passed=false))
        HC-->>VCS: Block commit with details
        VCS-->>Dev: Show failure dialog
    end
```

## 3. Branch Change to Active Ticket Sync Flow

How switching branches automatically updates the active ticket across the plugin.

```mermaid
flowchart TD
    A["Git branch change<br/>(checkout, pull, merge)"] --> B["BranchChangedEventEmitter<br/>(:core, git4idea BranchChangeListener)"]
    B --> C["EventBus.emit<br/>(BranchChanged)"]

    C --> D["ActiveTicketService<br/>(:jira)"]
    D --> E{"Branch matches<br/>ticket pattern?<br/>e.g. feature/PROJ-123-*"}

    E -->|Yes| F["Extract ticket ID<br/>PROJ-123"]
    E -->|No| G["Clear active ticket"]

    F --> H["Jira API: GET ticket details"]
    H --> I["Update PluginSettings<br/>activeTicketId + activeTicketSummary"]
    I --> J["EventBus.emit<br/>(TicketChanged)"]

    J --> K["Status Bar Widget<br/>updates display"]
    J --> L["Sprint Tab<br/>highlights active ticket"]
    J --> M["Commit Prefix Service<br/>updates prefix"]
    J --> N["Build Tab<br/>filters to relevant plan"]

    G --> O["Clear PluginSettings"]
    O --> K

    style A fill:#264f78,stroke:#569cd6,color:#d4d4d4
    style C fill:#c47e1a,stroke:#dcdcaa,color:#1e1e1e
    style J fill:#c47e1a,stroke:#dcdcaa,color:#1e1e1e
    style K fill:#2d4a22,stroke:#6a9955,color:#d4d4d4
    style L fill:#2d4a22,stroke:#6a9955,color:#d4d4d4
    style M fill:#2d4a22,stroke:#6a9955,color:#d4d4d4
    style N fill:#2d4a22,stroke:#6a9955,color:#d4d4d4
```

## 4. Cross-Tab Branch Awareness Flow

How PR selection propagates context to Quality and Build tabs.

```mermaid
flowchart LR
    subgraph PR Tab
        PRS["PR Selected<br/>PR #42"]
    end

    PRS -->|"EventBus.emit<br/>(PrSelected)"| EB["EventBus"]

    EB --> QT["Quality Tab"]
    EB --> BT["Build Tab"]

    subgraph Quality Tab Response
        QT --> Q1["Filter Sonar issues<br/>to PR branch"]
        QT --> Q2["Show coverage diff<br/>for PR changes"]
    end

    subgraph Build Tab Response
        BT --> B1["Filter builds<br/>to PR branch"]
        BT --> B2["Highlight PR build<br/>in dashboard"]
    end

    subgraph Build Events
        BF["BuildFinished event"]
    end

    BF -->|"EventBus"| QT2["Quality Tab"]
    QT2 --> QR["Refresh quality data<br/>after build completes"]

    style EB fill:#c47e1a,stroke:#dcdcaa,color:#1e1e1e
    style PRS fill:#264f78,stroke:#569cd6,color:#d4d4d4
    style BF fill:#264f78,stroke:#569cd6,color:#d4d4d4
```

## 5. Agent ReAct Loop Flow

How the AI coding agent processes user messages through the ReAct (Reason + Act) loop.

```mermaid
sequenceDiagram
    participant User as Developer
    participant UI as Agent Tab (JCEF)
    participant CS as ConversationSession
    participant SA as SingleAgentSession
    participant LLM as Sourcegraph LLM
    participant TR as ToolRegistry
    participant EB as EventBus

    User->>UI: Type message
    UI->>CS: submitMessage(text)
    CS->>SA: execute(userMessage)
    CS->>EB: emit(AgentTaskStarted)

    loop ReAct Loop (max 50 iterations)
        SA->>LLM: POST /.api/llm/chat/completions
        LLM-->>SA: Response (text + optional tool call)

        alt Tool call requested
            SA->>TR: execute(toolName, args)
            TR-->>SA: ToolResult (data + summary)
            Note over SA: Feed result back into conversation
        else Truncated tool call (finishReason=length)
            SA->>SA: Validate JSON of tool call
            alt Invalid JSON
                SA->>LLM: Retry with smaller operation request
            else Valid JSON
                SA->>TR: execute(toolName, args)
            end
        else No tool call (final answer)
            SA-->>CS: AgentResult(response)
        end
    end

    CS->>EB: emit(AgentTaskCompleted)
    CS->>UI: Stream response to chat panel
    UI->>User: Display formatted response
```

## 6. Agent Delegation Flow

How the `delegate_task` tool spawns a scoped `WorkerSession` for subtask execution.

```mermaid
sequenceDiagram
    participant SA as SingleAgentSession<br/>(Parent)
    participant DT as delegate_task Tool
    participant WS as WorkerSession<br/>(Child)
    participant LLM as Sourcegraph LLM
    participant TR as ToolRegistry
    participant EB as EventBus

    SA->>DT: execute(description, context)
    DT->>WS: spawn(description, toolSubset)
    EB->>EB: emit(AgentWorkerProgress)

    loop Scoped ReAct Loop (max 10 iterations)
        WS->>LLM: POST /.api/llm/chat/completions
        LLM-->>WS: Response + tool call
        WS->>TR: execute(tool, args)
        TR-->>WS: ToolResult
        EB->>EB: emit(AgentWorkerProgress)
    end

    WS-->>DT: WorkerResult(summary)
    DT-->>SA: ToolResult(workerSummary)
    Note over SA: Parent continues with worker result
```

## 7. Agent Plan Lifecycle Flow

How plans are created, approved, persisted, and tracked through execution.

```mermaid
flowchart TD
    A["LLM calls create_plan tool"] --> B["PlanManager creates plan.json"]
    B --> C["planAnchor added to conversation context"]
    B --> D["Plan editor tab opened (FileEditor + JBCefBrowser)"]
    B --> E["Plan card shown in JCEF chat"]

    E --> F{"User action"}
    F -->|Approve| G["suspendCancellableCoroutine resumes"]
    F -->|Revise| H["Edit instructions fed back to LLM"]
    H --> A

    G --> I["Agent executes plan steps"]

    I --> J["LLM calls update_plan_step"]
    J --> K["plan.json updated on disk"]
    J --> L["Plan card UI updates (step status icons)"]
    J --> M["Editor tab refreshes"]

    style A fill:#4a2d6b,stroke:#b07ed6,color:#d4d4d4
    style G fill:#2d4a22,stroke:#6a9955,color:#d4d4d4
    style K fill:#264f78,stroke:#569cd6,color:#d4d4d4
```

## 8. Skill Activation Flow

How skills are discovered, activated, and injected into the agent conversation context.

```mermaid
flowchart LR
    subgraph Activation
        A["/command or LLM auto-trigger"]
    end

    A --> B["SkillRegistry.lookup(name)"]
    B --> C["SkillManager.activate(skill)"]
    C --> D["Load SKILL.md file"]
    D --> E["skillAnchor injected into conversation"]
    E --> F["Skill banner shown in JCEF UI"]

    subgraph "During Session"
        F --> G["Agent sees skill instructions in context"]
        G --> H["Agent follows skill-specific behavior"]
    end

    F --> I["User dismisses banner"]
    I --> J["SkillManager.deactivate()"]
    J --> K["skillAnchor removed from context"]

    style A fill:#264f78,stroke:#569cd6,color:#d4d4d4
    style E fill:#c47e1a,stroke:#dcdcaa,color:#1e1e1e
    style F fill:#4a2d6b,stroke:#b07ed6,color:#d4d4d4
```
