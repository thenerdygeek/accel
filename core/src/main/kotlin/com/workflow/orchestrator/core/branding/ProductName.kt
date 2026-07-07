package com.workflow.orchestrator.core.branding

/**
 * Single source of truth for the plugin's user-visible product name.
 *
 * Every runtime string that names the product to the user (settings pages, tool window,
 * notifications, dialogs, the agent's self-identification, etc.) routes through [DISPLAY]
 * instead of hardcoding a literal. Renaming the product is then a two-value edit: this
 * constant AND `productDisplayName` in the repo-root `gradle.properties` (which patches the
 * plugin descriptor `<name>` at build time — see the root `build.gradle.kts`
 * `pluginConfiguration { name = ... }`). `ProductNamePinTest` (`:core`) fails the build if the
 * two values drift apart.
 *
 * The webview (TypeScript, `agent/webview/src/`) cannot read this Kotlin constant — it has its
 * own literal `"Accel"` copies. Grep the webview for the previous product name when renaming;
 * as of this writing there are no user-visible webview UI strings naming the product (only
 * source-file copyright headers, which are out of scope for this constant).
 */
object ProductName {
    const val DISPLAY = "Accel"
}
