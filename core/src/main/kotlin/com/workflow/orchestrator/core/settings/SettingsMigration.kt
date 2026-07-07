package com.workflow.orchestrator.core.settings

import com.workflow.orchestrator.core.config.ConfigPreset

/**
 * One-shot, version-gated migrations for [PluginSettings.State].
 *
 * BaseState omits a field from XML when its value equals the field default
 * (ObjectStoredProperty serialization is gated on isEqualToDefault), so a self-assignment cannot
 * force a value-equals-default field into XML. Phase 0a exploited this by STAMPING a sentinel
 * (settingsSchemaVersion: existing installs -> 1, fresh installs -> 0) so a later phase that
 * blanks a convention default can tell upgraders apart from brand-new installs.
 *
 * Phase 1a (this version, v1 -> v2) blanks [PluginSettings.State.defaultTargetBranch] from its
 * pre-blanking convention value to the neutral [NEUTRAL_DEFAULT_TARGET_BRANCH]. For an upgrader
 * (settingsSchemaVersion >= 1) whose field still equals the NEW neutral default — i.e. it was
 * omitted from their XML because they never set it — we seed the value the caller's [ConfigPreset]
 * supplies for [ConfigPreset.defaultTargetBranch]. That value now differs from the default, so it
 * serializes and persists; the upgrade is behavior-preserving for whoever's preset supplies a
 * convention. A fresh install (== 0) is left on the neutral default. A preset that returns null
 * (A-alone; no company convention to preserve) leaves the field on the neutral default too.
 *
 * Known edge (documented, accepted): an install that jumps straight from a PRE-0a build (which
 * never stamped the sentinel) to this build presents as v0 and is treated as fresh -> it would
 * flip to the neutral default. This does not occur in the internal-first rollout (every real
 * install passed through 0a, so it is at v1), and there are no pre-existing open-source installs.
 *
 * v2 -> v3 (practices carve) applies the same treatment to
 * [PluginSettings.State.epicLinkFieldId]: blanked from its pre-carve convention value to "".
 * Upgraders whose field still equals the new blank default are seeded the value
 * [ConfigPreset.epicLinkFieldId] supplies, so existing installs don't silently lose their
 * configured Epic-Link field.
 */
object SettingsMigration {
    const val CURRENT_VERSION = 3

    /** @return true if [state] was mutated. Idempotent at [CURRENT_VERSION]. */
    fun migrate(state: PluginSettings.State, preset: ConfigPreset): Boolean {
        if (state.settingsSchemaVersion >= CURRENT_VERSION) return false

        // v1 -> v2: seed legacy convention defaults for installs that existed before the blanking.
        if (state.settingsSchemaVersion in 1 until CURRENT_VERSION) {
            seedLegacyConventionDefaults(state, preset)
        }

        state.settingsSchemaVersion = CURRENT_VERSION
        return true
    }

    /**
     * Seeds pre-blanking convention values (sourced from [preset]) onto fields the upgrader never
     * explicitly set.
     *
     * Seed only when the field still equals the NEW neutral default — that is the signal it was
     * omitted from the upgrader's XML (relying on the old code default) rather than explicitly
     * chosen. The global defaultTargetBranch has no settings-UI editor today, so "explicitly set
     * to the neutral value" is not reachable; the guard documents intent and future-proofs a UI.
     * A preset field returning null (no convention to preserve, e.g. A-alone) is a no-op.
     */
    private fun seedLegacyConventionDefaults(state: PluginSettings.State, preset: ConfigPreset) {
        if (state.defaultTargetBranch == NEUTRAL_DEFAULT_TARGET_BRANCH) {
            preset.defaultTargetBranch()?.let { state.defaultTargetBranch = it }
        }
        if (state.epicLinkFieldId.isNullOrBlank()) {
            preset.epicLinkFieldId()?.let { state.epicLinkFieldId = it }
        }
    }
}
