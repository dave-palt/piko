/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.instagram.misc.metaai

import app.crimera.patches.instagram.misc.hookFlags.hookFlagsPatch
import app.crimera.patches.instagram.misc.settings.settingsPatch
import app.crimera.patches.instagram.utils.Constants.COMPATIBILITY_INSTAGRAM
import app.crimera.patches.instagram.utils.Constants.PREF_CALL_DESCRIPTOR
import app.crimera.patches.instagram.utils.Constants.META_AI_BLOCK_CLASS
import app.crimera.patches.instagram.utils.addFlags
import app.crimera.patches.instagram.utils.enableSettings
import app.morphe.patcher.extensions.InstructionExtensions.addInstructionsWithLabels
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.bytecodePatch
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.smali.ExternalLabel
import app.morphe.patcher.util.getReference
import app.morphe.patcher.util.registersUsed
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.reference.FieldReference

/**
 * Neutralizes the `iget-boolean <gate>, <obj>, <gateClass>->A08:Z` read ("compose
 * the Meta AI search-bar button/icon") in a search-bar composable. The gate
 * register is dead right before the stock read (the iget overwrites it), so
 * no scratch register is needed: with the toggle on, the gate register is
 * zeroed and the stock read is skipped, making the following stock branch
 * take the no-Meta-AI path — identical to a user the feature is disabled
 * for. With the toggle off the stock read executes untouched.
 *
 * The gate's defining class is obfuscated and rotates between IG versions
 * (435: LX/5Bu;, 439: LX/08Up;) — it is resolved from the matched method's
 * own A08 boolean-field read instead of being pinned.
 */
private fun MutableMethod.forceNoMetaAiButton() {
    val gateRead =
        instructions.withIndex().firstOrNull { (_, instruction) ->
            instruction.opcode == Opcode.IGET_BOOLEAN &&
                instruction.getReference<FieldReference>()?.let { ref ->
                    ref.name == "A08"
                } == true
        } ?: return // V1/V2 variants ship both; not every variant carries the gate.

    val igetIndex = gateRead.index
    if (igetIndex + 1 >= instructions.size) error("no branch after A08 gate read in ${this.name}")

    val gateReg = gateRead.value.registersUsed[0]

    addInstructionsWithLabels(
        igetIndex,
        """
        $PREF_CALL_DESCRIPTOR->disableMetaAi()Z
        move-result v$gateReg
        if-eqz v$gateReg, :piko_mai_stock
        const/4 v$gateReg, 0x0
        goto :piko_mai_after
        """.trimIndent(),
        ExternalLabel("piko_mai_stock", getInstruction(igetIndex)),
        ExternalLabel("piko_mai_after", getInstruction(igetIndex + 1)),
    )
}

@Suppress("unused")
val disableMetaAiPatch =
    bytecodePatch(
        name = "Disable Meta AI",
        description = "Disables Meta AI entry points across the app (DMs, search, feed, reels, share sheet) and blocks Meta AI network requests. Toggled in piko settings.",
    ) {
        compatibleWith(COMPATIBILITY_INSTAGRAM)
        dependsOn(
            settingsPatch,
            hookFlagsPatch,
        )
        execute {
            // Entry-point flag kills (int MobileConfig flags via HookFlags).
            addFlags("metaAiFlags")

            // DM inbox search bar: the Meta AI button/icon variant is gated by
            // 64-bit MobileConfig params (not the flags above), so the button
            // survives the kills. Zero the A08 gate in the composables that
            // read it. 452 ships V1/V2 roll-out variants — patch whichever
            // carry the gate; both must fail for this to be a regression.
            // Existing Meta AI chat threads stay openable.
            val searchBarTargets =
                listOf(
                    "SearchBarContent" to listOf(SearchBarContentV1Fingerprint, SearchBarContentV2Fingerprint),
                    "SearchBarIcon" to listOf(SearchBarIconV1Fingerprint, SearchBarIconV2Fingerprint),
                    "MetaAiCustomActionButton" to listOf(
                        MetaAiCustomActionButtonV1Fingerprint,
                        MetaAiCustomActionButtonV2Fingerprint,
                    ),
                    "MetaAiSearchRow" to listOf(MetaAiSearchRowFingerprint),
                )
            searchBarTargets.forEach { (name, fps) ->
                val patched = fps.count { fp ->
                    runCatching { fp.method.apply { forceNoMetaAiButton() } }.isSuccess
                }
                if (patched == 0) {
                    throw app.morphe.patcher.patch.PatchException(
                        "Disable Meta AI: none of the ${fps.size} variants matched for $name",
                    )
                }
            }

            // Network-level block: rewrite the endpoint path at the central
            // REST funnel so Meta AI requests can never be built, regardless
            // of which surface triggered them.
            RestRequestFunnelFingerprint.method.apply {
                // Collect first, then inject in reverse so earlier insertions
                // do not shift the indices of later sites.
                val sites =
                    instructions
                        .filter {
                            it.opcode == Opcode.IGET_OBJECT &&
                                it.getReference<FieldReference>()?.let { ref ->
                                    // Funnel class is obfuscated and rotates between
                                    // versions (435: LX/2tK;, 439: LX/03u7;); the path
                                    // field name A0G held on both. Pin by field name
                                    // + String type within the fingerprint-matched
                                    // funnel method.
                                    ref.name == "A0G" && ref.type == "Ljava/lang/String;"
                                } == true
                        }.map { it.location.index to it.registersUsed[0] }

                sites.sortedByDescending { it.first }.forEach { (idx, pathReg) ->
                    addInstructions(
                        idx + 1,
                        """
                        invoke-static {v$pathReg}, $META_AI_BLOCK_CLASS->restPath(Ljava/lang/String;)Ljava/lang/String;
                        move-result-object v$pathReg
                        """.trimIndent(),
                    )
                }
            }

            // NOTE: the GraphQL funnel (6mu.A00) is deliberately NOT hooked.
            // A rewritten query name does not fail the request — it is looked
            // up in the PandoQueryExecutor schema registry (6lt.A00) and an
            // unknown name crashes with "No PandoQueryExecutor configured for
            // schema: null" instead of erroring gracefully. REST block + UI
            // kills cover the user-visible surfaces.

            enableSettings("disableMetaAi")
        }
    }
