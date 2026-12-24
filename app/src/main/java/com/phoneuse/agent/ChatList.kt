package com.phoneuse.agent

import com.phoneuse.i18n.tr
import com.phoneuse.screen.CompressedScreen
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * GOLOS K96: a messenger opens where it was left, inside another chat: a name typed there would go into that chat's message
 * field, over the user's draft. So before any search: back to the list of chats (each messenger keeps the draft of a chat
 * that is left), else the app from its first screen, and WhatsApp's own «Чаты» tab.
 */
internal object ChatList {
    /**
     * The chat list of [app], from [start], or null when it could not be reached (nothing was typed). [arrived]: a screen
     * that is already the right one (the recipient's own chat) is returned as it is. [tool] runs one tool of the run.
     */
    suspend fun reach(
        app: AppInfo, start: CompressedScreen, waitMs: Int, arrived: (CompressedScreen) -> Boolean = { false },
        tool: suspend (name: String, args: JsonObject, shown: String?, on: CompressedScreen?) -> ToolResult,
    ): CompressedScreen? {
        var screen = start
        suspend fun look(): Boolean {
            if (waitMs > 0) tool("wait", buildJsonObject { put("ms", waitMs) }, null, null)
            screen = tool("get_screen", JsonObject(emptyMap()), null, null).screen ?: return false
            return true
        }
        fun here() = screen.packageName == app.packageName
        var backs = 0
        while (backs < BACKS && here() && !arrived(screen) && MessengerGuard.insideChat(screen)) {
            backs++
            tool("press_key", buildJsonObject { put("key", "back") }, tr("Back to the chat list", "채팅 목록으로"), null)
            if (!look()) return null
        }
        if (here() && arrived(screen)) return screen
        if (!here() || MessengerGuard.insideChat(screen)) {
            tool("open_app", buildJsonObject { put("package", app.packageName); put("name", app.label); put("fresh", true) }, tr("Open app: ${app.label}", "앱 열기: ${app.label}"), null)
            if (!look()) return null
            var looks = 0
            while (!here() && looks++ < LOOKS) if (!look()) return null
            if (!here() || MessengerGuard.insideChat(screen) && !arrived(screen)) return null
        }
        MessengerGuard.chatsTab(screen)?.let { tab ->
            val on = screen
            screen = tool("tap", buildJsonObject { put("index", tab) }, tr("Chats", "대화"), on).screen ?: return null
        }
        return screen
    }

    private const val BACKS = 4
    private const val LOOKS = 3
}
