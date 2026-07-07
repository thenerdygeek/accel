package com.workflow.orchestrator.core.util

/**
 * Environment sanitisation shared by every process the plugin launches (Maven builds, custom
 * pre-commit checks). Strips variables whose name looks like a secret so tokens/keys are not leaked
 * into a child process's environment.
 */
object ProcessEnvironment {

    private val SENSITIVE = Regex(
        "(?i).*(TOKEN|KEY|SECRET|PASSWORD|CREDENTIAL|AWS_|GITHUB_|GITLAB_|NPM_|DOCKER_).*"
    )

    /** The current process environment with secret-looking entries removed. */
    fun sanitized(): Map<String, String> =
        System.getenv().filterKeys { !SENSITIVE.matches(it) }
}
