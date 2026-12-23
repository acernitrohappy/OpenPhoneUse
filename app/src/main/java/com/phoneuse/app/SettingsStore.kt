package com.phoneuse.app

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.phoneuse.agent.AnswerLength
import com.phoneuse.agent.Personalization
import com.phoneuse.security.KeystoreSecretBox
import com.phoneuse.security.SecretBox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private val Context.dataStore by preferencesDataStore(name = "settings")

/**
 * The model provider; [COMPATIBLE] is any OpenAI-compatible server at a base URL (see [CompatibleEndpoints]);
 * [LOCAL] is the model file on this phone (model/local, no key and no server).
 */
enum class AuthMode { CHATGPT, API_KEY, CLAUDE, GROK, GEMINI, COMPATIBLE, LOCAL }

enum class ReasoningEffort { LOW, MEDIUM, HIGH }

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Settings "측면 버튼 길게 누르기": suggestions for the screen underneath, or only the input. */
enum class AssistAction { SUGGEST, TYPE }

/** Settings "조작 속도": every settle wait of the agent is multiplied by [waitScale]. */
enum class ControlSpeed(val waitScale: Double) { FAST(0.7), NORMAL(1.0), SLOW(1.4) }

/** Settings "글자 크기": multiplies the system font scale inside the app. */
enum class FontSize(val scale: Float) { DEFAULT(1f), LARGE(1.15f), LARGEST(1.3f) }

/** Settings "펼친 화면에서": the result pane beside the chat, or the chat alone. */
enum class UnfoldedLayout { SIDE_BY_SIDE, CHAT_ONLY }

/** Settings "모델에 보내는 화면 내용": the screen tree and screenshots, or the tree (text) only. */
enum class ScreenContent { ALL, TEXT_ONLY }

/**
 * GOLOS K31, Settings "Instruction": which agent prompt a run sends. [AUTO] = compact for a local model (the one on
 * the phone, or an OpenAI-compatible server on this phone or the local network) and full for the cloud.
 */
enum class InstructionMode { AUTO, COMPACT, FULL }

/** Settings "음성으로 말하기": the speech recognizer's language; [tag] null = the system's. */
enum class VoiceLanguage(val tag: String?) { KOREAN("ko-KR"), ENGLISH("en-US"), SYSTEM(null) }

/**
 * Settings "방해하지 않는 시간": minutes of the day; the span may cross midnight (23:00–07:00).
 * While inside it, GOLOS's own notifications arrive silently.
 */
data class QuietHours(val on: Boolean = true, val startMin: Int = 23 * 60, val endMin: Int = 7 * 60) {
    fun contains(minuteOfDay: Int): Boolean = when {
        !on || startMin == endMin -> false
        startMin < endMin -> minuteOfDay in startMin until endMin
        else -> minuteOfDay >= startMin || minuteOfDay < endMin
    }
}

val MODEL_PRESETS = listOf("gpt-6.1-terra", "gpt-6.1-sol", "gpt-6-astra", "gpt-6-luna", "gpt-5.6-terra")

