package com.phoneuse.ui.voice

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics

/**
 * GOLOS K73, «держи и говори»: a short tap is [onTap] (the mic as before: tap to start, tap to finish); a press held
 * longer than the long-press time is [onHoldStart], and letting go (or the press being taken away) is [onHoldEnd].
 * For TalkBack it stays one button whose double tap is [onTap] ([label] its action name). Nothing happens while not
 * [enabled].
 */
fun Modifier.tapOrHold(
    enabled: Boolean,
    label: String?,
    onTap: () -> Unit,
    onHoldStart: () -> Unit,
    onHoldEnd: () -> Unit,
): Modifier = this
    .semantics {
        role = Role.Button
        if (enabled) {
            onClick(label) {
                onTap()
                true
            }
        } else {
            disabled()
        }
    }
    .pointerInput(enabled, onTap, onHoldStart, onHoldEnd) {
        if (!enabled) return@pointerInput
        awaitEachGesture {
            awaitFirstDown()
            var lifted = false
            val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                waitForUpOrCancellation().also { lifted = true }
            }
            if (lifted) {
                // A tap; a press that slid away is nothing.
                if (up != null) {
                    up.consume()
                    onTap()
                }
                return@awaitEachGesture
            }
            onHoldStart()
            waitForUpOrCancellation()?.consume()
            onHoldEnd()
        }
    }
