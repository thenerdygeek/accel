package com.workflow.orchestrator.agent.tools.framework.endpoints

/**
 * Pure-function `.http` block renderer. One discovered endpoint in,
 * one `.http` file block out. Stays JetBrains-HTTP-Client-compatible:
 *
 *   ### <human label>
 *   <METHOD> <url>
 *   Content-Type: application/json   (only if body present)
 *
 *   <body>                           (only if body present)
 */
internal fun renderHttpBlock(
    handlerId: String,
    method: String,
    url: String,
    bodyPlaceholder: String?,
): String = buildString {
    appendLine("### $handlerId")
    append("$method $url")
    if (bodyPlaceholder != null) {
        appendLine()
        appendLine("Content-Type: application/json")
        appendLine()
        append(bodyPlaceholder)
    }
    appendLine()
}
