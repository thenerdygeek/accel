package com.workflow.orchestrator.agent.loop

import com.workflow.orchestrator.agent.tools.builtin.BackgroundProcessTool
import com.workflow.orchestrator.agent.tools.builtin.RunCommandTool
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/**
 * Carries the executing tool call's session id (always) and — for streaming tools —
 * its tool-call id + session id to the `RunCommandTool` / `BackgroundProcessTool`
 * readers, via the coroutine context rather than bare [ThreadLocal] mutation
 * (agent:F-28).
 *
 * The ids were previously propagated with `ThreadLocal.set()` / `.remove()` wrapped
 * around `tool.execute(...)`. That is unsafe under structured concurrency: a `suspend`
 * tool that dispatches its own work (`withContext(Dispatchers.IO)`, `async`, a
 * background-executor job, …) resumes on a *different* pool thread that never saw the
 * `set()`, so `currentToolCallId.get()` returned null there — streaming chunks were then
 * keyed under a synthetic fallback id and the UI terminal found nothing. [asContextElement]
 * fixes this: the value rides in the coroutine context, is installed onto whatever thread
 * the coroutine (and its children) run on, and is restored on every suspension — no manual
 * cleanup. The `ThreadLocal`s remain only as the per-thread storage the element manages, so
 * the many `.get()` readers (several of them in non-suspend helpers) are unchanged.
 */
object AgentToolCallScope {

    /**
     * Builds the coroutine context that carries the tool-call ids. Pure — no side effects
     * until the returned context is installed via [withContext]. `streaming` mirrors
     * `toolName in AgentLoop.STREAMING_TOOLS`: only streaming tools additionally carry the
     * tool-call id + session id that `RunCommandTool`/`SonarTool`/the runtime-exec family read.
     */
    fun context(sessionId: String?, toolCallId: String?, streaming: Boolean): CoroutineContext {
        var ctx: CoroutineContext = BackgroundProcessTool.currentSessionId.asContextElement(sessionId)
        if (streaming) {
            ctx = ctx +
                RunCommandTool.currentToolCallId.asContextElement(toolCallId) +
                RunCommandTool.currentSessionId.asContextElement(sessionId)
        }
        return ctx
    }

    /** Runs [block] with the tool-call ids installed in the coroutine context. */
    suspend fun <T> runWith(
        sessionId: String?,
        toolCallId: String?,
        streaming: Boolean,
        block: suspend () -> T,
    ): T = withContext(context(sessionId, toolCallId, streaming)) { block() }
}
