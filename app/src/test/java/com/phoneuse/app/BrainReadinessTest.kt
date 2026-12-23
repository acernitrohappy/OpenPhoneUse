package com.phoneuse.app

import com.phoneuse.agent.TaskReply
import com.phoneuse.chat.CardsColumn
import com.phoneuse.chat.ReplyExtras
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.model.manager.ModelStatus
import com.phoneuse.pc.PcPairing
import com.phoneuse.privacy.PrivacyPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * GOLOS K39 (K2): a task that gets no brain says why, one reason each — the phone's model not downloaded (or on its
 * way), GOLOS PC not answering with no phone model, the cloud without sign-in — instead of "sign in or add an API key"
 * for all of them. The status stays "not done" (K34).
 */
class BrainReadinessTest {
    private val before = Lang.current

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    private fun phone(download: ModelStatus? = null, pcChosen: Boolean = false, pcReachable: Boolean? = null, cloudAllowed: Boolean = false) =
        BrainReadiness.Facts(AuthMode.LOCAL, configured = false, download = download, pcChosen = pcChosen, pcReachable = pcReachable, cloudAllowed = cloudAllowed)

    // (a) the phone's model

    @Test fun phoneModelNotDownloadedAsksToDownloadNotToSignIn() {
        val p = BrainReadiness.whyNot(phone())
        assertEquals(BrainProblem.PhoneModelMissing, p)
        assertEquals(BrainFix.DOWNLOAD_MODEL, p.fix)
        Lang.choose(AppLanguage.RUSSIAN)
        assertEquals("Модель на телефоне ещё не скачана. Откройте Настройки → Скачать модель (по Wi-Fi)", p.text)
        assertEquals("Скачать модель", p.button)
        // The owner's case from the phone (0.5.0): this exact reply, never the key line.
        val reply = TaskReply.failure(p.text)
        assertEquals("Статус: не выполнено. Модель на телефоне ещё не скачана. Откройте Настройки → Скачать модель (по Wi-Fi)", reply)
        assertFalse(reply.contains("API"))
    }

    @Test fun aDownloadOnTheWayGivesItsPercent() {
        Lang.choose(AppLanguage.RUSSIAN)
        val p = BrainReadiness.whyNot(phone(download = ModelStatus.Downloading(42)))
        assertEquals(BrainProblem.PhoneModelDownloading(42, BrainProblem.PhoneModelDownloading.Stage.DOWNLOADING), p)
        assertEquals("Модель скачивается: 42%. Дождитесь окончания", p.text)
        assertEquals(BrainFix.DOWNLOAD_MODEL, p.fix)
        assertEquals("Показать загрузку", p.button)
        assertEquals(
            "Загрузка модели ждёт Wi-Fi: скачано 7%. Подключитесь к Wi-Fi и дождитесь окончания",
            BrainReadiness.whyNot(phone(download = ModelStatus.Waiting(wifiOnly = true, percent = 7))).text,
        )
        assertEquals(
            BrainProblem.PhoneModelDownloading.Stage.WAITING_NETWORK,
            (BrainReadiness.whyNot(phone(download = ModelStatus.Waiting(wifiOnly = false, percent = 7))) as BrainProblem.PhoneModelDownloading).stage,
        )
        assertEquals("Модель скачана и проверяется: 90%. Дождитесь окончания", BrainReadiness.whyNot(phone(download = ModelStatus.Verifying(90))).text)
        // A finished, failed or never started download is no download on the way.
        for (s in listOf(ModelStatus.Ready, ModelStatus.NotDownloaded(30), ModelStatus.Failed("network", 30), ModelStatus.Unavailable)) {
            assertEquals("$s", BrainProblem.PhoneModelMissing, BrainReadiness.whyNot(phone(download = s)))
        }
    }

