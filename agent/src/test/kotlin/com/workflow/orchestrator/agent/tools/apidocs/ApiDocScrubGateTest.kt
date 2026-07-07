package com.workflow.orchestrator.agent.tools.apidocs

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Regression lock for the W6 OSS api-docs scrub. Fails if any real-infrastructure FINGERPRINT
 * pattern reappears in the shipped `/api-docs/{id}.json` resources (which ride in `:agent`'s JAR).
 *
 * Every assertion uses a GENERIC category pattern — never a literal real hostname, project key,
 * board name, build number, or company variable — so reading this test leaks nothing. The private
 * lineage's git history legitimately contains the real values; this guards the working tree that
 * becomes Plugin A's public repo + JAR. See `docs/plans/2026-07-06-w6-scrub-inventory.md`.
 */
class ApiDocScrubGateTest {

    private val families = ApiDocLoader.FAMILY_IDS

    private fun resourceText(id: String): String =
        ApiDocLoader::class.java.getResourceAsStream("/api-docs/$id.json")
            ?.readBytes()?.toString(Charsets.UTF_8)
            ?: error("missing resource /api-docs/$id.json")

    /** Assert no file matches [pattern]; the failure message reports a location, not the value. */
    private fun forbid(pattern: String, label: String) {
        val rx = Regex(pattern)
        for (id in families) {
            val hit = rx.find(resourceText(id))
            assertTrue(hit == null) {
                "$id.json: forbidden $label fingerprint reappeared near index ${hit?.range?.first} " +
                    "(len ${hit?.value?.length}). Re-run the W6 api-docs scrub."
            }
        }
    }

    @Test
    fun `no redaction sentinels remain`() =
        forbid("<redacted", "redaction-sentinel")

    @Test
    fun `no probe-bundle provenance paths`() {
        forbid("""bundle-[A-Za-z0-9._-]*\.unpacked""", "probe-bundle")
        forbid("""\.unpacked""", "unpacked-dir")
        forbid("""Result_[A-Z][A-Za-z]+""", "probe-result-dir")
    }

    @Test
    fun `no build-number or dated version strings`() {
        forbid("""\(build \d""", "versioned-build-suffix")
        forbid("""built 20\d\d""", "build-date")
        forbid("""\d+\.\d+\.\d+\.\d{4,}""", "four-segment-build-version")
    }

    @Test
    fun `no geographic timezone fingerprints`() =
        forbid("""(Asia|Europe|Africa|Australia|Indian|Pacific)/[A-Z][A-Za-z_]+""", "geo-timezone")

    @Test
    fun `no LDAP external-provider fingerprint`() =
        forbid("""LDAP_[A-Za-z]+""", "ldap-provider")

    @Test
    fun `every scheme host is a reserved example or localhost host`() {
        val hostRx = Regex("""(?:https?|ssh)://(?:[A-Za-z0-9._-]+@)?([A-Za-z0-9.-]+)""")
        val allowed = Regex("""(.*\.example\.com|example\.com|localhost|127\.0\.0\.1|workflow-agent)""")
        for (id in families) {
            for (m in hostRx.findAll(resourceText(id))) {
                val host = m.groupValues[1]
                assertTrue(allowed.matches(host)) {
                    "$id.json: non-synthetic scheme host '$host' — only *.example.com / localhost allowed"
                }
            }
        }
    }

    @Test
    fun `bamboo docker build-var example stays neutral`() {
        // Positive lock: the neutral example var must be present, proving the company
        // build-variable name was not reintroduced. Kept generic (no real value in this source).
        assertTrue(resourceText("bamboo").contains("DockerImageTags")) {
            "bamboo.json lost its neutral DockerImageTags example — the company build var may have crept back"
        }
    }

    @Test
    fun `all five families still parse after the scrub`() {
        for (id in families) {
            val result = ApiDocLoader.loadFamily(id)
            assertTrue(result.family != null) { "$id.json failed to parse after scrub: ${result.error}" }
        }
    }
}
