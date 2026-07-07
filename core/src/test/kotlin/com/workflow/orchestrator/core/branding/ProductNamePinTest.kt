package com.workflow.orchestrator.core.branding

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File
import java.util.Properties

/**
 * Drift guard for the product-name single source of truth. [ProductName.DISPLAY] (runtime) and
 * `productDisplayName` in the repo-root `gradle.properties` (build-time — patches the plugin
 * descriptor `<name>`, see root `build.gradle.kts`) must always agree. Renaming the product is
 * then a safe two-value edit: this test fails the build the moment one of the two is updated
 * without the other.
 *
 * Also covers the two other product-name-bearing artifacts that CANNOT reference the Kotlin
 * constant directly, both in `WorkflowBundle.properties`:
 * - `settings.title` — consumed by the `<projectConfigurable bundle="messages.WorkflowBundle"
 *   key="settings.title">` attribute pair (root plugin.xml, `workflow.orchestrator` anchor) —
 *   the root Settings-tree label, resolved WITHOUT instantiating `WorkflowSettingsConfigurable`.
 * - `notification.group.security` — consumed by the `<notificationGroup
 *   bundle="messages.WorkflowBundle" key="...">` attribute pair in plugin.xml, which overrides
 *   that group's DISPLAYED name without renaming its stable `id` — see the comment there.
 *
 * A pure static-analysis test — no IntelliJ platform required. Mirrors the project-root
 * resolution pattern used by [com.workflow.orchestrator.core.notifications.NotificationGroupRegistrationTest].
 */
class ProductNamePinTest {

    @Test
    fun `productDisplayName in gradle properties matches ProductName DISPLAY`() {
        val gradleProperties = resolveProjectRoot().resolve("gradle.properties")
        val props = Properties().apply {
            gradleProperties.inputStream().use { load(it) }
        }
        val productDisplayName = props.getProperty("productDisplayName")

        assertEquals(
            ProductName.DISPLAY,
            productDisplayName,
            "gradle.properties' productDisplayName ('$productDisplayName') must match " +
                "ProductName.DISPLAY ('${ProductName.DISPLAY}') — update both together.",
        )
    }

    @Test
    fun `settings title in WorkflowBundle matches ProductName DISPLAY`() {
        val settingsTitle = workflowBundleProperties().getProperty("settings.title")

        assertEquals(
            ProductName.DISPLAY,
            settingsTitle,
            "WorkflowBundle.properties' settings.title ('$settingsTitle') must match " +
                "ProductName.DISPLAY ('${ProductName.DISPLAY}') — update both together.",
        )
    }

    @Test
    fun `security notification group display name in WorkflowBundle matches ProductName DISPLAY`() {
        val securityGroupName = workflowBundleProperties().getProperty("notification.group.security")

        assertEquals(
            "${ProductName.DISPLAY} Security",
            securityGroupName,
            "WorkflowBundle.properties' notification.group.security ('$securityGroupName') must " +
                "match '${ProductName.DISPLAY} Security' — update both together.",
        )
    }

    private fun workflowBundleProperties(): Properties {
        val bundleFile = resolveProjectRoot()
            .resolve("core/src/main/resources/messages/WorkflowBundle.properties")
        return Properties().apply {
            bundleFile.inputStream().use { load(it) }
        }
    }

    /**
     * Resolves the root project directory. Walks up from candidate starting points (class file
     * location if available, then `user.dir`) until a directory containing `settings.gradle.kts`
     * is found. The classfile-location approach fails under the IntelliJ instrumented test
     * runner because [java.security.CodeSource.getLocation] returns null, so `user.dir` is used
     * as a fallback.
     */
    private fun resolveProjectRoot(): File {
        val candidates = buildList {
            runCatching {
                javaClass.protectionDomain?.codeSource?.location?.toURI()?.let {
                    add(File(it))
                }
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
        error("Could not locate project root (no settings.gradle.kts found walking up from: $candidates)")
    }
}
