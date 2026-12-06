/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.instagram.misc.readOnlyFollowButton

import app.morphe.patcher.Fingerprint
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

// Barcelona FollowButton composable (feed + reels post header).
// A01's p4 is the onClick Function0; the intrinsics null-check right after the
// prologue move is the injection anchor.
// 439: FollowButton.kt:58 — 452: FollowButton.kt:60.
internal object FollowButtonFingerprint : Fingerprint(
    strings = listOf("com.instagram.barcelona.common.ui.button.FollowButton (FollowButton.kt:60)"),
    returnType = "V",
)

// IGDS FollowButtonComponent composable (IgdsPostHeader.kt:216).
// A02's p2 onClick (v10) is reassigned by the composer memo path, so it must
// be swapped at the consumption site (the wide static call consuming the
// Function0).
internal object IgdsFollowButtonComponentFingerprint : Fingerprint(
    strings = listOf("com.instagram.compose.igds.components.postheader.FollowButtonComponent (IgdsPostHeader.kt:216)"),
    returnType = "V",
)

// Classic view wiring chokepoint — the follow-button controller class.
// Every view-based follow button (home-feed inline_follow_button row header,
// and similar non-compose surfaces) funnels its click listener through this
// class's wiring method, whose attach calls are the injection sites.
//
// The method evolves every release (435: X/5b5.A05 11 params, 439:
// X/07eP.A05 11 params, 452: X/0PMI;.A01 18 params), so pin by SHAPE:
// static short-named method with a UserSession param, >=2 String params,
// multiple trailing booleans, and >=2 (OnClickListener, View) attach calls.
// 452 verified: X/0PMI;.A01 — 18 params, 3x 00JI.A00 attaches.
internal object ViewFollowButtonWiringFingerprint : Fingerprint(
    custom = { method, _ ->
        val params = method.parameterTypes
        method.name.length <= 4 &&
            AccessFlags.STATIC.isSet(method.accessFlags) &&
            params.size >= 11 &&
            params[2].toString() == "Lcom/instagram/common/session/UserSession;" &&
            params.count { it.toString() == "Ljava/lang/String;" } >= 2 &&
            params.count { it.toString() == "Z" } >= 3 &&
            method.implementation?.instructions?.let { insns ->
                val attaches = insns.count { ins ->
                    ins.opcode == Opcode.INVOKE_STATIC &&
                        (ins as? ReferenceInstruction)?.reference.let { ref ->
                            ref is MethodReference &&
                                ref.parameterTypes.size == 2 &&
                                ref.parameterTypes[0].toString() == "Landroid/view/View${'$'}OnClickListener;" &&
                                ref.parameterTypes[1].toString() == "Landroid/view/View;" &&
                                ref.returnType == "V"
                        }
                }
                attaches >= 2
            } == true
    },
)
