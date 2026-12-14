package com.phoneuse.privacy

import com.phoneuse.agent.GoalGuard
import com.phoneuse.agent.ModelFault
import com.phoneuse.agent.UserGate
import com.phoneuse.app.AuthMode
import com.phoneuse.app.Source
import com.phoneuse.app.TimedUserGate
import com.phoneuse.chat.Attachment
import com.phoneuse.i18n.tr
import com.phoneuse.risk.RiskCategory

/** GOLOS K42: where a task ran, shown with its result (an icon and words). */
enum class RunPlace {
    PHONE, COMPUTER, CLOUD;

    val icon: String
        get() = when (this) {
            PHONE -> "📱"
            COMPUTER -> "💻"
            CLOUD -> "☁️"
        }

    /** The line on the reply: "📱 Ran on the phone", "☁️ Ran in the cloud · Claude". */
    fun line(provider: String = ""): String = icon + " " + when (this) {
        PHONE -> tr("Ran on the phone", "휴대폰에서 실행했어요")
        COMPUTER -> tr("Ran on my computer", "내 컴퓨터에서 실행했어요")
        CLOUD -> if (provider.isBlank()) tr("Ran in the cloud", "클라우드에서 실행했어요") else tr("Ran in the cloud · $provider", "클라우드에서 실행했어요 · $provider")
    }

    companion object {
        /** The place of a run on [mode]; [computer]: the paired computer (K37), which is an OpenAI-compatible server. */
        fun of(mode: AuthMode, computer: Boolean): RunPlace = when {
            computer -> COMPUTER
            PrivacyPolicy.isLocal(mode) -> PHONE
            mode == AuthMode.COMPATIBLE -> COMPUTER
            else -> CLOUD
        }
    }
}

/**
 * GOLOS K42, the "Auto (hybrid)" brain: a task starts on the phone (or the paired computer). When that model could not
 * do it for a reason of the model ([ModelFault]: circling, the step limit, no tool call, a model error or timeout) and
 * the owner has a cloud provider set up, GOLOS asks on a card, read out like every card: "Do it in the cloud?". Only a
 * "yes" runs this one task again on the cloud model; "no" or no answer in [ASK_TIMEOUT_MS] keeps the local result.
 *
 * What does not change: the yes is for the task, never the switch "Allow the cloud model" (K08); the cloud run is a new
 * conversation that gets only the words of the task ([cloudTask], K09), never the local run's screens, history,
 * attachments or memories; CloudScreenGuard, PrivacyGuard, BankAppPolicy, RiskGuard and every card stay as they are
 * on any cloud run. Never offered: simple requests the code does itself ([simple]), routines and other background
 * work, card buttons, side-button suggestions, a run the user stopped or that ended for another reason.
 */
object HybridBrain {
    /** How long the question waits for an answer; then the local result stays. */
    const val ASK_TIMEOUT_MS = 30_000L

    /** How long a task of the hybrid brain waits for the paired computer to answer; then it starts on the phone. */
    const val PC_WAIT_MS = 3_000L

    /** What to do after a run on the phone or the computer. */
    enum class Offer {
        /** Nothing: the result stays as it is. */
        NONE,

        /** Ask whether to do the task in the cloud. */
        ASK,

        /** The run qualifies but no cloud provider is set up: say that one can be connected in Settings. */
        SUGGEST_SETUP,

        /** No internet: the cloud is not offered (the result says why). */
        OFFLINE,

        /** The owner's limit of cloud tasks is reached ([CloudBudget]): not offered (the result says so). */
        LIMIT,
    }

    /** How a local run ended: [place] (null: it never reached a model), [completed] (COMPLETED), [fault] (ModelFault). */
    data class Ended(val place: RunPlace?, val cancelled: Boolean, val completed: Boolean, val fault: String?)

    /**
     * Whether a run may be offered the cloud at all: typed or spoken by the user just now (APP, ASSIST), not a side
     * button suggestion written from a screen, not a routine (nor a report or anything else nobody asked for just now),
     * and without attachments (they would not go with the task).
     */
    fun interactive(source: Source, suggested: Boolean, routine: Boolean, attachments: Boolean): Boolean =
        (source == Source.APP || source == Source.ASSIST) && !suggested && !routine && !attachments

