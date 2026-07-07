// variant-example/build.gradle.kts — the in-repo "composite-of-self" proof + FORKING.md worked
// example (replaces the former company-flavoured `variant-company/`; see FORKING.md).
//
// This subproject is a SECOND ROOT: like the root project (Plugin A) it applies the FULL
// `org.jetbrains.intellij.platform` plugin and composes A's OWN module set into ONE standalone
// plugin ZIP via `intellijPlatformComposedJar`. It is NOT a `.platform.module` and it has NO
// `<depends>` on Plugin A — it is a self-contained, standalone-installable plugin with its own id.
//
// WHY the transitive recipe (and NOT plugin-b's `isTransitive = false`): plugin-b ships only each
// module's own classes because :core/okhttp/etc. resolve at runtime through Plugin A's PARENT
// classloader. This variant has NEITHER a `<depends>` on A NOR a parent classloader, so
// `isTransitive = false` would produce NoClassDefFoundError at runtime. It must compose
// TRANSITIVELY, exactly the way the root plugin does — one classloader, full set.
//
// SCOPE: composes ONLY A's own modules (:core, :jira, :bamboo, :sonar, :pullrequest, :agent,
// :web) — no `:automation`/`:handover`, no `companyb/*` overlay, no company config-preset values.
// Its descriptor content is therefore identical to the root plugin's own `<extensions>` body; it
// exists to prove the packaging pattern in-repo, not to ship a second product.
//
// MUTUAL EXCLUSION: this plugin re-registers Plugin A's identical @State names, tool-window id
// "Workflow", services, and EPs. It CANNOT be installed alongside Plugin A. See README.md and
// <description> in plugin.xml.

plugins {
    alias(libs.plugins.kotlin)
    alias(libs.plugins.kotlinSerialization)
    alias(libs.plugins.intelliJPlatform)
    // kover + detekt are applied to every subproject by the root `subprojects {}` block; do NOT
    // re-declare them here (double-apply). Mirrors :plugin-b's plugins block.
}

kotlin {
    jvmToolchain(providers.gradleProperty("javaVersion").get().toInt())
}

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

// ---- Dependencies ----
dependencies {
    intellijPlatform {
        // Target IDE: IntelliJ IDEA Ultimate (matches the root project so the composed jar reuses
        // the same extracted IDE the root buildPlugin produced).
        intellijIdeaUltimate(providers.gradleProperty("platformVersion"))

        // Bundled plugins the composed feature modules depend on (java, maven, spring, tasks-adjacent,
        // coverage) — identical to the root's set so the optional <depends config-file> entries resolve.
        bundledPlugins(providers.gradleProperty("platformBundledPlugins").map {
            it.split(',').map(String::trim).filter(String::isNotEmpty)
        })
        plugins(providers.gradleProperty("platformPlugins").map {
            it.split(',').map(String::trim).filter(String::isNotEmpty)
        })

        pluginVerifier()
        zipSigner()
    }

    // -- Submodule composition: flatten A's OWN module set into a single fused plugin JAR --
    // Exactly the root plugin's own dependency list (build.gradle.kts) — no company modules.
    implementation(project(":core"))
    implementation(project(":jira"))
    implementation(project(":bamboo"))
    implementation(project(":sonar"))
    implementation(project(":pullrequest"))
    implementation(project(":agent"))
    implementation(project(":web"))
    // :document is pulled transitively via :agent (same as the root plugin).
}

// ---- IntelliJ Platform Configuration ----
intellijPlatform {
    pluginConfiguration {
        id = "com.workflow.orchestrator.example"
        // Plain hyphen, not an em-dash — verifyPluginStructure's allowed display-name charset is
        // letters, digits, spaces, and .,+_-/:()#'&[]| only (em-dash is illegal). Sourced from the
        // same `productDisplayName` gradle property as the root plugin (not the runtime
        // `ProductName` Kotlin object — build scripts can't see a subproject's compiled classes).
        name = providers.gradleProperty("productDisplayName").map { "$it - Example Variant" }
        version = providers.gradleProperty("pluginVersion")

        description = providers.fileContents(
            layout.projectDirectory.file("DESCRIPTION.md")
        ).asText.orElse(
            "In-repo worked example of a standalone second-root variant: composes this repo's " +
                "own modules (core, jira, bamboo, sonar, pullrequest, agent, web) into ONE " +
                "installable plugin with no dependency on the base plugin. Carries no " +
                "company-specific code. MUST NOT be installed alongside the base 'Workflow " +
                "Orchestrator' plugin (com.workflow.orchestrator.plugin) — they register the " +
                "same services, settings, and tool window and cannot coexist.",
        )

        ideaVersion {
            sinceBuild = providers.gradleProperty("pluginSinceBuild")
            untilBuild = providers.gradleProperty("pluginUntilBuild")
        }

        vendor {
            name = "Subhankar Halder"
            email = "subhankarhalder22@gmail.com"
            url = "https://example.com"
        }
    }

    // Isolate this variant's sandbox into its own build dir (mirrors :plugin-b / feature modules) so
    // the aggregate `./gradlew check` graph doesn't have this subproject's sandbox task racing the
    // shared root sandbox — Gradle 9.x fails that as an undeclared cross-task dependency.
    sandboxContainer = layout.buildDirectory.dir("idea-sandbox")

    // Sign before publishing (credentials via env vars; unset locally = unsigned dev build).
    signing {
        certificateChain = providers.environmentVariable("CERTIFICATE_CHAIN")
        privateKey = providers.environmentVariable("PRIVATE_KEY")
        password = providers.environmentVariable("PRIVATE_KEY_PASSWORD")
    }
}

// The Marketplace Plugin Verifier gate (VerifyPluginTask) is disabled for this variant, mirroring
// :plugin-b. This variant's gates are :variant-example:buildPlugin + verifyPluginStructure + the
// fused-descriptor / jar-content smoke. (verifyPluginStructure is a DIFFERENT task type and stays on.)
tasks.withType<org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask>().configureEach {
    enabled = false
}

// Gradle 9.4's Zip default duplicatesStrategy is FAIL. buildPlugin assembles lib/ from two
// contributions that both carry the byte-identical <plugin>-<ver>-searchableOptions.jar; EXCLUDE
// yields the correct single-entry ZIP. Mirrors the root project's buildPlugin config.
tasks.named<org.gradle.api.tasks.bundling.Zip>("buildPlugin") {
    duplicatesStrategy = org.gradle.api.file.DuplicatesStrategy.EXCLUDE
}
