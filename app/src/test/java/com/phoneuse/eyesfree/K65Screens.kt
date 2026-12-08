package com.phoneuse.eyesfree

import com.phoneuse.screen.Bounds
import com.phoneuse.screen.ScreenSnapshot
import com.phoneuse.screen.UiNode

/** GOLOS K65: fake screens for the «Глаза закрыты» tests (1080×2400, like the owner's phone). */
internal object K65Screens {
    private var seq = 0

    fun node(
        text: String? = null,
        b: Bounds,
        cls: String = "android.widget.TextView",
        desc: String? = null,
        hint: String? = null,
        clickable: Boolean = false,
        editable: Boolean = false,
        scrollable: Boolean = false,
        moreAfter: Boolean = false,
        selected: Boolean = false,
        checkable: Boolean = false,
        checked: Boolean = false,
        children: List<UiNode> = emptyList(),
    ) = UiNode(
        windowId = 0, path = listOf(seq++), className = cls, text = text, contentDescription = desc, hint = hint, viewId = null,
        bounds = b, clickable = clickable, editable = editable, scrollable = scrollable, moreAfter = moreAfter, selected = selected,
        checkable = checkable, checked = checked, children = children,
    )

    private fun statusBar() = node("12:30", Bounds(0, 0, 200, 60))

    /** A Telegram chat row: the name, the last message, the time and (when set) an unread badge. */
    private fun chat(name: String, last: String, top: Int, unread: Int? = null) = node(
        b = Bounds(0, top, 1080, top + 180), cls = "android.widget.FrameLayout", clickable = true,
        children = listOfNotNull(
            node(name, Bounds(180, top + 20, 700, top + 80)),
            node(last, Bounds(180, top + 90, 900, top + 150)),
            node("12:0${top % 10}", Bounds(900, top + 20, 1060, top + 80)),
            unread?.let { node("$it", Bounds(990, top + 100, 1050, top + 160)) },
        ),
    )

    val telegramChats: List<String> = listOf("Мама", "Работа", "Вася", "Избранное", "Новости", "Дача")

    val telegram: ScreenSnapshot get() = ScreenSnapshot(
        "org.telegram.messenger", 1080, 2400,
        listOf(
            statusBar(),
            node(b = Bounds(0, 80, 140, 220), cls = "android.widget.ImageButton", desc = "Меню", clickable = true),
            node("Telegram", Bounds(160, 100, 600, 200)),
            node(b = Bounds(940, 80, 1080, 220), cls = "android.widget.ImageButton", desc = "Поиск", clickable = true),
            node("Все чаты", Bounds(0, 230, 360, 330), clickable = true, selected = true),
            node("Личные", Bounds(360, 230, 720, 330), clickable = true),
            node(
                b = Bounds(0, 340, 1080, 2300), cls = "androidx.recyclerview.widget.RecyclerView", scrollable = true, moreAfter = true,
                children = listOf(
                    chat("Мама", "Привет, как дела?", 340, unread = 2),
                    chat("Работа", "Отчёт готов", 520),
                    chat("Вася", "Созвонимся завтра", 700, unread = 5),
                    chat("Избранное", "тест", 880),
                    chat("Новости", "Курс на сегодня", 1060),
                    chat("Дача", "Фото с участка", 1240),
                ),
            ),
            node(b = Bounds(900, 2100, 1040, 2240), cls = "android.widget.ImageButton", desc = "Новое сообщение", clickable = true),
        ),
    )

    /** The Telegram list after scrolling down: two rows went up, two new ones came. */
    val telegramScrolled: ScreenSnapshot get() = ScreenSnapshot(
        "org.telegram.messenger", 1080, 2400,
        listOf(
            statusBar(),
            node(
                b = Bounds(0, 340, 1080, 2300), cls = "androidx.recyclerview.widget.RecyclerView", scrollable = true,
                children = listOf(
                    chat("Вася", "Созвонимся завтра", 340, unread = 5),
                    chat("Избранное", "тест", 520),
                    chat("Новости", "Курс на сегодня", 700),
                    chat("Дача", "Фото с участка", 880),
                    chat("Соседи", "Вода будет в 10", 1060),
                    chat("Клуб", "Тренировка в субботу", 1240),
                ),
            ),
        ),
    )