class SettingsStore internal constructor(
    private val store: DataStore<Preferences>,
    private val secrets: SecretBox,
) {
    constructor(context: Context, secrets: SecretBox = KeystoreSecretBox()) : this(context.applicationContext.dataStore, secrets) {
        // The local provider's model name follows the model the model manager connected (E2B or E4B).
        val app = context.applicationContext
        ModelProviders.connectedLocalModel = {
            com.phoneuse.model.manager.ModelManager.installedLlm(app)?.fileName?.removeSuffix(".litertlm")
        }
    }

    val authMode: Flow<AuthMode> = store.data.map { prefs ->
        prefs[AUTH_MODE]?.let { s -> AuthMode.entries.firstOrNull { it.name == s } } ?: AuthMode.LOCAL // GOLOS 0.5: phone model by default; cloud only by choice
    }

    val apiKey: Flow<String> = store.data
        .onStart { migratePlaintextApiKey() }
        .map { prefs -> prefs[secretKey(KEY_API)]?.let { openSecret(it) } ?: "" }

    /** The chosen model of the chosen provider (each provider keeps its own, see [ModelProviders]). */
    val model: Flow<String> = store.data.map { ModelProviders.chosenModel(it, modeOf(it)) }
    /** Fast mode (priority tier); on until the user turns it off. */
    val fastMode: Flow<Boolean> = store.data.map { it[FAST_MODE] ?: DEFAULT_FAST_MODE }
    val reasoningEffort: Flow<ReasoningEffort> = store.data.map { prefs ->
        prefs[REASONING]?.let { s -> ReasoningEffort.entries.firstOrNull { it.name == s } } ?: ReasoningEffort.MEDIUM
    }

    /** The model-hosted web search tool; on by default. */
    val webSearch: Flow<Boolean> = store.data.map { it[WEB_SEARCH] ?: true }

    /** Board Usage: routines run on [ROUTINE_LIGHT_MODEL] instead of the chosen model; off by default. */
    val routineLightModel: Flow<Boolean> = store.data.map { it[ROUTINE_LIGHT] ?: false }

    /**
     * Board Usage "빠른 도우미": the main model may hand mechanical phone work (scrolling a list, collecting items)
     * to [HELPER_MODEL] while it keeps every decision; on by default.
     */
    val helperModel: Flow<Boolean> = store.data.map { it[HELPER] ?: true }

    /** The model a routine run should use. */
    val routineModel: Flow<String> = store.data.map { prefs ->
        ModelProviders.routineModel(prefs, modeOf(prefs), light = prefs[ROUTINE_LIGHT] == true)
    }

    /** The API key of [mode] (Claude, Grok, Gemini or OpenAI); empty when none is saved. */
    fun providerKey(mode: AuthMode): Flow<String> {
        val name = ModelProviders.secretName(mode) ?: return flowOf("")
        return if (name == KEY_API) apiKey else store.data.map { prefs -> prefs[secretKey(name)]?.let { secrets.open(it) } ?: "" }
    }

    /** [AuthMode.COMPATIBLE]'s server, a base URL ending with a slash; empty until one is saved. */
    val compatibleBaseUrl: Flow<String> = store.data.map { it[COMPATIBLE_BASE_URL] ?: "" }

    /**
     * Saves [baseUrl] (already [CompatibleEndpoints.parse]d). Another server has other model ids, so the model
     * picked for the old one and the one its list offered are dropped.
     */
    suspend fun setCompatibleBaseUrl(baseUrl: String) {
        store.edit { prefs ->
            if (prefs[COMPATIBLE_BASE_URL] == baseUrl) return@edit
            prefs[COMPATIBLE_BASE_URL] = baseUrl
            prefs.remove(ModelProviders.modelPref(AuthMode.COMPATIBLE))
            prefs.remove(ModelProviders.autoPref(AuthMode.COMPATIBLE))
            prefs.remove(ModelProviders.autoLightPref(AuthMode.COMPATIBLE))
        }
    }

    suspend fun setProviderKey(mode: AuthMode, v: String) {
        val name = ModelProviders.secretName(mode) ?: return
        if (name == KEY_API) setApiKey(v) else writeSecret(name, v.trim().ifEmpty { null })
    }

    /** Board Memory "기억 끄기": memories are neither put into the prompt nor saved; on by default. */
    val memoryEnabled: Flow<Boolean> = store.data.map { it[MEMORY_ON] ?: true }

    /** Settings "대화에서 자동으로 기억": the prompt asks the model to remember new facts; on by default. */
    val autoRemember: Flow<Boolean> = store.data.map { it[AUTO_REMEMBER] ?: true }

    /** Settings "말투와 호칭" and "나에 대해 알려주기". */
    val personalization: Flow<Personalization> = store.data.map { prefs ->
        Personalization(
            callName = prefs[CALL_NAME] ?: "",
            polite = prefs[POLITE] ?: true,
            length = prefs[ANSWER_LENGTH]?.let { s -> AnswerLength.entries.firstOrNull { it.name == s } } ?: AnswerLength.NORMAL,
            about = prefs[ABOUT_ME] ?: "",
        )
    }

    val themeMode: Flow<ThemeMode> = store.data.map { prefs ->
        prefs[THEME]?.let { s -> ThemeMode.entries.firstOrNull { it.name == s } } ?: ThemeMode.SYSTEM
    }

    /** Settings "대화 기록 보관": days to keep a conversation after its last message; 0 = forever (the default). */
    val retentionDays: Flow<Int> = store.data.map { prefs -> prefs[RETENTION]?.takeIf { it in RETENTION_OPTIONS } ?: 0 }

    /** GOLOS K57: days the message journal (digest.db) keeps a message; [JOURNAL_DAYS_OPTIONS], 30 by default. */
    val journalDays: Flow<Int> = store.data.map { prefs -> prefs[JOURNAL_DAYS]?.takeIf { it in JOURNAL_DAYS_OPTIONS } ?: DEFAULT_JOURNAL_DAYS }

    /**
     * Settings "알람 · 배경화면 바꾸기 전 확인" (stored under the old "confirm_send" key, so a choice made before stays):
     * CHANGE (alarm, wallpaper) asks first; on by default. SEND (messages, mail, posts), MONEY, SECURITY and DELETE
     * always ask, whatever this says (see agent/ConfirmPolicyGate.kt).
     */
    val confirmSend: Flow<Boolean> = store.data.map { it[CONFIRM_SEND] ?: true }

    /**
     * Settings "AI 안전 검사": the acting model's own declaration of what a tap or typing will do counts on top of the
     * keyword checks (see agent/RiskJudge.kt); read at run start; on by default. Off = keywords only.
     */
    val riskJudge: Flow<Boolean> = store.data.map { it[RISK_JUDGE] ?: true }

    /** Settings "알림 내용 분석": notification text goes to the model to sort payments, parcels and replies (on by default). */
    val understandNotifications: Flow<Boolean> = store.data.map { it[UNDERSTAND_NOTIFICATIONS] ?: true }

    val assistAction: Flow<AssistAction> = store.data.map { prefs -> enumOf(prefs[ASSIST_ACTION], AssistAction.SUGGEST) }
    val controlSpeed: Flow<ControlSpeed> = store.data.map { prefs -> enumOf(prefs[CONTROL_SPEED], ControlSpeed.NORMAL) }

    /** Settings "오늘 요약 받기": minute of the day for the daily digest notification; -1 = off. */
    val summaryMinute: Flow<Int> = store.data.map { prefs -> prefs[SUMMARY_MINUTE]?.takeIf { it in -1 until DAY_MINUTES } ?: DEFAULT_SUMMARY_MINUTE }

    val quietHours: Flow<QuietHours> = store.data.map { prefs ->
        QuietHours(
            on = prefs[QUIET_ON] ?: true,
            startMin = prefs[QUIET_START]?.takeIf { it in 0 until DAY_MINUTES } ?: QuietHours().startMin,
            endMin = prefs[QUIET_END]?.takeIf { it in 0 until DAY_MINUTES } ?: QuietHours().endMin,
        )
    }

    val fontSize: Flow<FontSize> = store.data.map { prefs -> enumOf(prefs[FONT_SIZE], FontSize.DEFAULT) }
    val unfoldedLayout: Flow<UnfoldedLayout> = store.data.map { prefs -> enumOf(prefs[UNFOLDED], UnfoldedLayout.SIDE_BY_SIDE) }
    val voiceLanguage: Flow<VoiceLanguage> = store.data.map { prefs -> enumOf(prefs[VOICE_LANG], DEFAULT_VOICE_LANGUAGE) }

    /** Settings "답 소리 내어 읽기": replies are read aloud when a run ends; off by default. */
    val readAloud: Flow<Boolean> = store.data.map { it[READ_ALOUD] ?: false }

    /**
     * GOLOS K65 Settings «Без экрана» (off by default): for someone who does not look at the screen. Every answer is read
     * aloud (cleaned of marks, emoji and links), a task that acted ends with a brief look at the new screen, and the model
     * is asked for short spoken answers. Turning it on turns [readAloud] on too.
     */
    val eyesFree: Flow<Boolean> = store.data.map { it[EYES_FREE] ?: false }

    /**
     * Settings "Voice confirmation": a confirmation card is also read out and answered by voice ("yes", "no",
     * "stop"). On by default, whatever [readAloud] says: the user may not see the screen.
     */
    val voiceConfirm: Flow<Boolean> = store.data.map { it[VOICE_CONFIRM] ?: true }

    /**
     * Settings "Only local voice": speech is recognised and read only by the downloaded on-phone models
     * (voice/VoiceEngines), never by the system's recognizer or a network voice, which on many phones send audio or text to a
     * server; until a voice is downloaded the phone's own voices that need no network read (GOLOS K92).
     * Without a local model there is then no voice input, and the app says to download one. Off by default.
     */
    /** Settings "Only local voice": on until the user turns it off (K20, audit finding 5). */
    val localVoiceOnly: Flow<Boolean> = store.data.map { it[LOCAL_VOICE_ONLY] ?: LOCAL_VOICE_ONLY_DEFAULT }

    /**
     * Settings "App language": the language chosen in the app, or null to follow the device. Android 13+ keeps the
     * choice itself (per-app language); this copy is for Android 11 and 12, which have none.
     */
    val appLanguage: Flow<com.phoneuse.i18n.AppLanguage?> = store.data.map { prefs ->
        prefs[APP_LANGUAGE]?.let { n -> com.phoneuse.i18n.AppLanguage.entries.firstOrNull { it.name == n } }
    }
    val screenContent: Flow<ScreenContent> = store.data.map { prefs -> enumOf(prefs[SCREEN_CONTENT], ScreenContent.ALL) }

    /** GOLOS K31: the agent prompt to send (see [InstructionMode]); [InstructionMode.AUTO] by default. */
    val instructionMode: Flow<InstructionMode> = store.data.map { prefs -> enumOf(prefs[INSTRUCTION_MODE], InstructionMode.AUTO) }

    /**
     * Settings "Allow the cloud model" (GOLOS K08): off by default. While off, a task on a cloud provider is refused
     * (com.phoneuse.privacy.PrivacyPolicy); on, a task may send its request and the screen, and personal data only
     * after a confirmation card. Background work never uses a cloud provider either way.
     */
    val cloudAllowed: Flow<Boolean> = store.data.map { it[CLOUD_ALLOWED] ?: false }

    /**
     * GOLOS K42, Settings › Brain › "Auto (hybrid)": a task starts on the phone (or the paired computer); when that
     * model could not do it, GOLOS asks whether to do this one task in the cloud. Off by default. Counts only while
     * the phone is the chosen brain ([AuthMode.LOCAL], see [HybridCloud.active]). A "yes" is for one task: it never
     * turns [cloudAllowed] on.
     */
    val brainHybrid: Flow<Boolean> = store.data.map { it[BRAIN_HYBRID] ?: false }

    /**
     * GOLOS K43, Settings › Brain › "Quick commands without the neural network": simple requests (open an app, an alarm,
     * a timer, new messages, a call with its card, the time) are done by the code at once, without the model. On by default.
     */
    val quickCommands: Flow<Boolean> = store.data.map { it[QUICK_COMMANDS] ?: true }

    /** GOLOS K62, Settings › Check and log › Speed: the shared report carries the first 30 characters of each task. Off by default. */
    val speedPhrase: Flow<Boolean> = store.data.map { it[SPEED_PHRASE] ?: false }

    /**
     * GOLOS K62 «Ускорение: повторное использование контекста»: the phone's model goes on in its open conversation when
     * only older screens were shortened (see LocalRuntime). Off by default until it is checked on the phone.
     */
    val speedReuse: Flow<Boolean> = store.data.map { it[SPEED_REUSE] ?: false }

    /**
     * GOLOS K69 «Короткие ответы модели»: the phone's model writes the tool call alone, without thinking aloud, capped
     * per action step (model/local ShortReplies). Off by default until it is checked on the phone (S8 compares).
     */
    val speedShort: Flow<Boolean> = store.data.map { it[SPEED_SHORT] ?: false }

    /**
     * GOLOS K55, Settings › Cloud › Gemini «Отправлять в облако картинку экрана»: off by default ([GEMINI_SCREEN_IMAGE_DEFAULT]).
     * Off, a task on Gemini works from the list of screen elements only (less traffic, faster answers on the free tier);
     * on, the screenshot goes too, as [screenContent] says.
     */
    val geminiScreenImage: Flow<Boolean> = store.data.map { it[GEMINI_SCREEN_IMAGE] ?: GEMINI_SCREEN_IMAGE_DEFAULT }

    /** K42: the cloud provider the hybrid brain offers; null = the first one with a sign-in or a key. */
    val hybridCloud: Flow<AuthMode?> = store.data.map { prefs -> prefs[HYBRID_CLOUD]?.let { s -> AuthMode.entries.firstOrNull { it.name == s } } }

    /** K42, Settings › Privacy: how many tasks have gone to a cloud model on this phone. */
    val cloudTasks: Flow<Int> = store.data.map { it[CLOUD_TASKS] ?: 0 }

    /** K42, Settings › Cloud: the limits on cloud tasks a day and a month, and what was used (CloudBudget). */
    val cloudDayLimit: Flow<Int> = store.data.map { it[CLOUD_DAY_LIMIT]?.takeIf { n -> n > 0 } ?: com.phoneuse.privacy.CloudBudget.DAY_DEFAULT }
    val cloudMonthLimit: Flow<Int> = store.data.map { it[CLOUD_MONTH_LIMIT]?.takeIf { n -> n > 0 } ?: com.phoneuse.privacy.CloudBudget.MONTH_DEFAULT }
    val cloudUsage: Flow<com.phoneuse.privacy.CloudBudget.Usage> = store.data.map { usageOf(it) }

    private fun usageOf(p: Preferences) = com.phoneuse.privacy.CloudBudget.Usage(
        p[CLOUD_DAY] ?: 0L, p[CLOUD_DAY_TASKS] ?: 0, p[CLOUD_MONTH] ?: 0, p[CLOUD_MONTH_TASKS] ?: 0, p[CLOUD_MONTH_TOKENS] ?: 0L,
    )

    private fun writeUsage(p: androidx.datastore.preferences.core.MutablePreferences, u: com.phoneuse.privacy.CloudBudget.Usage) {
        p[CLOUD_DAY] = u.day
        p[CLOUD_DAY_TASKS] = u.dayTasks
        p[CLOUD_MONTH] = u.month
        p[CLOUD_MONTH_TASKS] = u.monthTasks
        p[CLOUD_MONTH_TOKENS] = u.monthTokens
    }

    /** K42: the chosen model of [mode], whichever provider is chosen now (the hybrid brain's cloud run). */
    fun modelOf(mode: AuthMode): Flow<String> = store.data.map { ModelProviders.chosenModel(it, mode) }

    /** K42: the light model of [mode] (null: none), whichever provider is chosen now. */
    fun lightModelOf(mode: AuthMode): Flow<String?> = store.data.map { ModelProviders.lightModel(it, mode) }

    /**
     * Settings "Maps from the internet" (K29, audit finding 11): off by default. While off, a places card or a
     * routine's area shows no map until the user taps "Show map" on it (tiles come from tile.openstreetmap.org,
     * which sees the area, the IP and the app). On, maps load by themselves.
     */
    val mapsOnline: Flow<Boolean> = store.data.map { it[MAPS_ONLINE] ?: MAPS_ONLINE_DEFAULT }

    val notificationsAsked: Flow<Boolean> = store.data.map { it[NOTIF_ASKED] ?: false }

    suspend fun markNotificationsAsked() {
        store.edit { it[NOTIF_ASKED] = true }
    }

    /** True the first time only: the one-time "You're using your ChatGPT plan" confirmation is due. */
    suspend fun claimPlanWelcome(): Boolean {
        var first = false
        store.edit {
            first = it[PLAN_WELCOME] != true
            it[PLAN_WELCOME] = true
        }
        return first
    }

    /** When automatic requests on the ChatGPT plan may go again, in epoch ms; 0 when they aren't paused. See [PlanPause]. */
    val planPausedUntil: Flow<Long> = store.data.map { it[PLAN_PAUSED_UNTIL] ?: 0L }

    suspend fun setPlanPausedUntil(v: Long) {
        store.edit { it[PLAN_PAUSED_UNTIL] = v }
    }

    suspend fun readSecret(key: String): String? {
        if (key == KEY_API) migratePlaintextApiKey()
        val sealed = store.data.first()[secretKey(key)] ?: return null
        return openSecret(sealed)
    }

    /**
     * The stored value can't be read now, and neither can one sealed this moment: the Keystore is in trouble for now and
     * the value isn't lost, so it shouldn't be replaced. An old value alone unreadable is gone for good (a key reset).
     */
    suspend fun secretInTrouble(key: String): Boolean {
        val sealed = store.data.first()[secretKey(key)] ?: return false
        if (openSecret(sealed) != null) return false
        return runCatching { openSecret(sealSecret("probe")) }.getOrNull() == null
    }

    /** null deletes the stored value. */
    suspend fun writeSecret(key: String, value: String?) {
        if (value == null) {
            store.edit { it.remove(secretKey(key)) }
        } else {
            val sealed = sealSecret(value)
            store.edit { it[secretKey(key)] = sealed }
        }
    }

    /**
     * Deletes the stored values of sign-ins the app no longer has, so no unused credentials stay on the device. They
     * are removed without being opened: a value this install can't decrypt goes too, and nothing can reach a log.
     */
    suspend fun dropRetiredSecrets() {
        if (RETIRED_SECRETS.none { it in store.data.first() }) return
        store.edit { prefs -> RETIRED_SECRETS.forEach { prefs.remove(it) } }
    }

    /** Deletes the stored values of settings the app no longer has. */
    suspend fun dropRetiredPrefs() {
        if (RETIRED_PREFS.none { it in store.data.first() }) return
        store.edit { prefs -> RETIRED_PREFS.forEach { prefs.remove(it) } }
    }

    suspend fun setAuthMode(v: AuthMode) {
        store.edit { it[AUTH_MODE] = v.name }
    }

    suspend fun setApiKey(v: String) {
        val key = v.trim()
        writeSecret(KEY_API, key.ifEmpty { null })
        store.edit { it.remove(LEGACY_API_KEY) }
    }

    /** Keeps [v] as the chosen model, also when it is today's newest; empty = back to [setModelAuto]. */
    suspend fun setModel(v: String) {
        store.edit { prefs ->
            val key = ModelProviders.modelPref(modeOf(prefs))
            val id = v.trim()
            if (id.isEmpty()) prefs.remove(key) else prefs[key] = id
        }
    }

    /** "자동": no model is kept, so the newest of the default's family is used (see [ModelUpgrade]). */
    suspend fun setModelAuto() {
        store.edit { prefs -> prefs.remove(ModelProviders.modelPref(modeOf(prefs))) }
    }

    /** True while no model is chosen and the newest is followed. */
    val modelAuto: Flow<Boolean> = store.data.map { it[ModelProviders.modelPref(modeOf(it))].isNullOrBlank() }

    /** Keeps the newest default and light model of [mode] that its own model list [listed] holds. */
    suspend fun rememberListedModels(mode: AuthMode, listed: List<String>) {
        if (listed.isEmpty()) return
        val (default, light) = ModelProviders.upgrades(mode, listed)
        store.edit { prefs ->
            if (default != null) prefs[ModelProviders.autoPref(mode)] = default else prefs.remove(ModelProviders.autoPref(mode))
            if (light != null) prefs[ModelProviders.autoLightPref(mode)] = light else prefs.remove(ModelProviders.autoLightPref(mode))
        }
    }

    /** The quick model of the chosen provider, following its newest; null = it has none. */
    val lightModel: Flow<String?> = store.data.map { ModelProviders.lightModel(it, modeOf(it)) }

    private fun modeOf(prefs: Preferences): AuthMode =
        prefs[AUTH_MODE]?.let { s -> AuthMode.entries.firstOrNull { it.name == s } } ?: AuthMode.LOCAL // GOLOS 0.5: phone model by default; cloud only by choice

    suspend fun setFastMode(v: Boolean) {
        store.edit { it[FAST_MODE] = v }
    }

    suspend fun setReasoningEffort(v: ReasoningEffort) {
        store.edit { it[REASONING] = v.name }
    }

    suspend fun setWebSearch(v: Boolean) {
        store.edit { it[WEB_SEARCH] = v }
    }

    suspend fun setRoutineLightModel(v: Boolean) {
        store.edit { it[ROUTINE_LIGHT] = v }
    }

    suspend fun setHelperModel(v: Boolean) {
        store.edit { it[HELPER] = v }
    }

    /** Whether the one-time notice about notification analysis was shown. */
    val understandNoticeShown: Flow<Boolean> = store.data.map { it[UNDERSTAND_NOTICE] ?: false }

    /** The one-time offer to download the voice models was answered (K20, see voice/VoiceModelsNotice). */
    val voiceModelsNoticeShown: Flow<Boolean> = store.data.map { it[VOICE_MODELS_NOTICE] ?: false }

    suspend fun markVoiceModelsNoticeShown() {
        store.edit { it[VOICE_MODELS_NOTICE] = true }
    }

    suspend fun markUnderstandNoticeShown() {
        store.edit { it[UNDERSTAND_NOTICE] = true }
    }

    suspend fun setUnderstandNotifications(v: Boolean) {
        store.edit { it[UNDERSTAND_NOTIFICATIONS] = v }
    }

    suspend fun setRiskJudge(v: Boolean) {
        store.edit { it[RISK_JUDGE] = v }
    }

    suspend fun setMemoryEnabled(v: Boolean) {
        store.edit { it[MEMORY_ON] = v }
    }

    suspend fun setAutoRemember(v: Boolean) {
        store.edit { it[AUTO_REMEMBER] = v }
    }

    suspend fun setPersonalization(v: Personalization) {
        store.edit {
            it[CALL_NAME] = v.callName.trim().take(30)
            it[POLITE] = v.polite
            it[ANSWER_LENGTH] = v.length.name
            it[ABOUT_ME] = v.about.trim().take(Personalization.ABOUT_MAX)
        }
    }

    suspend fun setThemeMode(v: ThemeMode) {
        store.edit { it[THEME] = v.name }
    }

    suspend fun setRetentionDays(v: Int) {
        require(v in RETENTION_OPTIONS)
        store.edit { it[RETENTION] = v }
    }

    suspend fun setJournalDays(v: Int) {
        require(v in JOURNAL_DAYS_OPTIONS)
        store.edit { it[JOURNAL_DAYS] = v }
    }

    suspend fun setConfirmSend(v: Boolean) {
        store.edit { it[CONFIRM_SEND] = v }
    }

    suspend fun setAssistAction(v: AssistAction) {
        store.edit { it[ASSIST_ACTION] = v.name }
    }

    suspend fun setControlSpeed(v: ControlSpeed) {
        store.edit { it[CONTROL_SPEED] = v.name }
    }

    suspend fun setSummaryMinute(v: Int) {
        store.edit { it[SUMMARY_MINUTE] = v.coerceIn(-1, DAY_MINUTES - 1) }
    }

    suspend fun setQuietHours(v: QuietHours) {
        store.edit {
            it[QUIET_ON] = v.on
            it[QUIET_START] = v.startMin.coerceIn(0, DAY_MINUTES - 1)
            it[QUIET_END] = v.endMin.coerceIn(0, DAY_MINUTES - 1)
        }
    }

    suspend fun setFontSize(v: FontSize) {
        store.edit { it[FONT_SIZE] = v.name }
    }

    suspend fun setUnfoldedLayout(v: UnfoldedLayout) {
        store.edit { it[UNFOLDED] = v.name }
    }

    suspend fun setVoiceLanguage(v: VoiceLanguage) {
        store.edit { it[VOICE_LANG] = v.name }
    }

    suspend fun setEyesFree(v: Boolean) {
        store.edit {
            it[EYES_FREE] = v
            if (v) it[READ_ALOUD] = true
        }
    }

    suspend fun setReadAloud(v: Boolean) {
        store.edit { it[READ_ALOUD] = v }
    }

    suspend fun setVoiceConfirm(v: Boolean) {
        store.edit { it[VOICE_CONFIRM] = v }
    }

    suspend fun setLocalVoiceOnly(on: Boolean) {
        store.edit { it[LOCAL_VOICE_ONLY] = on }
    }

    /** null = follow the device. */
    suspend fun setAppLanguage(v: com.phoneuse.i18n.AppLanguage?) {
        store.edit { if (v == null) it.remove(APP_LANGUAGE) else it[APP_LANGUAGE] = v.name }
    }

    suspend fun setScreenContent(v: ScreenContent) {
        store.edit { it[SCREEN_CONTENT] = v.name }
    }

    suspend fun setInstructionMode(v: InstructionMode) {
        store.edit { it[INSTRUCTION_MODE] = v.name }
    }

    suspend fun setCloudAllowed(v: Boolean) {
        store.edit { it[CLOUD_ALLOWED] = v }
    }

    suspend fun setBrainHybrid(v: Boolean) {
        store.edit { it[BRAIN_HYBRID] = v }
    }

    suspend fun setGeminiScreenImage(v: Boolean) {
        store.edit { it[GEMINI_SCREEN_IMAGE] = v }
    }

    suspend fun setQuickCommands(v: Boolean) {
        store.edit { it[QUICK_COMMANDS] = v }
    }

    suspend fun setSpeedPhrase(v: Boolean) {
        store.edit { it[SPEED_PHRASE] = v }
    }

    suspend fun setSpeedReuse(v: Boolean) {
        store.edit { it[SPEED_REUSE] = v }
    }

    suspend fun setSpeedShort(v: Boolean) {
        store.edit { it[SPEED_SHORT] = v }
    }

    /** K42: [mode] must be a cloud provider; null = the first one configured. */
    suspend fun setHybridCloud(mode: AuthMode?) {
        store.edit { if (mode == null) it.remove(HYBRID_CLOUD) else it[HYBRID_CLOUD] = mode.name }
    }

    /** K42: one more task went to a cloud model (the total, and today's and this month's for the limits). */
    suspend fun addCloudTask(today: java.time.LocalDate = java.time.LocalDate.now()) {
        store.edit {
            it[CLOUD_TASKS] = (it[CLOUD_TASKS] ?: 0) + 1
            writeUsage(it, usageOf(it).plusTask(today))
        }
    }

    /** K42: the tokens a cloud provider reported for a task (usage of its answers). */
    suspend fun addCloudTokens(tokens: Long, today: java.time.LocalDate = java.time.LocalDate.now()) {
        if (tokens <= 0) return
        store.edit { writeUsage(it, usageOf(it).plusTokens(today, tokens)) }
    }

    suspend fun setCloudDayLimit(v: Int) {
        store.edit { it[CLOUD_DAY_LIMIT] = v }
    }

    suspend fun setCloudMonthLimit(v: Int) {
        store.edit { it[CLOUD_MONTH_LIMIT] = v }
    }

    suspend fun setMapsOnline(v: Boolean) {
        store.edit { it[MAPS_ONLINE] = v }
    }

    // Keystore AES-GCM is a Binder call (keystore2 / StrongBox): never on the caller's thread, which may be Main.
    private suspend fun openSecret(sealed: String): String? = withContext(Dispatchers.IO) { secrets.open(sealed) }

    private suspend fun sealSecret(plain: String): String = withContext(Dispatchers.IO) { secrets.seal(plain) }

    /** Older versions stored the key in plaintext; move it into encrypted storage and drop the plaintext. */
    private suspend fun migratePlaintextApiKey() {
        val legacy = store.data.first()[LEGACY_API_KEY] ?: return
        val sealed = if (legacy.isBlank()) null else sealSecret(legacy)
        store.edit { prefs ->
            if (sealed != null && prefs[secretKey(KEY_API)] == null) prefs[secretKey(KEY_API)] = sealed
            prefs.remove(LEGACY_API_KEY)
        }
    }

    companion object {
        const val DEFAULT_MODEL = "gpt-6.1-terra"
        const val DEFAULT_FAST_MODE = true
        /** "Only local voice" until the user turns it off (K20, audit finding 5). */
        const val LOCAL_VOICE_ONLY_DEFAULT = true
        /** Maps load tiles from the internet only after a tap, until the user turns this on (K29, audit finding 11). */
        const val MAPS_ONLINE_DEFAULT = false
        /** Dictation follows the device language until the user picks one. */
        val DEFAULT_VOICE_LANGUAGE: VoiceLanguage = VoiceLanguage.SYSTEM
        /** The lighter preset routines use when "루틴은 가벼운 모델로" is on. */
        const val ROUTINE_LIGHT_MODEL = "gpt-6-luna"
        /** The fast helper's model: quick, with a large quota. */
        const val HELPER_MODEL = ROUTINE_LIGHT_MODEL
        const val KEY_API = "api_key"
        /** Sign in with ChatGPT plan usage: the sign-in, each account's registration and this install's host id. */
        const val KEY_PLAN_TOKENS = "chatgpt_plan_tokens"
        const val KEY_PLAN_REGISTRATIONS = "chatgpt_plan_registrations"
        /** The one client id per install of earlier builds; becomes a registration when next read. */
        const val KEY_PLAN_CLIENT = "chatgpt_plan_client"
        const val KEY_PLAN_HOST = "chatgpt_plan_host"

        private val LEGACY_API_KEY = stringPreferencesKey("api_key")
        /** The older ChatGPT sign-in's tokens; see [dropRetiredSecrets]. */
        private val RETIRED_SECRETS = listOf(stringPreferencesKey("secret_chatgpt_tokens"))
        /** The usage limit's alert and fast-mode cut switches; see [dropRetiredPrefs]. */
        private val RETIRED_PREFS = listOf(booleanPreferencesKey("usage_alert_80"), booleanPreferencesKey("usage_auto_fast_off"))
        private val NOTIF_ASKED = booleanPreferencesKey("notifications_asked")
        private val PLAN_WELCOME = booleanPreferencesKey("plan_welcome_shown")
        private val PLAN_PAUSED_UNTIL = longPreferencesKey("plan_paused_until")
        private val AUTH_MODE = stringPreferencesKey("auth_mode")
        private val COMPATIBLE_BASE_URL = stringPreferencesKey("compatible_base_url")
        private val FAST_MODE = booleanPreferencesKey("fast_mode")
        private val REASONING = stringPreferencesKey("reasoning_effort")
        private val THEME = stringPreferencesKey("theme_mode")
        private val WEB_SEARCH = booleanPreferencesKey("web_search")
        private val ROUTINE_LIGHT = booleanPreferencesKey("routine_light_model")
        private val HELPER = booleanPreferencesKey("helper_model")
        private val MEMORY_ON = booleanPreferencesKey("memory_enabled")
        private val AUTO_REMEMBER = booleanPreferencesKey("auto_remember")
        private val CALL_NAME = stringPreferencesKey("call_name")
        private val POLITE = booleanPreferencesKey("polite")
        private val ANSWER_LENGTH = stringPreferencesKey("answer_length")
        private val ABOUT_ME = stringPreferencesKey("about_me")

        /** "대화 기록 보관" choices in days; 0 = forever. */
        val RETENTION_OPTIONS = listOf(30, 90, 365, 0)
        // 20:00, an hour before the DELIVERY nudge's 21:00 spending total, so the two never arrive together.
        const val DEFAULT_SUMMARY_MINUTE = 20 * 60
        const val DAY_MINUTES = 24 * 60

        private val RETENTION = intPreferencesKey("retention_days")

        /** K57: the message journal's choices in days. */
        val JOURNAL_DAYS_OPTIONS = listOf(7, 30, 90)
        const val DEFAULT_JOURNAL_DAYS = 30
        private val JOURNAL_DAYS = intPreferencesKey("journal_days")
        private val CONFIRM_SEND = booleanPreferencesKey("confirm_send")
        private val RISK_JUDGE = booleanPreferencesKey("risk_judge")
        private val UNDERSTAND_NOTIFICATIONS = booleanPreferencesKey("understand_notifications")
        private val UNDERSTAND_NOTICE = booleanPreferencesKey("understand_notice_shown")
        private val VOICE_MODELS_NOTICE = booleanPreferencesKey("voice_models_notice_shown")
        private val ASSIST_ACTION = stringPreferencesKey("assist_action")
        private val CONTROL_SPEED = stringPreferencesKey("control_speed")
        private val SUMMARY_MINUTE = intPreferencesKey("summary_minute")
        private val QUIET_ON = booleanPreferencesKey("quiet_on")
        private val QUIET_START = intPreferencesKey("quiet_start")
        private val QUIET_END = intPreferencesKey("quiet_end")
        private val FONT_SIZE = stringPreferencesKey("font_size")
        private val UNFOLDED = stringPreferencesKey("unfolded_layout")
        private val VOICE_LANG = stringPreferencesKey("voice_language")
        private val READ_ALOUD = booleanPreferencesKey("read_aloud")
        private val EYES_FREE = booleanPreferencesKey("eyes_free") // GOLOS K65
        private val VOICE_CONFIRM = booleanPreferencesKey("voice_confirm")
        private val LOCAL_VOICE_ONLY = booleanPreferencesKey("local_voice_only")
        private val APP_LANGUAGE = stringPreferencesKey("app_language")
        private val SCREEN_CONTENT = stringPreferencesKey("screen_content")
        private val CLOUD_ALLOWED = booleanPreferencesKey("cloud_allowed")
        private val BRAIN_HYBRID = booleanPreferencesKey("brain_hybrid")
        private val QUICK_COMMANDS = booleanPreferencesKey("quick_commands")
        private val SPEED_PHRASE = booleanPreferencesKey("speed_phrase")
        private val SPEED_REUSE = booleanPreferencesKey("speed_reuse")
        private val SPEED_SHORT = booleanPreferencesKey("speed_short")
        private val GEMINI_SCREEN_IMAGE = booleanPreferencesKey("gemini_screen_image")

        /** K55: the screenshot does not go to Gemini unless the owner turns it on. */
        const val GEMINI_SCREEN_IMAGE_DEFAULT = false

        /** K55: whether a run on [mode] sends screenshots: Settings «Screen content» and, for Gemini, its own switch. */
        fun screenshotsFor(mode: AuthMode, screenContent: ScreenContent, geminiImage: Boolean): Boolean =
            screenContent == ScreenContent.ALL && (mode != AuthMode.GEMINI || geminiImage)
        private val HYBRID_CLOUD = stringPreferencesKey("hybrid_cloud")
        private val CLOUD_TASKS = intPreferencesKey("cloud_tasks")
        private val CLOUD_DAY_LIMIT = intPreferencesKey("cloud_day_limit")
        private val CLOUD_MONTH_LIMIT = intPreferencesKey("cloud_month_limit")
        private val CLOUD_DAY = longPreferencesKey("cloud_day")
        private val CLOUD_DAY_TASKS = intPreferencesKey("cloud_day_tasks")
        private val CLOUD_MONTH = intPreferencesKey("cloud_month")
        private val CLOUD_MONTH_TASKS = intPreferencesKey("cloud_month_tasks")
        private val CLOUD_MONTH_TOKENS = longPreferencesKey("cloud_month_tokens")
        private val MAPS_ONLINE = booleanPreferencesKey("maps_online")
        private val INSTRUCTION_MODE = stringPreferencesKey("instruction_mode")

        private inline fun <reified E : Enum<E>> enumOf(name: String?, default: E): E =
            name?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: default

        private fun secretKey(name: String) = stringPreferencesKey("secret_$name")
    }
}

/**
 * [SettingsStore.localVoiceOnly] for code that decides on the spot without suspending (voice/VoiceEngines, on the
 * main thread). From the first [current] call on it follows the setting; that first call reads the stored value
 * once. When the setting cannot be read at all it answers true: no system voice is the safe side.
 */
object LocalVoiceOnly {
    @Volatile private var value: Boolean? = null
    @Volatile private var watching = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private const val FIRST_READ_MS = 1_000L

    fun current(): Boolean {
        value?.let { return it }
        val settings = try {
            AppGraph.settings
        } catch (e: UninitializedPropertyAccessException) {
            return true
        }
        watch(settings)
        return value ?: runCatching {
            runBlocking(Dispatchers.IO) { withTimeoutOrNull(FIRST_READ_MS) { settings.localVoiceOnly.first() } }
        }.getOrNull() ?: true
    }

    @Synchronized
    private fun watch(settings: SettingsStore) {
        if (watching) return
        watching = true
        scope.launch { runCatching { settings.localVoiceOnly.collect { value = it } } }
    }
}