    @Test fun englishAndKoreanSayTheSameReason() {
        Lang.choose(AppLanguage.ENGLISH)
        assertTrue(BrainProblem.PhoneModelMissing.text.startsWith("The phone's model is not downloaded yet"))
        Lang.choose(AppLanguage.KOREAN)
        assertFalse(BrainProblem.PhoneModelMissing.text.contains("API"))
    }

    // (b) GOLOS PC chosen but not answering, no phone model

    @Test fun pcNotAnsweringWithoutAPhoneModelHasItsOwnMessage() {
        val p = BrainReadiness.whyNot(phone(pcChosen = true, pcReachable = false, cloudAllowed = true))
        assertEquals(BrainProblem.PcUnavailable, p)
        assertEquals(BrainFix.DOWNLOAD_MODEL, p.fix)
        Lang.choose(AppLanguage.RUSSIAN)
        assertTrue(p.text, p.text.startsWith("Lucirion Voice PC на компьютере не отвечает, а модели на телефоне ещё нет."))
        assertTrue(p.text.contains("Скачать модель (по Wi-Fi)"))
        // A download on the way says so first; GOLOS PC kept off by privacy is no "PC" reason.
        assertTrue(BrainReadiness.whyNot(phone(ModelStatus.Downloading(5), pcChosen = true, pcReachable = false, cloudAllowed = true)) is BrainProblem.PhoneModelDownloading)
        assertEquals(BrainProblem.PhoneModelMissing, BrainReadiness.whyNot(phone(pcChosen = true, pcReachable = false, cloudAllowed = false)))
        // GOLOS PC's "working on the phone's model" line is dropped when the phone has none.
        assertEquals(null, BrainReadiness.withoutPcFallback(PcBrain.UNREACHABLE, PcBrain.UNREACHABLE))
        assertEquals("other", BrainReadiness.withoutPcFallback(PcBrain.UNREACHABLE + "\nother", PcBrain.UNREACHABLE))
    }

    @Test fun pcChosenFollowsThePairing() {
        val p = PcPairing("https://192.168.1.20:11500/", "ABCDEFGHJKMNPQRSTUVW", "ab".repeat(32), "qwen3:8b")
        assertTrue(BrainReadiness.pcChosen(p))
        assertFalse(BrainReadiness.pcChosen(p.copy(enabled = false)))
        assertFalse(BrainReadiness.pcChosen(p.copy(pin = "")))
        assertFalse(BrainReadiness.pcChosen(p.copy(model = "")))
        assertFalse(BrainReadiness.pcChosen(null))
    }

    // (c) the cloud

    @Test fun cloudWithoutSignInKeepsTheOldMessage() {
        for (mode in listOf(AuthMode.CHATGPT, AuthMode.API_KEY, AuthMode.CLAUDE, AuthMode.GROK, AuthMode.GEMINI)) {
            val p = BrainReadiness.whyNot(BrainReadiness.Facts(mode, configured = false, cloudAllowed = true))
            assertEquals("$mode", BrainProblem.CloudSignIn, p)
            assertEquals(BrainFix.OPEN_SETTINGS, p.fix)
        }
        Lang.choose(AppLanguage.RUSSIAN)
        assertEquals("Статус: не выполнено. Войдите или добавьте API-ключ в настройках", TaskReply.failure(BrainProblem.CloudSignIn.text))
        assertEquals(BrainProblem.ComputerNotSetUp, BrainReadiness.whyNot(BrainReadiness.Facts(AuthMode.COMPATIBLE, configured = false)))
    }

    // The home screen's banner: the same reasons, and none when a task could start.

