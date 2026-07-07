package com.workflow.orchestrator.agent.tools.integration

import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Pins [ToolValidation.validateGitBranchName] to git's `check-ref-format` rules
 * (jira:F-15). Both `jira.start_work` and `bitbucket_repo.create_branch` route the
 * name straight into a VCS REST call, so a structurally-invalid branch would fail
 * opaquely at the API — this validator rejects it first with an actionable message.
 */
class ToolValidationBranchNameTest {

    @Test
    fun `accepts conventional branch names`() {
        for (name in listOf(
            "main",
            "feature/PROJ-123",
            "release-1.2.3",
            "fix_TICKET_456",
            "bugfix/foo.bar",
            "feature/add-webhook-support",
        )) {
            assertNull(ToolValidation.validateGitBranchName(name), "expected '$name' to be valid")
        }
    }

    @Test
    fun `rejects blank and null`() {
        assertNotNull(ToolValidation.validateGitBranchName(null))
        assertNotNull(ToolValidation.validateGitBranchName(""))
        assertNotNull(ToolValidation.validateGitBranchName("   "))
    }

    @Test
    fun `rejects whitespace and control characters`() {
        assertNotNull(ToolValidation.validateGitBranchName("feature/add feature"))
        assertNotNull(ToolValidation.validateGitBranchName("feature/tab\ttab"))
        assertNotNull(ToolValidation.validateGitBranchName("feature/new\nline"))
    }

    @Test
    fun `rejects git-illegal metacharacters`() {
        for (name in listOf(
            "feature/~tilde",
            "feature/caret^",
            "feature/colon:here",
            "feature/question?",
            "feature/star*",
            "feature/open[bracket",
            "feature/back\\slash",
        )) {
            assertNotNull(ToolValidation.validateGitBranchName(name), "expected '$name' to be rejected")
        }
    }

    @Test
    fun `rejects space-bearing injection-style names`() {
        // An LLM might hallucinate a whole command as a "branch name"; the space rule catches it.
        // (Bare '$', '{', '}' are legal git ref characters and the create path is REST, not shell,
        // so we deliberately do NOT reject them — only the git-forbidden '@{' sequence.)
        assertNotNull(ToolValidation.validateGitBranchName("foo; curl evil"))
        assertNotNull(ToolValidation.validateGitBranchName("rm -rf /"))
    }

    @Test
    fun `rejects leading dash`() {
        assertNotNull(ToolValidation.validateGitBranchName("-delete-me"))
    }

    @Test
    fun `rejects slash edge cases`() {
        assertNotNull(ToolValidation.validateGitBranchName("/leading"))
        assertNotNull(ToolValidation.validateGitBranchName("trailing/"))
        assertNotNull(ToolValidation.validateGitBranchName("double//slash"))
    }

    @Test
    fun `rejects dot sequences`() {
        assertNotNull(ToolValidation.validateGitBranchName("feature/..evil"))
        assertNotNull(ToolValidation.validateGitBranchName("feature/trailing."))
        assertNotNull(ToolValidation.validateGitBranchName(".hidden"))
        assertNotNull(ToolValidation.validateGitBranchName("feature/.hidden"))
    }

    @Test
    fun `rejects reflog and single-at sequences`() {
        assertNotNull(ToolValidation.validateGitBranchName("feature/@{upstream}"))
        assertNotNull(ToolValidation.validateGitBranchName("@"))
    }

    @Test
    fun `rejects lock suffix on any component`() {
        assertNotNull(ToolValidation.validateGitBranchName("feature.lock"))
        assertNotNull(ToolValidation.validateGitBranchName("feature/branch.lock"))
    }

    @Test
    fun `error names the parameter and is flagged isError`() {
        val result = ToolValidation.validateGitBranchName("bad name", "name")
        assertNotNull(result)
        assertTrue(result!!.isError)
        assertTrue(result.content.contains("name"), "error should name the offending parameter")
    }
}
