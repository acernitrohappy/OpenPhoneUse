package com.phoneuse.ui.chat

import com.phoneuse.agent.FileModule
import com.phoneuse.agent.ScreenSend
import com.phoneuse.i18n.tr
import com.phoneuse.phone.AlarmTool
import com.phoneuse.phone.CallTool
import com.phoneuse.phone.ContactAdder
import com.phoneuse.phone.MessengerReply
import com.phoneuse.phone.SmsTool
import com.phoneuse.risk.RiskCategory

/** Wording of a confirmation card, shared by the chat screen and the overlay. */
data class ConfirmCopy(
    /** The small coloured label, e.g. "삭제 확인". */
    val kicker: String,
    val question: String,
    /** Detail lines for the grey box under the question. */
    val details: List<String>,
    /** Details are paths and are drawn in the mono font. */
    val monoDetails: Boolean,
    val note: String?,
    val allowLabel: String,
)

fun confirmCopy(category: RiskCategory, summary: String): ConfirmCopy {
    val trash = if (category == RiskCategory.DELETE) FileModule.parseTrash(summary) else null
    if (trash != null) {
        val (paths, extra) = trash
        val total = paths.size + extra
        return ConfirmCopy(
            kicker = tr("Confirm delete", "삭제 확인"),
            question = tr("Move $total file${if (total == 1) "" else "s"} to the trash?", "파일 ${total}개를 휴지통으로 옮길까요?"),
            details = paths + listOfNotNull(if (extra > 0) tr("$extra more", "외 ${extra}개") else null),
            monoDetails = true,
            note = tr("Moves them to the app's trash folder (.PhoneUseTrash). You can restore them later.", "앱 휴지통 폴더(.PhoneUseTrash)로 옮겨요. 나중에 되돌릴 수 있어요."),
            allowLabel = tr("Move to trash", "휴지통으로 옮기기"),
        )
    }
    if (category == RiskCategory.SEND && summary.startsWith(SmsTool.CONFIRM_PREFIX)) {
        // Who it goes to (the number, or "name (number)"), then the whole text as it will go out (the details box scrolls).
        val rest = summary.removePrefix(SmsTool.CONFIRM_PREFIX)
        val to = rest.substringBefore('\n').trim()
        val named = to.any(Char::isLetter)
        val body = rest.substringAfter('\n', "")
        return ConfirmCopy(
            kicker = tr("Confirm text message", "문자 전송 확인"),
            question = tr("Send this text to $to?", if (named) "${to}에게 이 문자를 보낼까요?" else "${to}에 이 문자를 보낼까요?"),
            details = listOf(body),
            monoDetails = false,
            note = tr("To $to · ${body.length} characters", "${if (named) "받는 사람" else "받는 번호"} $to · ${body.length}자"),
            allowLabel = tr("Send", "보내기"),
        )
    }
    if (category == RiskCategory.SEND) {
        // K89: a tap on a messenger's own send button; who, the app, the whole text.
        ScreenSend.parse(summary)?.let { (who, app, body) ->
            return ConfirmCopy(
                kicker = tr("Confirm send", "전송 확인"),
                question = tr("Send this message in $app?", "${app}에서 이 메시지를 보낼까요?"),
                details = listOf(tr("To: $who", "받는 사람: $who"), body),
                monoDetails = false,
                note = null,
                allowLabel = tr("Send", "보내기"),
            )
        }
        // K38: a reply through a messenger's notification; who, the app, then the whole text as it will go out.
        MessengerReply.parse(summary)?.let { (who, app, body) ->
            return ConfirmCopy(
                kicker = tr("Confirm reply", "답장 확인"),
                question = tr("Send this reply in $app to $who?", "${app}에서 ${who}에게 이 답장을 보낼까요?"),
                details = listOf(body),
                monoDetails = false,
                note = tr("Goes from the notification, the app is not opened · ${body.length} characters", "알림에서 바로 보내요, 앱은 열지 않아요 · ${body.length}자"),
                allowLabel = tr("Send", "보내기"),
            )
        }
    }
    if ((category == RiskCategory.SEND || category == RiskCategory.CALL) && summary.startsWith(CallTool.CONFIRM_PREFIX)) {
        val rest = summary.removePrefix(CallTool.CONFIRM_PREFIX)
        val number = rest.substringBefore('\n').trim()
        val name = rest.substringAfter('\n', "").trim()
        return ConfirmCopy(
            kicker = tr("Confirm call", "전화 확인"),
            question = if (name.isEmpty()) tr("Call $number?", "${number}에 전화할까요?") else tr("Call $name?", "${name}에게 전화할까요?"),
            details = if (name.isEmpty()) emptyList() else listOf(number),
            monoDetails = false,
            note = tr("The call starts right away.", "허용하면 바로 전화가 걸려요."),
            allowLabel = tr("Call", "전화 걸기"),
        )
    }
    if (category == RiskCategory.CHANGE && summary.startsWith(AlarmTool.ALARM_PREFIX)) {
        // The time, then the repeat days and the name when there are any.
        val lines = summary.removePrefix(AlarmTool.ALARM_PREFIX).split('\n').map { it.trim() }
        val time = lines.first()
        return ConfirmCopy(
            kicker = tr("Confirm alarm", "알람 확인"),
            question = tr("Set an alarm for $time?", "${time}에 알람을 맞출까요?"),
            details = lines.drop(1).filter { it.isNotEmpty() },
            monoDetails = false,
            note = null,
            allowLabel = tr("Set", "맞추기"),
        )
    }
    if (category == RiskCategory.CHANGE && summary.startsWith(AlarmTool.TIMER_PREFIX)) {
        val lines = summary.removePrefix(AlarmTool.TIMER_PREFIX).split('\n').map { it.trim() }
        val length = lines.first()
        return ConfirmCopy(
            kicker = tr("Confirm timer", "타이머 확인"),
            question = tr("Start a $length timer?", "$length 타이머를 시작할까요?"),
            details = lines.drop(1).filter { it.isNotEmpty() },
            monoDetails = false,
            note = null,
            allowLabel = tr("Start", "시작"),
        )
    }
    if (category == RiskCategory.CHANGE && summary.startsWith(ContactAdder.CONFIRM_PREFIX)) {
        return ConfirmCopy(
            kicker = tr("Confirm new contact", "연락처 저장 확인"),
            question = tr("Save this contact?", "이 연락처를 저장할까요?"),
            details = summary.removePrefix(ContactAdder.CONFIRM_PREFIX).split('\n').map { it.trim() }.filter { it.isNotEmpty() },
            monoDetails = false,
            note = null,
            allowLabel = tr("Save", "저장"),
        )
    }
    val details = listOf(summary.trim()).filter { it.isNotEmpty() }
    return when (category) {
        RiskCategory.MONEY -> ConfirmCopy(tr("Confirm payment", "결제 확인"), tr("This leads to a payment. Continue?", "결제로 이어지는 동작이에요. 진행할까요?"), details, false, null, tr("Allow payment", "결제 허용"))
        RiskCategory.SECURITY -> ConfirmCopy(tr("Confirm security action", "보안 확인"), tr("This affects your account or permissions. Continue?", "계정·권한에 관한 동작이에요. 진행할까요?"), details, false, null, tr("Allow", "허용"))
        RiskCategory.DELETE -> ConfirmCopy(tr("Confirm delete", "삭제 확인"), tr("This deletes something. Continue?", "지우는 동작이에요. 진행할까요?"), details, false, null, tr("Allow delete", "삭제 허용"))
        RiskCategory.SEND -> ConfirmCopy(tr("Confirm send", "전송 확인"), tr("Send it as is?", "이대로 보낼까요?"), details, false, null, tr("Send", "보내기"))
        RiskCategory.CHANGE -> ConfirmCopy(tr("Confirm change", "변경 확인"), tr("This changes a phone setting. Go ahead?", "폰 설정을 바꿔요. 이대로 할까요?"), details, false, null, tr("Continue", "진행"))
        // K20: a call through a dialer's or messenger's button; the details name the number (ToolExecutor.callLine).
        RiskCategory.CALL -> ConfirmCopy(
            tr("Confirm call", "전화 확인"), tr("This places a call. Continue?", "전화를 거는 동작이에요. 진행할까요?"),
            summary.lines().map { it.trim() }.filter { it.isNotEmpty() }, false, null, tr("Call", "전화 걸기"),
        )
    }
}

