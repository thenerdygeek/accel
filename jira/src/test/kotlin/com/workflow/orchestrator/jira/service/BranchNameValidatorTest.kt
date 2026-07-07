package com.workflow.orchestrator.jira.service

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class BranchNameValidatorTest {

    @Test
    fun `generates branch name from default pattern`() {
        val name = BranchNameValidator.generateBranchName(
            pattern = "feature/{ticketId}-{summary}",
            ticketId = "PROJ-123",
            summary = "Fix Login Page Redirect"
        )
        assertEquals("feature/PROJ-123-fix-login-page-redirect", name)
    }

    @Test
    fun `generates branch name from bugfix pattern`() {
        val name = BranchNameValidator.generateBranchName(
            pattern = "bugfix/{ticketId}-{summary}",
            ticketId = "PROJ-456",
            summary = "NPE on Startup"
        )
        assertEquals("bugfix/PROJ-456-npe-on-startup", name)
    }

    @Test
    fun `sanitizes special characters from summary`() {
        val name = BranchNameValidator.generateBranchName(
            pattern = "feature/{ticketId}-{summary}",
            ticketId = "PROJ-789",
            summary = "Add @Transactional & fix N+1 query!!"
        )
        assertEquals("feature/PROJ-789-add-transactional-fix-n-1-query", name)
    }

    @Test
    fun `truncates long summaries to max length`() {
        val name = BranchNameValidator.generateBranchName(
            pattern = "feature/{ticketId}-{summary}",
            ticketId = "PROJ-100",
            summary = "This is a very long summary that should be truncated to avoid extremely long branch names"
        )
        assertTrue(name.length <= 80)
        assertFalse(name.endsWith("-"))
    }

    // ── issueTypeToPrefix / configurable mapping (practices carve) ───────────────

    @Test
    fun `issueTypeToPrefix uses the default vocabulary when no mapping is passed`() {
        assertEquals("bugfix", BranchNameValidator.issueTypeToPrefix("Bug"))
        assertEquals("feature", BranchNameValidator.issueTypeToPrefix("Story"))
        assertEquals("feature", BranchNameValidator.issueTypeToPrefix("User Story"))
        assertEquals("task", BranchNameValidator.issueTypeToPrefix("Sub-task"))
        assertEquals("epic", BranchNameValidator.issueTypeToPrefix("Epic"))
    }

    @Test
    fun `issueTypeToPrefix falls back to feature for an unmapped type`() {
        assertEquals("feature", BranchNameValidator.issueTypeToPrefix("Defect"))
        assertEquals("feature", BranchNameValidator.issueTypeToPrefix(null))
    }

    @Test
    fun `issueTypeToPrefix honors a custom mapping over the default`() {
        val custom = mapOf("defect" to "fix", "chore" to "chore")
        assertEquals("fix", BranchNameValidator.issueTypeToPrefix("Defect", custom))
        assertEquals("chore", BranchNameValidator.issueTypeToPrefix("CHORE", custom))
        // Not present in the custom map -> "feature", NOT the default map's "bugfix".
        assertEquals("feature", BranchNameValidator.issueTypeToPrefix("Bug", custom))
    }

    @Test
    fun `parseIssueTypePrefixMap parses comma-separated issueType=prefix pairs case-insensitively`() {
        val parsed = BranchNameValidator.parseIssueTypePrefixMap("Defect=fix, Chore = chore")
        assertEquals(mapOf("defect" to "fix", "chore" to "chore"), parsed)
    }

    @Test
    fun `parseIssueTypePrefixMap skips malformed entries`() {
        val parsed = BranchNameValidator.parseIssueTypePrefixMap("defect=fix,noequalssign,=novalue,novalue=,valid=ok")
        assertEquals(mapOf("defect" to "fix", "valid" to "ok"), parsed)
    }

    @Test
    fun `parseIssueTypePrefixMap falls back to the default map when null or blank`() {
        val default = BranchNameValidator.DEFAULT_ISSUE_TYPE_PREFIXES
        assertEquals(default, BranchNameValidator.parseIssueTypePrefixMap(null))
        assertEquals(default, BranchNameValidator.parseIssueTypePrefixMap(""))
        assertEquals(default, BranchNameValidator.parseIssueTypePrefixMap("   "))
    }

    @Test
    fun `parseIssueTypePrefixMap falls back to the default map when every entry is malformed`() {
        assertEquals(
            BranchNameValidator.DEFAULT_ISSUE_TYPE_PREFIXES,
            BranchNameValidator.parseIssueTypePrefixMap("noequalssign,=blank,blank=")
        )
    }

    @Test
    fun `generateBranchName honors a custom issue type prefix map for the type placeholder`() {
        val custom = mapOf("defect" to "fix")
        val name = BranchNameValidator.generateBranchName(
            pattern = "{type}/{ticketId}-{summary}",
            ticketId = "PROJ-1",
            summary = "Something broke",
            issueTypeName = "Defect",
            issueTypePrefixMap = custom
        )
        assertEquals("fix/PROJ-1-something-broke", name)
    }
}
