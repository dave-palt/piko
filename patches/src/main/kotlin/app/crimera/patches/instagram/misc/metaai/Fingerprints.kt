/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.instagram.misc.metaai

import app.morphe.patcher.Fingerprint
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction

// DM inbox search bar composables. 452 split the old single implementation
// into V1/V2 variants (feature-flag roll-out), each with its own source file:
// 435: ...ui.SearchBarContent (SearchBar.kt:119)
// 439: ...ui.SearchBarContent (SearchBar.kt:119) / MetaAiCustomActionButton (SearchBar.kt:463)
// 452: ...ui.SearchBarContentV1 (SearchBarV1.kt:134) / SearchBarContentV2 (SearchBarV2.kt:134)
//      ...ui.SearchBarIconV1    (SearchBarV1.kt:229) / SearchBarIconV2    (SearchBarV2.kt:228)
//      ...ui.MetaAiCustomActionButtonV1 (SearchBarV1.kt:551) / V2 (SearchBarV2.kt:514)
// All read the A08 boolean gate ("compose the Meta AI button/icon") from the
// MobileConfig state object; the gate's defining class rotates between
// versions (435: LX/5Bu;, 439: LX/08Up;) and is resolved at patch time.
internal object SearchBarContentV1Fingerprint : Fingerprint(
    strings = listOf("instagram.features.direct.inbox.feature.searchbar.ui.SearchBarContentV1 (SearchBarV1.kt:134)"),
    returnType = "V",
)

internal object SearchBarContentV2Fingerprint : Fingerprint(
    strings = listOf("instagram.features.direct.inbox.feature.searchbar.ui.SearchBarContentV2 (SearchBarV2.kt:134)"),
    returnType = "V",
)

internal object SearchBarIconV1Fingerprint : Fingerprint(
    strings = listOf("instagram.features.direct.inbox.feature.searchbar.ui.SearchBarIconV1 (SearchBarV1.kt:229)"),
    returnType = "V",
)

internal object SearchBarIconV2Fingerprint : Fingerprint(
    strings = listOf("instagram.features.direct.inbox.feature.searchbar.ui.SearchBarIconV2 (SearchBarV2.kt:228)"),
    returnType = "V",
)

internal object MetaAiCustomActionButtonV1Fingerprint : Fingerprint(
    strings = listOf("instagram.features.direct.inbox.feature.searchbar.ui.MetaAiCustomActionButtonV1 (SearchBarV1.kt:551)"),
    returnType = "V",
)

internal object MetaAiCustomActionButtonV2Fingerprint : Fingerprint(
    strings = listOf("instagram.features.direct.inbox.feature.searchbar.ui.MetaAiCustomActionButtonV2 (SearchBarV2.kt:514)"),
    returnType = "V",
)

// DM inbox search overlay result row (classic RecyclerView binder, not compose).
// Reads the same A08 gate to decide whether to bind the "Ask Meta AI" row.
// Several bindView methods share the logging string, so also require an A08
// boolean-field read inside the implementation to pin the right class.
internal object MetaAiSearchRowFingerprint : Fingerprint(
    strings = listOf("Required value was null."),
    custom = { methodDef, _ ->
        methodDef.name == "bindView" &&
            methodDef.implementation?.instructions?.any { inst ->
                (inst as? ReferenceInstruction)
                    ?.reference
                    ?.toString()
                    ?.matches(Regex("LX/\\w+;->A08:Z")) == true
            } == true
    },
)

// Central REST request funnel: every IG REST endpoint is built here, with the
// endpoint path in field A0G. Unique app-wide via its logging string.
internal object RestRequestFunnelFingerprint : Fingerprint(
    strings = listOf("Misconfigured cache information for request with path: %s"),
)

// Central GraphQL (Pando) request funnel: every GraphQL query object is built
// here. The query name / persisted-query hash arrive as String params.
// NOTE: deliberately NOT hooked — a rewritten query name is looked up in the
// PandoQueryExecutor schema registry (6lt.A00) and an unknown name crashes
// the app ("No PandoQueryExecutor configured for schema: null") instead of
// failing the request gracefully. Kept for documentation purposes.
internal object GraphQLRequestFunnelFingerprint : Fingerprint(
    parameters = listOf(
        "LX/ovR;",
        "Lcom/facebook/pando/PandoRealtimeInfoJNI;",
        "Ljava/lang/String;",
        "Ljava/lang/String;",
        "Ljava/lang/String;",
        "Ljava/util/List;",
        "Ljava/util/Map;",
        "Ljava/util/Map;",
        "Lkotlin/jvm/functions/Function1;",
        "I",
        "Z",
    ),
    returnType = "Lcom/facebook/pando/PandoGraphQLRequest;",
)