/** What a confirmation is about, read from its summary in either app language; the spoken confirmation uses it. */
data class ConfirmSubject(
    val kind: Kind,
    /** Who it goes to: a number, or "name (number)"; null when there is nobody. */
    val recipient: String? = null,
    /** The text that goes out, or the action's own description; null when there is none. */
    val text: String? = null,
    /** Extra lines: an alarm's time and days, a contact's fields, trashed paths. */
    val details: List<String> = emptyList(),
    /** Files to trash, counting the ones not listed. */
    val count: Int = 0,
) {
    enum class Kind { SMS, CALL, ALARM, TIMER, CONTACT, TRASH, OTHER }
}

/**
 * The tools start their summaries with a private-use marker (SmsTool, AlarmTool, CallTool, ContactAdder), then a
 * label in the app language. Matching the marker reads a summary written in either language.
 */
private const val SMS_MARK = '\uE000'
private const val ALARM_MARK = '\uE001'
private const val TIMER_MARK = '\uE002'
private const val CALL_MARK = '\uE003'
private const val CONTACT_MARK = '\uE004'

fun confirmSubject(category: RiskCategory, summary: String): ConfirmSubject {
    if (category == RiskCategory.DELETE) {
        FileModule.parseTrash(summary)?.let { (paths, extra) ->
            return ConfirmSubject(ConfirmSubject.Kind.TRASH, details = paths, count = paths.size + extra)
        }
    }
    val mark = summary.firstOrNull()
    // Drops the marker and its label: "\uE000Send text → " / "\uE001Set alarm: ".
    fun afterLabel(sep: String): String = summary.drop(1).substringAfter(sep, summary.drop(1))
    return when {
        category == RiskCategory.SEND && mark == SMS_MARK -> {
            val rest = afterLabel("→ ")
            ConfirmSubject(ConfirmSubject.Kind.SMS, recipient = rest.substringBefore('\n').trim(), text = rest.substringAfter('\n', ""))
        }
        category == RiskCategory.SEND && mark == MessengerReply.MARK -> {
            val (who, app, body) = MessengerReply.parse(summary)!!
            ConfirmSubject(ConfirmSubject.Kind.SMS, recipient = listOf(who, app).filter { it.isNotEmpty() }.joinToString(", "), text = body)
        }
        category == RiskCategory.SEND && mark == ScreenSend.MARK -> {
            val (who, app, body) = ScreenSend.parse(summary)!!
            ConfirmSubject(ConfirmSubject.Kind.SMS, recipient = listOf(who, app).filter { it.isNotEmpty() }.joinToString(", "), text = body)
        }
        (category == RiskCategory.SEND || category == RiskCategory.CALL) && mark == CALL_MARK -> {
            val rest = afterLabel("→ ")
            val number = rest.substringBefore('\n').trim()
            val name = rest.substringAfter('\n', "").trim()
            ConfirmSubject(ConfirmSubject.Kind.CALL, recipient = if (name.isEmpty()) number else "$name ($number)")
        }
        category == RiskCategory.CHANGE && (mark == ALARM_MARK || mark == TIMER_MARK) -> ConfirmSubject(
            if (mark == ALARM_MARK) ConfirmSubject.Kind.ALARM else ConfirmSubject.Kind.TIMER,
            details = afterLabel(": ").split('\n').map { it.trim() }.filter { it.isNotEmpty() },
        )
        category == RiskCategory.CHANGE && mark == CONTACT_MARK -> ConfirmSubject(
            ConfirmSubject.Kind.CONTACT,
            details = afterLabel("→ ").split('\n').map { it.trim() }.filter { it.isNotEmpty() },
        )
        else -> ConfirmSubject(ConfirmSubject.Kind.OTHER, text = summary.trim().ifEmpty { null })
    }
}
