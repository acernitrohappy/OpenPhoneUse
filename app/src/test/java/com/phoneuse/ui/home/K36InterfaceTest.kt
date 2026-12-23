package com.phoneuse.ui.home

import com.phoneuse.app.AuthMode
import com.phoneuse.chat.StepLog
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.ui.settings.CloudText
import com.phoneuse.ui.theme.GolosPalette
import com.phoneuse.ui.theme.GolosSizes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * GOLOS K36: GOLOS's own interface. The theme (colours against WCAG 2.1 AA, sizes, font scale), the home screen's
 * words and status, the brain wording, the first-run setup's logic, and the layout of Settings, checked without a
 * screen. The screenshots of the same screens come from the emulator (golos-k36-snimki.yml).
 */
class K36InterfaceTest {
    private val before = Lang.current

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
    }

    private fun source(path: String): String {
        val src = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        return File(src, "com/phoneuse/$path").readText()
    }

    // 1. Theme

    private fun themes() = listOf(GolosPalette.light, GolosPalette.dark)

    @Test fun theBrandColoursOfK25AreTheThemes() {
        assertEquals(0xFF0E1A2BL, GolosPalette.dark.bg)
        assertEquals(0xFF3DDC97L, GolosPalette.dark.accent)
        assertEquals(0xFF3DDC97L, GolosPalette.dark.primary)
        assertEquals(0xFF0E1A2BL, GolosPalette.light.text)
        assertEquals(0xFF0E1A2BL, GolosPalette.light.primary)
    }

    @Test fun everyTextColourMeetsWcagAaOnTheBackgroundAndOnCards() {
        for (t in themes()) {
            val texts = mapOf(
                "text" to t.text, "textSub" to t.textSub, "text2" to t.text2, "accentText" to t.accentText,
                "danger" to t.danger, "money" to t.money, "liveText" to t.liveText, "memoryText" to t.memoryText,
                "success" to t.success, "secure" to t.secure,
            )
            for ((name, color) in texts) for ((ground, bg) in mapOf("bg" to t.bg, "surface" to t.surface, "sunken" to t.sunken)) {
                val ratio = GolosPalette.contrast(color, bg)
                assertTrue("${if (t.dark) "dark" else "light"} $name on $ground: $ratio", ratio >= GolosPalette.AA_TEXT)
            }
            // Text on the soft fills it is drawn on.
            assertTrue(GolosPalette.contrast(t.accentText, t.accentSoft) >= GolosPalette.AA_TEXT)
            assertTrue(GolosPalette.contrast(t.liveText, t.liveBg) >= GolosPalette.AA_TEXT)
            assertTrue(GolosPalette.contrast(t.danger, t.dangerSoft) >= GolosPalette.AA_TEXT)
            assertTrue(GolosPalette.contrast(t.text, t.bubble) >= GolosPalette.AA_TEXT)
        }
    }

    @Test fun buttonsAndTheirLabelsMeetWcagAa() {
        for (t in themes()) {
            // Mic, send, primary buttons.
            assertTrue(GolosPalette.contrast(t.onPrimary, t.primary) >= GolosPalette.AA_TEXT)
            // The large Stop: the background colour on danger (TaskStatusPanel).
            val stopText = if (t.dark) t.bg else t.surface
            assertTrue(GolosPalette.contrast(stopText, t.danger) >= GolosPalette.AA_TEXT)
            // The parts of controls (WCAG 1.4.11): the mic disc, the live dot, input borders, a switch that is off.
            for ((name, part) in mapOf("primary" to t.primary, "accent" to t.accent, "agentDot" to t.agentDot, "inputBorder" to t.inputBorder, "switchOff" to t.switchOff, "radioOff" to t.radioOff)) {
                for (bg in listOf(t.bg, t.surface)) {
                    val ratio = GolosPalette.contrast(part, bg)
                    assertTrue("${if (t.dark) "dark" else "light"} $name: $ratio", ratio >= GolosPalette.AA_UI)
                }
            }
        }
    }

    @Test fun contrastIsComputedAsWcagDefinesIt() {
        assertEquals(21.0, GolosPalette.contrast(0xFF000000, 0xFFFFFFFF), 0.01)
        assertEquals(1.0, GolosPalette.contrast(0xFF3DDC97, 0xFF3DDC97), 0.0001)
        // #767676 on white is the classic 4.54:1.
        assertEquals(4.54, GolosPalette.contrast(0xFF767676, 0xFFFFFFFF), 0.01)
    }

    @Test fun tapTargetsAndTextSizes() {
        assertTrue(GolosSizes.MIN_TOUCH_DP >= 48)
        assertTrue(GolosSizes.MAIN_ACTION_DP >= 72)
        assertTrue(GolosSizes.MIC_DP >= GolosSizes.MAIN_ACTION_DP)
        assertTrue(GolosSizes.STOP_DP >= GolosSizes.MAIN_ACTION_DP)
        assertTrue(GolosSizes.BODY_SP >= 17)
        // The system font size is kept and multiplied, never replaced: 200% of the system stays 200% (and more).
        assertEquals(2.0f * GolosSizes.TEXT_SCALE * 1.15f, GolosSizes.fontScale(2.0f, 1.15f), 0.0001f)
        assertEquals(GolosSizes.TEXT_SCALE, GolosSizes.fontScale(1f, 1f), 0.0001f)
        val theme = source("ui/theme/Theme.kt")
        assertTrue(theme.contains("GolosSizes.fontScale(d.fontScale, fontScale)"))
        assertTrue(theme.contains("val LightPu = puColors(GolosPalette.light)"))
        assertTrue(theme.contains("val DarkPu = puColors(GolosPalette.dark)"))
        val controls = source("ui/theme/Controls.kt")
        // IconBtn, send and stop at 48dp; the switch takes touches over 48dp; buttons grow with the text.
        assertTrue(controls.contains(".size(GolosSizes.MIN_TOUCH_DP.dp)"))
        assertTrue(controls.contains("size: Dp = GolosSizes.MIN_TOUCH_DP.dp"))
        assertTrue(controls.contains(".minimumInteractiveComponentSize()"))
        assertTrue(controls.contains(".heightIn(min = maxOf(height, GolosSizes.MIN_TOUCH_DP.dp))"))
        assertFalse(controls.contains(".height(40.dp)"))
        assertTrue(source("ui/MainActivity.kt").contains("PhoneUseTheme(dark, fontSize.scale, golosText = true)"))
    }

    // 2. Home screen

    @Test fun theHomeScreenIsGolosOwn() {
        val chat = source("ui/chat/ChatScreen.kt")
        assertTrue(chat.contains("GolosHome("))
        // No "Try it now" cards and no provider or subscription offers on the home screen.
        assertFalse(chat.contains("HomeContent("))
        assertFalse(chat.contains("QUICK_ACTIONS"))
        val home = source("ui/home/GolosHome.kt")
        for (word in listOf("ChatGPT", "subscription", "Claude", "QUICK_ACTIONS", "PlanConfig")) assertFalse(word, home.contains(word))
        // The mic first, then the recent tasks, then Today.
        // GOLOS K39: the mic's name follows the brain's readiness (HomeText.mic).
        val mic = home.indexOf("BigMic(voice, label = micTitle)")
        val recent = home.indexOf("SectionTitle(HomeText.RECENT)")
        val today = home.indexOf("SectionTitle(HomeText.TODAY)")
        assertTrue(mic in 0 until recent && recent < today)
        // The status above the composer while a task runs here, with the large Stop.
        assertTrue(chat.contains("TaskStatusPanel(HomeText.status(liveSteps, asking = false), onStop = { vm.stop() })"))
        // The top bar's chip says where GOLOS thinks; its name still starts "Model: " (e2e flows find it so).
        assertTrue(chat.contains("tr(\"Model: \$brainChip. Change\""))
    }

    @Test fun theHomeScreenWorksWithoutSight() {
        val home = source("ui/home/GolosHome.kt")
        // The mic and the stop have names; the status is a live region; each task row is one named button.
        assertTrue(home.contains("contentDescription = name"))
        assertTrue(home.contains("contentDescription = HomeText.STOP_LABEL"))
        assertTrue(home.contains("liveRegion = LiveRegionMode.Polite"))
        assertTrue(home.contains("contentDescription = label"))
        assertTrue(home.contains("heading()"))
        // Every clickable of the new screens sits on a node with a name or a text inside it.
        for (path in listOf("ui/home/GolosHome.kt", "ui/home/FirstRunScreen.kt")) {
            val text = source(path)
            assertTrue(path, Regex("\\.clickable\\(").findAll(text).count() > 0)
        }
        Lang.choose(AppLanguage.RUSSIAN)
        assertEquals("Скажите, что сделать", HomeText.MIC)
        assertEquals("Остановить задачу", HomeText.STOP_LABEL)
        assertEquals("Последние задачи", HomeText.RECENT)
        assertEquals("Задача: Открой настройки, 12:30. Открыть", HomeText.recentLabel("Открой настройки", "12:30"))
    }

    @Test fun theStatusOfARunningTaskSaysTheStepAndIsOneLine() {
        Lang.choose(AppLanguage.RUSSIAN)
        assertEquals("Выполняю…", HomeText.status(emptyList(), asking = false))
        assertEquals("Шаг 2: Открываю «Настройки»", HomeText.status(listOf(StepLog("Смотрю экран"), StepLog("Открываю «Настройки»\nподробности")), asking = false))
        assertEquals(90, HomeText.shorten("а".repeat(200)).length)
        assertTrue(HomeText.shorten("а".repeat(200)).endsWith("…"))
        assertEquals("a b", HomeText.shorten("  a \n b "))
        Lang.choose(AppLanguage.ENGLISH)
        assertEquals("Step 1: Opening Settings", HomeText.status(listOf(StepLog("Opening Settings")), asking = false))
        assertEquals("Waiting for your answer", HomeText.status(listOf(StepLog("x")), asking = true))
    }

    // 3. Brain

    @Test fun theProvidersAreGroupedByWhereGolosThinks() {
        assertEquals(Brain.PHONE, Brain.of(AuthMode.LOCAL))
        assertEquals(Brain.COMPUTER, Brain.of(AuthMode.COMPATIBLE))
        for (mode in listOf(AuthMode.CHATGPT, AuthMode.API_KEY, AuthMode.CLAUDE, AuthMode.GROK, AuthMode.GEMINI)) assertEquals(Brain.CLOUD, Brain.of(mode))
        assertEquals(AuthMode.entries.toSet(), (Brain.CLOUD_MODES + AuthMode.LOCAL + AuthMode.COMPATIBLE).toSet())
        Lang.choose(AppLanguage.RUSSIAN)
        assertEquals("Мозг (где думает Lucirion Voice)", Brain.SECTION)
        assertEquals("На телефоне · Gemma 4 E2B", Brain.chip(AuthMode.LOCAL, "Gemma 4 E2B", cloudAllowed = false))
        assertEquals("Мой компьютер", Brain.chip(AuthMode.COMPATIBLE, "", cloudAllowed = false))
        // The cloud without permission: no provider name, no sign-in nag.
        assertEquals("Облако выключено", Brain.chip(AuthMode.CHATGPT, "GPT-6.1 Terra", cloudAllowed = false))
        assertEquals("Облако · Claude", Brain.chip(AuthMode.CLAUDE, "Opus 5.5", cloudAllowed = true))
        assertEquals("Мозг: Облако · выключено в настройках", Brain.summary(AuthMode.CHATGPT, ready = false, cloudAllowed = false))
        assertEquals("Мозг: На телефоне · готов", Brain.summary(AuthMode.LOCAL, ready = true, cloudAllowed = false))
        assertEquals("Мозг: Мой компьютер · нужно настроить", Brain.summary(AuthMode.COMPATIBLE, ready = false, cloudAllowed = true))
    }

    // 4. First-run setup

    @Test fun theSetupHasTheEightStepsInTheOrderOfK92() {
        assertEquals(
            // GOLOS K92: sight first, the service and the voice early, the neural network last and optional.
            listOf(SetupStep.SIGHT, SetupStep.LANGUAGE, SetupStep.ACCESSIBILITY, SetupStep.VOICE, SetupStep.MICROPHONE, SetupStep.NOTIFICATIONS, SetupStep.CHECK, SetupStep.MODEL),
            FirstRun.steps,
        )
        Lang.choose(AppLanguage.RUSSIAN)
        assertEquals("Шаг 3 из 8", FirstRun.counter(SetupStep.ACCESSIBILITY))
        assertEquals("Настроим Lucirion Voice", FirstRunText.TITLE)
        assertEquals("Пропустить", FirstRunText.SKIP)
        assertEquals("Открыть нужный экран", FirstRunText.OPEN_SCREEN)
        assertEquals("Дальше", FirstRunText.NEXT)
        assertEquals("Готово: служба включена", FirstRunText.status(true, "служба включена"))
        assertEquals("Не готово: служба выключена", FirstRunText.status(false, "служба выключена"))
    }

    @Test fun eachStepChecksItself() {
        val none = SetupFacts()
        assertTrue(FirstRun.done(SetupStep.LANGUAGE, none))
        for (step in FirstRun.steps - SetupStep.LANGUAGE - SetupStep.SIGHT) assertFalse(step.name, FirstRun.done(step, none))
        // A model on the phone counts only while GOLOS thinks with it.
        assertFalse(FirstRun.done(SetupStep.MODEL, none.copy(modelInstalled = true)))
        assertTrue(FirstRun.done(SetupStep.MODEL, none.copy(modelInstalled = true, brainIsPhone = true)))
        assertTrue(FirstRun.done(SetupStep.VOICE, none.copy(voiceLocal = true)))
        assertTrue(FirstRun.done(SetupStep.ACCESSIBILITY, none.copy(accessibility = true)))
        // GOLOS K44: the notifications step needs both showing and reading (Notification access).
        assertTrue(FirstRun.done(SetupStep.NOTIFICATIONS, none.copy(notifications = true, notificationReading = true)))
        assertTrue(FirstRun.done(SetupStep.MICROPHONE, none.copy(microphone = true)))
        assertTrue(FirstRun.done(SetupStep.CHECK, none.copy(heard = "Открой настройки")))
        assertFalse(FirstRun.done(SetupStep.CHECK, none.copy(heard = "открой телеграм")))
        val all = SetupFacts(modelInstalled = true, brainIsPhone = true, voiceLocal = true, accessibility = true, battery = true, notifications = true, notificationReading = true, microphone = true, heard = "открой настройки")
        assertTrue(FirstRun.steps.all { FirstRun.done(it, all) })
    }

    @Test fun whatATaskNeedsAndWhenTheHomeScreenRemindsOfIt() {
        // GOLOS K92: not the model: the quick commands do simple tasks without it.
        assertEquals(listOf(SetupStep.ACCESSIBILITY, SetupStep.MICROPHONE), FirstRun.missingForTasks(SetupFacts()))
        val ready = SetupFacts(accessibility = true, microphone = true)
        assertEquals(emptyList<SetupStep>(), FirstRun.missingForTasks(ready))
        assertTrue(FirstRun.reminderOnHome(SetupState.SKIPPED, SetupFacts()))
        assertFalse(FirstRun.reminderOnHome(SetupState.SKIPPED, ready))
        assertFalse(FirstRun.reminderOnHome(SetupState.DONE, SetupFacts()))
        assertFalse(FirstRun.reminderOnHome(SetupState.PENDING, SetupFacts()))
    }

    @Test fun theCheckPhraseIsHeardInTheUsualWays() {
        for (said in listOf("Открой настройки", "открой настройки.", "Настройки открой", "открыть настройки", "Зайди в настройки", "open settings", "Open Settings please", "설정 열어줘")) {
            assertTrue(said, FirstRun.isCheckPhrase(said))
        }
        for (said in listOf("настройки", "открой телеграм", "", "поставь будильник")) assertFalse(said, FirstRun.isCheckPhrase(said))
    }

    @Test fun theRestrictedSettingsAndBatteryHintsFollowThePhone() {
        assertEquals(FirstRun.Skin.COLOROS, FirstRun.skin("realme"))
        assertEquals(FirstRun.Skin.COLOROS, FirstRun.skin("OPPO"))
        assertEquals(FirstRun.Skin.COLOROS, FirstRun.skin("OnePlus"))
        assertEquals(FirstRun.Skin.MIUI, FirstRun.skin("Xiaomi", "Redmi"))
        assertEquals(FirstRun.Skin.MIUI, FirstRun.skin("", "POCO"))
        assertEquals(FirstRun.Skin.ONE_UI, FirstRun.skin("samsung"))
        assertEquals(FirstRun.Skin.OTHER, FirstRun.skin("Google"))
        Lang.choose(AppLanguage.RUSSIAN)
        for (skin in FirstRun.Skin.entries) {
            assertTrue(skin.name, FirstRun.restrictedHint(skin).contains("«Разрешить ограниченные настройки»"))
            assertTrue(skin.name, FirstRun.batteryHint(skin).contains("ограничени"))
        }
        assertTrue(FirstRun.restrictedHint(FirstRun.Skin.COLOROS).contains("realme"))
        assertTrue(FirstRun.batteryHint(FirstRun.Skin.COLOROS).contains("«Без ограничений»"))
        assertTrue(FirstRun.restrictedHint(FirstRun.Skin.MIUI).contains("Xiaomi"))
        assertEquals(
            "Память вашего телефона: 8 ГБ. Рекомендуем Gemma 4 E2B (2,59 ГБ): скачивается один раз, дальше работает без интернета.",
            FirstRun.modelAdvice(8, "Gemma 4 E2B", "2,59 ГБ"),
        )
        assertEquals("Память вашего телефона: 4 ГБ.", FirstRun.modelAdvice(4, null, null))
    }

    @Test fun theSetupOpensOnTheFirstStartAndFromSettings() {
        val main = source("ui/MainActivity.kt")
        assertTrue(main.contains("if (setupStore.state == com.phoneuse.ui.home.SetupState.PENDING) Screen.WIZARD else Screen.CHAT"))
        assertTrue(main.contains("onOpenSetup = { screen = Screen.WIZARD }"))
        // The one-time notices and the notification question wait while the setup is on screen.
        assertTrue(main.contains("if (understandNotice && !inSetup)"))
        assertTrue(main.contains("if (voiceModelsNotice && !understandNotice && !inSetup)"))
        assertTrue(main.contains("if (inSetup) return@LaunchedEffect"))
        val settings = source("ui/settings/SettingsScreen.kt")
        assertTrue(settings.contains("onClick = onOpenSetup, first = true"))
        val wizard = source("ui/home/FirstRunScreen.kt")
        // Each step that a system screen sets has its "Open the screen", the check runs the heard phrase as a task.
        assertTrue(wizard.contains("Permissions.open(context, PermissionKey.ACCESSIBILITY)"))
        assertTrue(wizard.contains("Permissions.open(context, PermissionKey.BATTERY)"))
        assertTrue(wizard.contains("Manifest.permission.POST_NOTIFICATIONS"))
        assertTrue(wizard.contains("Manifest.permission.RECORD_AUDIO"))
        assertTrue(wizard.contains("ModelManagerScreen("))
        assertTrue(wizard.contains("AppGraph.settings.setAuthMode(AuthMode.LOCAL)"))
        assertTrue(wizard.contains("if (onRunCheck(text))"))
        // Statuses are read out when they change (coming back from a system screen).
        assertTrue(wizard.contains("liveRegion = LiveRegionMode.Polite"))
    }

    // 5. Settings

    @Test fun settingsAreGroupedForTheOwner() {
        val s = source("ui/settings/SettingsScreen.kt")
        val order = listOf(
            "Section(Brain.SECTION)",
            "Section(tr(\"Voice\", \"음성\"))",
            "Section(tr(\"Security and privacy\", \"보안과 개인정보\"))",
            "Section(tr(\"Memory\", \"기억\"))",
            "Section(tr(\"Check and log\", \"확인과 기록\"))",
        ).map { s.indexOf(it) }
        assertTrue(order.toString(), order.all { it >= 0 } && order == order.sorted())
        // The cloud providers are no longer on the first screen: AccountCard is drawn only by the Cloud page.
        assertEquals(1, Regex("\\bAccountCard\\(settings").findAll(s).count())
        assertTrue(s.indexOf("AccountCard(settings") > s.indexOf("private fun CloudPage("))
        val account = s.substring(s.indexOf("private fun AccountCard("), s.indexOf("private fun CompatibleServerFields("))
        assertFalse(account.contains("AuthMode.LOCAL to"))
        assertFalse(account.contains("AuthMode.COMPATIBLE to"))
        // With the cloud off the first screen names no provider: no sign-in line, no OpenAI fast mode.
        assertTrue(s.contains("if (cloudAllowed) Text(CloudText.CLOUD_INTRO"))
        assertTrue(s.contains("if (cloudAllowed && ModelProviders.supportsFast(account.mode)) SwitchRow(FAST_MODE_LABEL,"))
        // The switches the e2e checks read keep their names on the first screen.
        assertTrue(s.contains("SwitchRow(CloudPrivacyText.TITLE, CloudPrivacyText.SUBTITLE, cloudAllowed) {"))
        Lang.choose(AppLanguage.RUSSIAN)
        assertEquals("Облако", CloudText.PAGE_TITLE)
        assertEquals("Выключено · ChatGPT, Claude, Grok, Gemini — по разрешению", CloudText.rowSub(AuthMode.CHATGPT, allowed = false))
        assertEquals("Сейчас Lucirion Voice думает: На телефоне. Чтобы думать в облаке, выберите поставщика выше.", CloudText.notChosen(Brain.PHONE))
    }
}