    /** A chat opened (after «открой второй»). */
    val telegramChat: ScreenSnapshot get() = ScreenSnapshot(
        "org.telegram.messenger", 1080, 2400,
        listOf(
            statusBar(),
            node(b = Bounds(0, 80, 140, 220), cls = "android.widget.ImageButton", desc = "Назад", clickable = true),
            node("Работа", Bounds(160, 100, 600, 200)),
            node("Отчёт готов", Bounds(100, 1800, 900, 1900)),
            node(b = Bounds(0, 2200, 900, 2300), cls = "android.widget.EditText", hint = "Сообщение", editable = true, clickable = true),
            node(b = Bounds(920, 2200, 1060, 2300), cls = "android.widget.ImageButton", desc = "Отправить", clickable = true),
        ),
    )

    private fun setting(title: String, summary: String?, top: Int) = node(
        b = Bounds(0, top, 1080, top + 200), cls = "android.widget.LinearLayout", clickable = true,
        children = listOfNotNull(node(title, Bounds(150, top + 30, 900, top + 100)), summary?.let { node(it, Bounds(150, top + 110, 900, top + 170)) }),
    )

    val settings: ScreenSnapshot get() = ScreenSnapshot(
        "com.android.settings", 1080, 2400,
        listOf(
            statusBar(),
            node("Настройки", Bounds(60, 120, 700, 260)),
            node(b = Bounds(40, 280, 1040, 400), cls = "android.widget.TextView", desc = "Поиск в настройках", clickable = true),
            node(
                b = Bounds(0, 420, 1080, 2300), cls = "androidx.recyclerview.widget.RecyclerView", scrollable = true, moreAfter = true,
                children = listOf(
                    setting("Сеть и интернет", "Wi-Fi, мобильная сеть", 420),
                    setting("Подключённые устройства", "Bluetooth", 620),
                    setting("Батарея", "80 %", 820),
                    setting("Экран", null, 1020),
                    setting("Звук и вибрация", null, 1220),
                    setting("О телефоне", "RMX3851", 1420),
                ),
            ),
        ),
    )

    private fun video(title: String, meta: String, top: Int) = node(
        b = Bounds(0, top, 1080, top + 600), cls = "android.view.ViewGroup", clickable = true,
        children = listOf(
            node(b = Bounds(0, top, 1080, top + 450), cls = "android.widget.ImageView"),
            node(title, Bounds(150, top + 460, 1000, top + 520)),
            node(meta, Bounds(150, top + 530, 1000, top + 580)),
        ),
    )

    val youtube: ScreenSnapshot get() = ScreenSnapshot(
        "com.google.android.youtube", 1080, 2400,
        listOf(
            statusBar(),
            node(b = Bounds(0, 80, 140, 220), cls = "android.widget.ImageButton", desc = "Назад", clickable = true),
            node("котики", Bounds(160, 80, 800, 220), clickable = true),
            node(b = Bounds(940, 80, 1080, 220), cls = "android.widget.ImageButton", desc = "Голосовой поиск", clickable = true),
            node(
                b = Bounds(0, 240, 1080, 2300), cls = "androidx.recyclerview.widget.RecyclerView", scrollable = true, moreAfter = true,
                children = listOf(
                    video("Смешные котики 2026", "Кото-канал · 1 млн просмотров", 240),
                    video("Котёнок учится прыгать", "Мурка · 300 тыс. просмотров", 840),
                    video("10 часов мурчания", "Relax · 5 млн просмотров", 1440),
                ),
            ),
        ),
    )

    /** A photo viewer: one picture over the whole screen, a caption only in its description. */
    val photo: ScreenSnapshot get() = ScreenSnapshot(
        "com.example.gallery", 1080, 2400,
        listOf(statusBar(), node(b = Bounds(0, 100, 1080, 2300), cls = "android.widget.ImageView", desc = "Закат над морем", clickable = true)),
    )

    /** A video playing: a surface without any text. */
    val video: ScreenSnapshot get() = ScreenSnapshot(
        "com.example.player", 1080, 2400,
        listOf(statusBar(), node(b = Bounds(0, 0, 1080, 2400), cls = "android.view.SurfaceView", clickable = true)),
    )

    val empty: ScreenSnapshot get() = ScreenSnapshot("com.example.blank", 1080, 2400, listOf(statusBar()))

    val bank: ScreenSnapshot get() = ScreenSnapshot(
        "ru.sberbankmobile", 1080, 2400,
        listOf(statusBar(), node("Перевести", Bounds(100, 800, 980, 950), clickable = true)),
    )
}