    /**
     * The offer after a run ([active]: the hybrid brain is on; [cloudReady]: a provider is set up; [online]: the phone
     * reaches the internet; [budget]: the owner's cloud limit).
     */
    fun decide(
        active: Boolean,
        interactive: Boolean,
        task: String,
        ended: Ended,
        cloudReady: Boolean,
        online: Boolean = true,
        budget: CloudBudget.State = CloudBudget.State.OK,
    ): Offer = when {
        !active || !interactive -> Offer.NONE
        ended.cancelled || ended.completed -> Offer.NONE
        ended.place == null || ended.place == RunPlace.CLOUD -> Offer.NONE
        ended.fault == null || ended.fault !in ModelFault.ALL -> Offer.NONE
        simple(task) -> Offer.NONE
        !cloudReady -> Offer.SUGGEST_SETUP
        !online -> Offer.OFFLINE
        budget != CloudBudget.State.OK -> Offer.LIMIT
        else -> Offer.ASK
    }

    /** The line on the local result when there was no internet for the cloud. */
    val OFFLINE_NOTE: String
        get() = tr("No internet: the cloud was not offered.", "인터넷이 없어서 클라우드를 제안하지 않았어요.")

    private val ALARM = Regex("""будильник|таймер|разбуди|alarm|timer|wake me""", RegexOption.IGNORE_CASE)
    private val READ_MESSAGES = Regex(
        """(?:прочитай|прочти|прочесть|зачитай|покажи|read|show)\s.*(?:сообщени|смс|sms|message)|что\s+(?:мне\s+)?(?:пишут|написали)|новые\s+сообщени""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * The requests the code does by itself (K35 GoalGuard: «открой <приложение>»; an alarm or a timer; reading the
     * new messages, read_messages): never sent to the cloud.
     */
    fun simple(task: String): Boolean = GoalGuard.parse(task) != null || ALARM.containsMatchIn(task) || READ_MESSAGES.containsMatchIn(task)

    /** The task as the cloud run gets it: a new conversation (null), only the words, no attachments. */
    data class CloudTask(val conversationId: Long?, val text: String, val attachments: List<Attachment>)

    fun cloudTask(text: String): CloudTask = CloudTask(null, text, emptyList())

    /** The cloud model of the one task the owner said yes to: allowed for this run only, the K08 switch untouched. */
    fun cloudForTask(label: String): CloudModel = CloudModel(label) { true }

    /** The question; [place] is where the task ran, [provider] the cloud provider's name. */
    fun question(place: RunPlace?, provider: String): String {
        val head = if (place == RunPlace.COMPUTER) {
            tr("I couldn't do it on the computer.", "컴퓨터에서 해내지 못했어요.")
        } else {
            tr("I couldn't do it on the phone.", "휴대폰에서 해내지 못했어요.")
        }
        return head + " " + tr(
            "Do it in the cloud with $provider? The cloud gets the text of the task and the screens of apps during the task (never messengers or banks).",
            "$provider 클라우드로 할까요? 클라우드에는 요청 내용과 작업 중인 앱 화면이 가요(메신저와 은행 앱은 제외).",
        )
    }

    /** Asks [question] on [gate] (the run's card, read out where voice confirmation is on); no answer is a "no". */
    suspend fun ask(gate: UserGate, place: RunPlace?, provider: String, timeoutMs: Long = ASK_TIMEOUT_MS): Boolean =
        TimedUserGate(gate, timeoutMs).confirm(RiskCategory.SEND, question(place, provider))

    /** The line on the local result when no cloud provider is set up. */
    val SETUP_HINT: String
        get() = tr(
            "You can connect the cloud in Settings: then Lucirion Voice can do such a task there, each time with your yes.",
            "설정에서 클라우드를 연결할 수 있어요. 그러면 이런 작업을 매번 허락을 받아 클라우드에서 할 수 있어요.",
        )

    /** The line on the local result after a "no" or no answer. */
    val KEPT_LOCAL: String
        get() = tr("The cloud was not used: this is the result from the phone.", "클라우드를 쓰지 않았어요. 휴대폰에서 낸 결과예요.")

    /** The line on the local result after a "yes". */
    val HANDED_OVER: String
        get() = tr("With your yes, the task goes on in the cloud in a new chat.", "허락하셔서 작업을 클라우드의 새 대화에서 이어 가요.")

    /** The line on the cloud result. */
    val CLOUD_RUN: String
        get() = tr(
            "Done again in the cloud with your yes, for this task only: only its words went there, not the chat or the phone's screens.",
            "허락하셔서 이 작업만 클라우드에서 다시 했어요. 요청 내용만 보냈고 대화나 휴대폰 화면은 보내지 않았어요.",
        )

    /** Settings › Privacy: the row with how many tasks went to the cloud. */
    val COUNTER_TITLE: String
        get() = tr("Tasks sent to the cloud", "클라우드로 보낸 작업")
}
