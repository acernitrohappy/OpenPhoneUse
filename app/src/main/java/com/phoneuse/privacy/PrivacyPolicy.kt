package com.phoneuse.privacy

import com.phoneuse.app.AuthMode
import com.phoneuse.app.ModelBackend
import com.phoneuse.i18n.tr
import com.phoneuse.ui.settings.CloudPrivacyText
import com.phoneuse.understand.UnderstandText

/**
 * The owner's rule (GOLOS K08): the intelligence and the personal data stay on the phone. Nothing personal
 * (notifications, messages, contacts, calendar, files, photos, memory, past chats, location, mail) reaches a cloud
 * model unless the user decided so: the switch Settings › Privacy › "Allow the cloud model" (off by default) for a
 * task at all, and a confirmation card before a task first reads each kind of personal data ([PrivacyGuard]).
 * Background work that sends personal data (notification analysis, the widget brief, side-button suggestions, the
 * briefing's weather, routines started by a notification or an event) runs only on the on-phone model, whatever
 * the switch says.
 *
 * Only [AuthMode.LOCAL] counts as on the phone. An OpenAI-compatible server counts as cloud even at a local address:
 * the app cannot tell where that server sends what it gets.
 */
object PrivacyPolicy {
    /** Whether [mode] keeps everything on the phone. */
    fun isLocal(mode: AuthMode): Boolean = mode == AuthMode.LOCAL

    /** What a task says when the cloud model is off and a cloud provider is chosen. */
    val CLOUD_OFF: String
        get() = tr(
            "The cloud model is off in privacy settings; choose the local model or allow the cloud.",
            "개인정보 설정에서 클라우드 모델이 꺼져 있어요. 로컬 모델을 고르거나 클라우드를 허용해 주세요.",
        )

    /** What a routine started by a notification or a calendar event says on a cloud provider. */
    val ROUTINE_LOCAL_ONLY: String
        get() = tr(
            "This routine was started by a notification or a calendar event; such routines run only on the local model. Nothing was sent.",
            "알림이나 캘린더 일정으로 시작된 루틴이에요. 이런 루틴은 로컬 모델에서만 실행돼요. 아무것도 보내지 않았어요.",
        )

    /**
     * Why a task may not start on [mode], or null when it may: a cloud provider needs [cloudAllowed]; a routine whose
     * prompt quotes a notification or an event ([routineQuotesPersonal]) never runs on a cloud provider.
     */
    fun refusal(mode: AuthMode, cloudAllowed: Boolean, routineQuotesPersonal: Boolean = false): String? = when {
        isLocal(mode) -> null
        !cloudAllowed -> CLOUD_OFF
        routineQuotesPersonal -> ROUTINE_LOCAL_ONLY
        else -> null
    }

    /**
     * The backend background work may use: [backend] when it is the on-phone model, else null. Every request nobody
     * asked for just now goes through here (AgentRunner.automaticBackend), so a cloud provider never gets one,
     * even with the cloud allowed.
     */
    fun background(backend: ModelBackend?): ModelBackend? = backend?.takeIf { isLocal(it.mode) }

    /**
     * What the one-time notice about notification analysis says (MainActivity), as Settings does under its switch: on
     * the local model what the analysis does, on a cloud provider that it runs only on the local model (K09; the notice
     * used to say notification text goes to "your AI model" on any provider).
     */
    fun understandNotice(mode: AuthMode): String =
        if (isLocal(mode)) UnderstandText.subtitle(mode) else CloudPrivacyText.UNDERSTAND_LOCAL_ONLY

    /** The personal data a tool hands the model, or null for a tool that reads none. */
    fun personal(tool: String): PersonalData? = TOOLS[tool]

    /**
     * The tools that read personal data, by kind. daily_digest is not here: it refuses every model but the local
     * one by itself (digest/DigestModule), which is stricter.
     */
    val TOOLS: Map<String, PersonalData> = buildMap {
        put("notifications_recent", PersonalData.NOTIFICATIONS)
        put("sms_search", PersonalData.MESSAGES)
        put("find_contact", PersonalData.CONTACTS)
        put("recent_calls", PersonalData.CALL_LOG)
        put("calendar_list", PersonalData.CALENDAR)
        put("get_location", PersonalData.LOCATION)
        for (t in listOf("photos_find", "photos_look", "photos_album")) put(t, PersonalData.PHOTOS)
        for (t in listOf("list_dir", "search_files", "file_info", "mkdir", "move_file", "move_files", "copy_file", "rename_file", "trash_files")) {
            put(t, PersonalData.FILES)
        }
        put("recall", PersonalData.MEMORY)
        put("forget", PersonalData.MEMORY)
        put("search_conversations", PersonalData.CONVERSATIONS)
        put("gmail_search", PersonalData.MAIL)
        put("gmail_read", PersonalData.MAIL)
        put("drive_search", PersonalData.DRIVE)
        put("drive_read_text", PersonalData.DRIVE)
    }

    /**
     * The confirmation card's text: "Send <what> to the cloud model <name>?"; for the owner's paired computer
     * ([computer], K80: not a cloud) "Send <what> to <name>?".
     */
    fun ask(what: PersonalData, model: String, computer: Boolean = false): String {
        val data = what.label()
        if (computer) return tr("Send $data to $model?", "$data 내용을 $model(으)로 보낼까요?")
        return tr("Send $data to the cloud model $model?", "$data 내용을 클라우드 모델 $model(으)로 보낼까요?")
    }
}

/** A kind of the user's personal data; [model] is how the model is told about it (tool output stays English). */
enum class PersonalData(val model: String) {
    NOTIFICATIONS("the user's notifications"),
    MESSAGES("the user's text messages"),
    CONTACTS("the user's contacts"),
    CALL_LOG("the user's call history"),
    CALENDAR("the user's calendar"),
    LOCATION("the user's location"),
    PHOTOS("the user's photos"),
    FILES("the user's files and their names"),
    MEMORY("what the assistant remembers about the user"),
    CONVERSATIONS("the user's past chats"),
    MAIL("the user's mail"),
    DRIVE("the user's Google Drive files"),
    ;

    /** What the confirmation card names, in the app language. */
    fun label(): String = when (this) {
        NOTIFICATIONS -> tr("your notifications", "알림")
        MESSAGES -> tr("your text messages", "문자 메시지")
        CONTACTS -> tr("your contacts", "연락처")
        CALL_LOG -> tr("your call history", "통화 기록")
        CALENDAR -> tr("your calendar", "캘린더")
        LOCATION -> tr("your location", "위치")
        PHOTOS -> tr("your photos", "사진")
        FILES -> tr("your files and their names", "파일과 파일 이름")
        MEMORY -> tr("what the assistant remembers about you", "기억해 둔 내 정보")
        CONVERSATIONS -> tr("your past chats", "지난 대화")
        MAIL -> tr("your mail", "메일")
        DRIVE -> tr("your Google Drive files", "Google 드라이브 파일")
    }
}
