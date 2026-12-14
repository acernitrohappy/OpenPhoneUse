package com.phoneuse.eyesfree

import com.phoneuse.agent.ToolExecutor
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.screen.CompressedScreen
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.TreeCompressor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * GOLOS K65 «Глаза закрыты: экран голосом», the pure parts: the screen described from the accessibility tree (Telegram's
 * chats, Settings, YouTube results, a picture, an empty, a protected, a banking and GOLOS's own screen), the phrases,
 * the element «нажми X» means, the text for the ear and the «где я сейчас» line.
 */
class K65EyesFreeTest {
    @Before fun russian() {
        Lang.choose(AppLanguage.RUSSIAN)
        EyesFreeMemory.reset()
    }

    @After fun restore() {
        Lang.choose(null)
        EyesFreeMemory.reset()
    }

    private fun read(s: ScreenSnapshot, app: String?, bank: Boolean = false) = ScreenDescriber.read(TreeCompressor.compress(s), app, bank)

    // ---- 1. the description ----------------------------------------------------------------------------------------

    @Test fun telegramChatsAreShortAndRight() {
        val r = read(K65Screens.telegram, "Telegram")
        assertEquals("Все чаты", r.title)
        assertEquals(K65Screens.telegramChats, r.list.map { it.spoken.substringBefore(',') })
        val text = ScreenDescriber.describe(r)
        assertEquals(
            "Telegram, Все чаты. Список: 1. Мама, новых: 2; 2. Работа; 3. Вася, новых: 5. Видно пунктов: 6. Ниже есть ещё. " +
                "Кнопки: Меню, Поиск, Личные, Новое сообщение. Скажите «открой первый», «нажми …» или «прочитай всё».",
            text,
        )
        // For the ear: no ids, classes, coordinates or the status bar's clock; the last messages are not read out here.
        for (bad in listOf("org.telegram", "RecyclerView", "ImageButton", "(", "12:30", "Привет")) assertFalse(bad, text.contains(bad))
        assertTrue(text.length < 300)
    }

    @Test fun settingsSayTheListAndTheSearch() {
        val text = ScreenDescriber.describe(read(K65Screens.settings, "Настройки"))
        assertEquals(
            "Настройки. Список: 1. Сеть и интернет; 2. Подключённые устройства; 3. Батарея. Видно пунктов: 6. Ниже есть ещё. " +
                "Кнопки: Поиск в настройках. Скажите «открой первый», «нажми …» или «прочитай всё».",
            text,
        )
    }

    @Test fun youtubeResultsSayTheTitlesNotTheThumbnails() {
        val r = read(K65Screens.youtube, "YouTube")
        assertEquals(listOf("Смешные котики 2026", "Котёнок учится прыгать", "10 часов мурчания"), r.list.map { it.spoken })
        assertNull(r.closed)
        val text = ScreenDescriber.describe(r)
        assertTrue(text, text.startsWith("YouTube. Список: 1. Смешные котики 2026; 2. Котёнок учится прыгать; 3. 10 часов мурчания. Ниже есть ещё."))
        assertTrue(text, text.contains("Кнопки: Назад, котики, Голосовой поиск."))
    }

    @Test fun aPictureOrAVideoWithoutTextIsSaidHonestly() {
        val photo = ScreenDescriber.describe(read(K65Screens.photo, "Галерея"))
        assertEquals(
            "Галерея: тут картинка или видео без текста. Подпись: «Закат над морем». Описать фото могу через «Мой компьютер» или облако, если разрешите.",
            photo,
        )
        val video = ScreenDescriber.describe(read(K65Screens.video, "Плеер"))
        assertEquals("Плеер: тут картинка или видео без текста. Описать фото могу через «Мой компьютер» или облако, если разрешите.", video)
    }

    @Test fun emptyProtectedBankAndOwnScreensAreSaidHonestly() {
        assertEquals(
            "Пусто: на этом экране не вижу ни текста, ни кнопок. Возможно, он ещё загружается; спросите через секунду.",
            ScreenDescriber.describe(read(K65Screens.empty, "Пусто")),
        )
        val withheld = CompressedScreen("app: com.secure.notes\nPROTECTED", emptyMap(), emptyMap(), "com.secure.notes", emptyMap(), 1080, 2400, captureBlocked = true)
        assertEquals(
            "Экран приложения Заметки защищён от чтения, поэтому я не могу сказать, что на нём.",
            ScreenDescriber.describe(ScreenDescriber.read(withheld, "Заметки")),
        )
        assertEquals(
            "Сбербанк — банковское или платёжное приложение: его экран я не читаю и ничего в нём не нажимаю.",
            ScreenDescriber.describe(read(K65Screens.bank, "Сбербанк", bank = true)),
        )
        val own = CompressedScreen("app: ${ToolExecutor.OWN_APP_NAME}\n${ToolExecutor.OWN_APP}", emptyMap(), emptyMap(), null, emptyMap(), 1080, 2400, captureBlocked = true)
        val ownText = ScreenDescriber.describe(ScreenDescriber.read(own, null))
        assertTrue(ownText, ownText.startsWith("Сейчас открыт сам Lucirion Voice."))
        val cloud = CompressedScreen("app: org.telegram.messenger\nPRIVATE APP: …", emptyMap(), emptyMap(), "org.telegram.messenger", emptyMap(), 1080, 2400, captureBlocked = true)
        assertEquals(
            "Экран приложения Telegram закрыт, пока мозг — облачная модель. На модели телефона я смогу его описать.",
            ScreenDescriber.describe(ScreenDescriber.read(cloud, "Telegram")),
        )
    }

    @Test fun readAllGoesInPortionsAndKeepsItsPlace() {
        val screen = TreeCompressor.compress(K65Screens.telegram)
        val r = ScreenDescriber.read(screen, "Telegram")
        val first = EyesFreeMemory.portion(screen.packageName, r.all, 5, restart = true)
        assertEquals(1, first.firstNumber)
        assertEquals(5, first.entries.size)
        assertTrue(first.more)
        val second = EyesFreeMemory.portion(screen.packageName, r.all, 5, restart = false)
        assertEquals(6, second.firstNumber)
        assertFalse(second.screenChanged)
        // Another screen starts over, and says so.
        val other = TreeCompressor.compress(K65Screens.settings)
        val again = EyesFreeMemory.portion(other.packageName, ScreenDescriber.read(other, "Настройки").all, 5, restart = false)
        assertEquals(1, again.firstNumber)
        assertTrue(again.screenChanged)
    }

    // ---- 2. the phrases ----------------------------------------------------------------------------------------------

    @Test fun thePhrases() {
        val p = EyesFreeCommand::parse
        for (s in listOf("Что на экране?", "что сейчас на экране", "опиши экран", "Что тут", "Голос, что у меня на экране", "what's on the screen")) {
            assertEquals(s, EyesFreeCommand.Describe, p(s))
        }
        assertEquals(EyesFreeCommand.Where, p("Где я?"))
        assertEquals(EyesFreeCommand.Where, p("где я сейчас"))
        assertEquals(EyesFreeCommand.ReadAll, p("прочитай всё"))
        assertEquals(EyesFreeCommand.ReadAll, p("Читай все"))
        assertEquals(EyesFreeCommand.ReadMore(), p("читай дальше"))
        assertEquals(EyesFreeCommand.ReadMore(), p("продолжай читать"))
        assertEquals(EyesFreeCommand.ReadMore(bare = true), p("Дальше"))
        assertEquals(EyesFreeCommand.ReadMore(bare = true), p("ещё"))
        assertEquals(EyesFreeCommand.Scroll(true), p("листай вниз"))
        assertEquals(EyesFreeCommand.Scroll(true), p("пролистай"))
        assertEquals(EyesFreeCommand.Scroll(false), p("Прокрути вверх"))
        assertEquals(EyesFreeCommand.OpenNth(3), p("открой третий"))
        assertEquals(EyesFreeCommand.OpenNth(2), p("Открой второй пункт"))
        assertEquals(EyesFreeCommand.OpenNth(1), p("выбери первую"))
        assertEquals(EyesFreeCommand.OpenNth(4), p("нажми 4"))
        assertEquals(EyesFreeCommand.OpenNth(5), p("открой пункт пять"))
        assertEquals(EyesFreeCommand.Press("поиск"), p("Нажми поиск"))
        assertEquals(EyesFreeCommand.Press("новое сообщение"), p("нажми на кнопку «Новое сообщение»"))
        assertEquals(EyesFreeCommand.Back, p("назад"))
        assertEquals(EyesFreeCommand.Home, p("домой"))
        assertEquals(EyesFreeCommand.Home, p("на главный экран"))
        assertEquals(EyesFreeCommand.Photo, p("что на фото"))
        assertEquals(EyesFreeCommand.Photo, p("Что на этой картинке?"))
        // Not these: an app to open, a weekday, a message to read or to send, a second action, «home» inside words.
        for (s in listOf(
            "открой телеграм", "открой вторник", "прочитай все новые сообщения", "прочитай сообщения", "напиши маме привет",
            "нажми поиск и напиши котики", "иди домой и выключи свет", "что на экране в ютубе и найди котиков", "листай ленту и лайкай",
        )) {
            assertNull(s, p(s))
        }
    }

    // ---- 3. «нажми X» ---------------------------------------------------------------------------------------------

    @Test fun pressFindsByWordsAndNeverGuesses() {
        val screen = TreeCompressor.compress(K65Screens.telegram)
        val search = ElementFinder.find(screen, "поиск")
        assertEquals("Поиск", screen.fullLabels[search])
        val newMessage = ElementFinder.find(screen, "новое")
        assertEquals("Новое сообщение", screen.fullLabels[newMessage])
        assertNull(ElementFinder.find(screen, "профиль"))
        assertNull(ElementFinder.find(screen, ""))
    }

    // ---- 4. the text for the ear --------------------------------------------------------------------------------

    @Test fun speechTextHasNoMarksEmojiOrLinks() {
        assertEquals(
            "Готово. Будильник на 7:30. Подробнее: ссылка. Карта — ссылка.",
            SpeechText.clean("✅ **Готово**\n# Будильник на 7:30\nПодробнее: https://example.com/a?b=1\nКарта — [ссылка](https://maps.example)"),
        )
        assertEquals("Список: первый, второй.", SpeechText.clean("Список:\n- первый,\n- второй"))
        assertEquals("Сделано.", SpeechText.clean("⚡ Сделано 🎉👍🏽"))
        assertEquals("Флаг", SpeechText.clean("🇷🇺 Флаг").removeSuffix("."))
    }

    // ---- 5. «где я сейчас» after a task -------------------------------------------------------------------------

    @Test fun theEndSaysWhereOnceAndShort() {
        val tg = read(K65Screens.telegram, "Telegram")
        assertEquals("Будильник поставлен на 7:00.\nСейчас на экране: Telegram, Все чаты.", EyesFreeReply.withWhere("Будильник поставлен на 7:00.", tg, returning = false, mode = false))
        // The reply already names the app: nothing is added.
        assertEquals("Открыл Telegram.", EyesFreeReply.withWhere("Открыл Telegram.", tg, returning = false, mode = false))
        // Back in the chat a sighted user sees the reply; «Без экрана» says where they are.
        assertEquals("Готово.", EyesFreeReply.withWhere("Готово.", tg, returning = true, mode = false))
        assertEquals("Готово.\nСейчас: чат Lucirion Voice.", EyesFreeReply.withWhere("Готово.", null, returning = true, mode = true))
        // «Без экрана»: a brief look at the new screen, once.
        val brief = EyesFreeReply.withWhere("Открыл Telegram.", tg, returning = false, mode = true)
        assertEquals("Открыл Telegram.\nСейчас на экране: Telegram, Все чаты. Первое: Мама, новых: 2; Работа.", brief)
        assertEquals(brief, EyesFreeReply.withWhere(brief, tg, returning = false, mode = true))
        assertEquals("Готово.", EyesFreeReply.withWhere("Готово.", null, returning = false, mode = true))
        // The model's note only with the mode on.
        assertNull(EyesFreeReply.note(null, false))
        assertEquals("m", EyesFreeReply.note("m", false))
        assertTrue(EyesFreeReply.note("m", true)!!.startsWith("m\n\nThe user does not look at the screen"))
    }
}
