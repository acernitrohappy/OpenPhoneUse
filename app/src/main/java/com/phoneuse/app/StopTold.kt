package com.phoneuse.app

import android.content.Context
import com.phoneuse.assist.ConversationLoop
import com.phoneuse.assist.HandsFreeRun
import com.phoneuse.voice.TaskWords

/**
 * K99: a Stop button pressed outside the app (the panel over another app, the shade, a widget) takes its panel away in
 * silence; whoever does not see the screen hears nothing. A voice conversation says how its task ended by itself.
 */
internal object StopTold {
    fun tell(context: Context) {
        if (ConversationLoop.active || HandsFreeRun.state.value is HandsFreeRun.State.Working) return
        Refusals.tell(context, TaskWords.STOPPED)
    }
}
