/* Copyright (C) 2026 The ArkUI Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.statusbar.pipeline.mobile.data.repository.prod

import android.os.Build
import android.telephony.CellSignalStrengthLte
import android.telephony.CellSignalStrengthNr
import android.telephony.SignalStrength

/** UI only. Keep the carrier reporting thresholds and application APIs unchanged. */
internal fun SignalStrength.arkUiDisplayLevel(): Int {
    val original = level
    if (Build.DEVICE != "fuxi" || original !in 1..3) return original
    val cells = cellSignalStrengths
    // On NSA the LTE anchor may be primary. Keep the carrier rating in mixed reports.
    if (cells.any { it is CellSignalStrengthLte }) return original
    val nr = cells.firstOrNull { it is CellSignalStrengthNr } as? CellSignalStrengthNr
        ?: return original
    return fuxiNrDisplayLevel(original, nr.ssRsrp)
}

/** Preserve unknown or weak measurements and any better carrier-specific rating. */
fun fuxiNrDisplayLevel(original: Int, ssRsrp: Int): Int {
    if (original !in 1..3 || ssRsrp !in -156..-31) return original
    return when {
        ssRsrp >= -87 -> 4
        ssRsrp >= -97 -> maxOf(original, 3)
        ssRsrp >= -105 -> maxOf(original, 2)
        else -> original
    }
}
