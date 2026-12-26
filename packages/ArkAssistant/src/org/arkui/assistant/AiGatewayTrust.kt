/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.assistant

import android.content.Context
import android.content.pm.PackageManager
import org.arkui.assistant.protocol.AiGatewayProtocol

/** Check the platform-authenticated UID as well as the component's signature permission. */
internal object AiGatewayTrust {
    private const val MARKLEAF = "com.markleaf.notes"

    fun allowed(context: Context, uid: Int): Boolean {
        if (uid < 0 || context.checkPermission(AiGatewayProtocol.PERMISSION, -1, uid) !=
            PackageManager.PERMISSION_GRANTED) return false
        return context.packageManager.getPackagesForUid(uid)?.singleOrNull() == MARKLEAF
    }
}