    @Test fun theBannerShowsOnlyWhenATaskCouldNotStart() {
        assertNull(BrainReadiness.problem(BrainReadiness.Facts(AuthMode.LOCAL, configured = true)))
        assertEquals(BrainProblem.PhoneModelMissing, BrainReadiness.problem(phone()))
        // GOLOS PC takes the task: no banner; not asked yet: no nagging on a guess; asked and silent: the reason.
        assertNull(BrainReadiness.problem(phone(pcChosen = true, pcReachable = true, cloudAllowed = true)))
        assertNull(BrainReadiness.problem(phone(pcChosen = true, pcReachable = null, cloudAllowed = true)))
        assertEquals(BrainProblem.PcUnavailable, BrainReadiness.problem(phone(pcChosen = true, pcReachable = false, cloudAllowed = true)))
        // A cloud provider set up but not allowed: the privacy line, as a task would say.
        val off = BrainReadiness.problem(BrainReadiness.Facts(AuthMode.CLAUDE, configured = true, cloudAllowed = false))
        assertEquals(BrainProblem.CloudOff, off)
        assertEquals(PrivacyPolicy.CLOUD_OFF, off!!.text)
        assertNull(BrainReadiness.problem(BrainReadiness.Facts(AuthMode.CLAUDE, configured = true, cloudAllowed = true)))
        assertEquals(BrainProblem.CloudSignIn, BrainReadiness.problem(BrainReadiness.Facts(AuthMode.CLAUDE, configured = false, cloudAllowed = true)))
    }

    @Test fun theMicDoesNotPromiseWhileNotReady() {
        Lang.choose(AppLanguage.RUSSIAN)
        val t = com.phoneuse.ui.home.HomeText
        assertEquals(t.MIC_HINT, t.micHint(false))
        assertEquals(t.MIC, t.micName(false))
        // No examples of tasks while it cannot do them; the heading stays (the e2e flows find the home screen by it).
        assertEquals("Сначала сделайте то, что написано выше", t.micHint(true))
        assertEquals("Скажите, что сделать. Сначала сделайте то, что написано выше", t.micName(true))
        assertFalse(t.micHint(true).contains("Например"))
        // GOLOS K92: that is only where nothing works (cloud chosen, not allowed). Without a neural network the simple
        // commands work, the home screen says so and keeps its examples, which are simple commands.
        val home = File(listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }, "com/phoneuse/ui/home/GolosHome.kt").readText()
        assertTrue(home.contains("val nothingWorks = brainProblem != null && !(quickCommands && brainProblem.simpleWork)"))
    }

    // The chat's button: kept with the reply.

    @Test fun theFixIsStoredWithTheReply() {
        val e = ReplyExtras(brainFix = BrainFix.DOWNLOAD_MODEL.code)
        assertFalse(e.isEmpty)
        val (_, back) = CardsColumn.decode(CardsColumn.encode(emptyList(), e))
        assertEquals(BrainFix.DOWNLOAD_MODEL, BrainFix.of(back.brainFix))
        assertNull(BrainFix.of(null))
        assertNull(BrainFix.of("something else"))
    }

    // Wiring: the runner's no-brain branch goes through the reason, and the old single line is gone.

    @Test fun theRunnerSaysTheReason() {
        val dir = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val runner = File(dir, "com/phoneuse/app/AgentRunner.kt").readText()
        val branch = runner.substringAfter("if (backend == null) {").substringBefore("if (refusal != null) {")
        assertTrue(branch, branch.contains("val why = notReady(st, pcNotice)"))
        assertTrue(branch.contains("st.reply = TaskReply.failure(why)"))
        assertTrue(branch.contains("overlay.update(AgentEvent.Failed(why))"))
        assertFalse(runner.contains("notSignedIn"))
        assertTrue(runner.contains("BrainReadiness.whyNot("))
        assertTrue(runner.contains("brainFix = e.brainFix"))
        val home = File(dir, "com/phoneuse/ui/home/GolosHome.kt").readText()
        // GOLOS K92: above the mic while nothing works; else under it, as an offer.
        val banner = home.indexOf("if (brainProblem != null && nothingWorks) BrainBanner(")
        assertTrue(banner in 0 until home.indexOf("BigMic(voice, label = micTitle)"))
        assertTrue(home.indexOf("if (brainProblem != null && !nothingWorks) BrainBanner(") > home.indexOf("BigMic(voice, label = micTitle)"))
    }
}
