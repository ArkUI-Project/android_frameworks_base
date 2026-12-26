/* Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0 */
package org.arkui.assistant

import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity

/**
 * Entry point for trusted system apps (Markleaf) to hand text to the assistant:
 * shows the ArkAI overlay and submits [EXTRA_PROMPT] as a new task, exactly like the
 * user typing it. Callers are checked against the same trust list as the AI gateway.
 */
class AssistantSendActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        val uid = runCatching { launchedFromUid }.getOrDefault(-1)
        val prompt = intent.getStringExtra(EXTRA_PROMPT)?.trim().orEmpty().take(MAX_PROMPT_CHARS)
        val keyguard = getSystemService(KeyguardManager::class.java)
        val store = ConfigStore(this)
        val config = store.read()
        if (prompt.isEmpty() || keyguard.isKeyguardLocked || !AiGatewayTrust.allowed(this, uid) ||
            !store.enabled || !store.privacyAcknowledged() || !config.valid()
        ) {
            finish()
            return
        }
        val provider = config.provider
        val target = "${provider.name} · ${java.net.URI(provider.endpoint.trim()).host}"
        AlertDialog.Builder(this)
            .setTitle(R.string.note_send_title)
            .setMessage(getString(R.string.note_send_message, target))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.note_send_confirm) { _, _ ->
                val current = store.read().provider
                if (!keyguard.isKeyguardLocked && store.enabled && store.privacyAcknowledged() &&
                    current.id == provider.id && current.endpoint == provider.endpoint
                ) {
                    startService(Intent(this, AssistantService::class.java)
                        .setAction(AssistantService.START)
                        .putExtra(EXTRA_PROMPT, prompt)
                        .putExtra(EXTRA_NOTE_PROVIDER_ID, provider.id)
                        .putExtra(EXTRA_NOTE_PROVIDER_ENDPOINT, provider.endpoint))
                }
            }
            .setOnDismissListener { finish() }
            .show()
    }

    companion object {
        const val EXTRA_PROMPT = "prompt"
        const val EXTRA_NOTE_PROVIDER_ID = "note_provider_id"
        const val EXTRA_NOTE_PROVIDER_ENDPOINT = "note_provider_endpoint"
        const val MAX_PROMPT_CHARS = 16000
    }
}
