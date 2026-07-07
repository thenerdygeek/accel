package com.workflow.orchestrator.core.http

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Verifies that [DevStatusCacheInvalidatorActivity] is declared as a
 * `<postStartupActivity>` in the root plugin.xml.
 *
 * The activity is the only thing that calls [DevStatusCacheInvalidator.start] at
 * project open, which installs the service's [com.workflow.orchestrator.core.events.EventBus]
 * subscription. Without the registration the service is constructed lazily but
 * `start()` is never invoked, so dev-status HTTP cache eviction on branch / PR /
 * ticket events silently does not run — own-action freshness stays stuck at the
 * 60s cache TTL instead of collapsing to ~0ms.
 *
 * The [DevStatusCacheInvalidator] service itself needs NO XML entry — it is a
 * `@Service`-annotated light service, auto-registered by the platform (the same
 * pattern as ArtifactResultRegistry / ToolRegistrationService, which carry no
 * `<projectService>` line and resolve fine via `project.service<…>()`).
 *
 * Pure static analysis of the plugin.xml source — no IntelliJ platform required
 * (mirrors [com.workflow.orchestrator.core.notifications.NotificationGroupRegistrationTest]).
 */
class DevStatusCacheInvalidatorRegistrationTest {

    private val registeredActivities: Set<String> by lazy {
        parsePostStartupActivityImplementations().toSet()
    }

    @Test
    fun `DevStatusCacheInvalidatorActivity is registered as a postStartupActivity`() {
        val fqn = "com.workflow.orchestrator.core.http.DevStatusCacheInvalidatorActivity"
        assertTrue(fqn in registeredActivities) {
            "$fqn must be declared as a <postStartupActivity> in plugin.xml — otherwise " +
                "DevStatusCacheInvalidator.start() is never called and dev-status cache eviction " +
                "on branch/PR/ticket events does not run.\nRegistered activities: $registeredActivities"
        }
    }

    private fun parsePostStartupActivityImplementations(): List<String> {
        val pluginXml = resolveProjectRoot().resolve("src/main/resources/META-INF/plugin.xml")
        return pluginXml.inputStream().use { stream ->
            val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(stream)
            val nodes = doc.getElementsByTagName("postStartupActivity")
            buildList {
                for (i in 0 until nodes.length) {
                    val el = nodes.item(i) as Element
                    val impl = el.getAttribute("implementation")
                    if (impl.isNotBlank()) add(impl)
                }
            }
        }
    }

    /**
     * Resolves the root project directory by walking up from the classfile
     * location (null under the instrumented runner) then `user.dir` until a
     * directory containing `settings.gradle.kts` is found. Mirrors the resolver
     * in [com.workflow.orchestrator.core.notifications.NotificationGroupRegistrationTest].
     */
    private fun resolveProjectRoot(): File {
        val candidates = buildList {
            runCatching {
                javaClass.protectionDomain?.codeSource?.location?.toURI()?.let { add(File(it)) }
            }
            add(File(System.getProperty("user.dir")))
        }
        for (start in candidates) {
            var dir: File? = start
            while (dir != null) {
                if (dir.resolve("settings.gradle.kts").exists()) return dir
                dir = dir.parentFile
            }
        }
        error("Could not locate project root (settings.gradle.kts) from candidates: $candidates")
    }
}
