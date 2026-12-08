package com.phoneuse.eyesfree

import com.phoneuse.i18n.APP_NAME
import com.phoneuse.i18n.tr
import com.phoneuse.screen.CompressedScreen
import com.phoneuse.screen.UiNode
import java.util.Collections
import java.util.IdentityHashMap

/**
 * GOLOS K65 «Глаза закрыты»: the screen in words, from the accessibility tree only (no model, no screenshot, well under a
 * second): the app by its human name, the title or the selected tab, the list (its first items with their unread
 * counters, how many are seen, whether it goes on), the input fields with their hints, the main buttons, and what can be
 * said next. Short and for the ear: no ids, no coordinates, no class names. A screen that cannot be read (GOLOS's own,
 * a banking app, a protected or a withheld one) is said so honestly; so is a picture or a video without text.
 * Pure: the executor's [CompressedScreen] in, words out.
 */
object ScreenDescriber {
    /** Items of a list said in a description; the rest are counted. */
    const val LIST_SAID = 3

    /** Buttons said in a description. */
    const val BUTTONS_SAID = 4

    /** A label longer than this is cut at a word for the ear. */
    private const val MAX_SPOKEN = 40

    /** What kind of screen could not be described. */
    enum class Closed { OWN_APP, BANK, CLOUD_PRIVATE, PROTECTED, EMPTY, MEDIA }

    /** One thing on the screen that can be named by voice: [spoken] for the ear, [match] the element's full label. */
    data class Entry(val spoken: String, val match: String, val kind: Kind = Kind.TEXT)

    enum class Kind { TEXT, BUTTON, FIELD, ITEM }

    /**
     * The screen read: [app] its human name, [title], the [list] items, the input [fields], the [buttons], whether the
     * list [continues] below, and [closed] when it could not be read (or holds only a picture).
     */
    class Reading(
        val app: String?,
        val title: String?,
        val list: List<Entry>,
        val fields: List<Entry>,
        val buttons: List<Entry>,
        val continues: Boolean,
        val closed: Closed?,
        /** Everything with words, top to bottom, for «прочитай всё». */
        val all: List<Entry>,
        /** The picture's own description (contentDescription), when the screen shows one. */
        val pictureText: String?,
    )

    // ---- reading the screen ------------------------------------------------------------------------------------

    /** Reads [screen]; [appLabel] is the launcher's name of its app (null: unknown); [bank]: a banking app (BankAppPolicy). */
    fun read(screen: CompressedScreen, appLabel: String?, bank: Boolean = false): Reading {
        val app = appLabel?.takeIf { it.isNotBlank() } ?: screen.packageName?.let(::fromPackage)
        closedKind(screen, bank)?.let { return Reading(app, null, emptyList(), emptyList(), emptyList(), false, it, emptyList(), null) }

        val h = screen.displayHeight
        val w = screen.displayWidth
        // The status and the navigation bars (system windows) are not the app.
        val content = screen.elements.filter { (_, n) -> !inSystemBar(n, h) }
        fun label(i: Int) = screen.fullLabels[i].orEmpty().trim()

        val container = content.entries
            .filter { it.value.scrollable && !it.value.horizontal }
            .maxByOrNull { area(it.value) }
        // The list's rows are the container's own descendants (a floating button over it is not a row).
        val members: MutableSet<UiNode> = Collections.newSetFromMap(IdentityHashMap())
        container?.value?.let { c -> descendants(c, members) }
        val listIdx = content.entries.filter { (i, n) ->
            n !== container?.value && (n.clickable || n.longClickable) && !n.editable && label(i).isNotEmpty() &&
                (if (container != null) n in members else wide(n, w) && n.bounds.top > h * TOP_SHARE)
        }.map { it.key }
        // Without a scrolling container, a list is at least three wide rows.
        val listKeys = if (container == null && listIdx.size < 3) emptyList() else listIdx
        val list = listKeys.map { i -> Entry(itemSpoken(content.getValue(i), label(i)), label(i), Kind.ITEM) }

        val fields = content.entries.filter { it.value.editable }.map { (i, n) ->
            val hint = n.hint?.takeIf { it.isNotBlank() } ?: label(i).ifEmpty { tr("no label", "이름 없음") }
            Entry(short(hint), label(i), Kind.FIELD)
        }

        val selectedTab = content.entries.firstOrNull { (i, n) -> n.selected && label(i).isNotEmpty() && label(i).length <= MAX_SPOKEN }?.let { label(it.key) }
        val title = content.entries.firstOrNull { (i, n) ->
            !n.isActionable && i !in listKeys && label(i).isNotEmpty() && label(i).length <= MAX_SPOKEN &&
                n.bounds.top < h * TITLE_SHARE && !label(i).equals(app, ignoreCase = true)
        }?.let { label(it.key) } ?: selectedTab?.takeIf { !it.equals(app, ignoreCase = true) }

        val buttons = content.entries.filter { (i, n) ->
            (n.clickable || n.checkable) && !n.editable && i !in listKeys && n !== container?.value &&
                label(i).isNotEmpty() && label(i).length <= MAX_BUTTON && label(i) != title
        }.map { (i, n) -> Entry(buttonSpoken(n, label(i)), label(i), Kind.BUTTON) }.distinctBy { it.spoken.lowercase() }

        val all = content.entries.filter { (i, n) -> label(i).isNotEmpty() && n !== container?.value }.map { (i, n) ->
            val kind = when {
                n.editable -> Kind.FIELD
                i in listKeys -> Kind.ITEM
                n.clickable || n.checkable -> Kind.BUTTON
                else -> Kind.TEXT
            }
            val spoken = when (kind) {
                Kind.ITEM -> itemSpoken(n, label(i))
                Kind.FIELD -> tr("field «${short(n.hint?.takeIf { h2 -> h2.isNotBlank() } ?: label(i))}»", "입력란 «${short(n.hint?.takeIf { h2 -> h2.isNotBlank() } ?: label(i))}»")
                Kind.BUTTON -> buttonSpoken(n, label(i)) + tr(", button", ", 버튼")
                Kind.TEXT -> short(label(i), MAX_READ)
            }
            Entry(spoken, label(i), kind)
        }.distinctBy { it.spoken }

        val picture = pictureOf(screen)
        val words = content.keys.count { label(it).isNotEmpty() }
        val closed = when {
            words == 0 && picture != null -> Closed.MEDIA
            words == 0 -> Closed.EMPTY
            picture != null && list.isEmpty() && words <= 3 -> Closed.MEDIA
            else -> null
        }
        val pictureText = picture?.let { p -> (p.contentDescription ?: p.text)?.trim()?.takeIf { it.isNotEmpty() } }
            ?: content.values.firstOrNull { isImage(it.className) && !it.contentDescription.isNullOrBlank() }?.contentDescription?.trim()
        return Reading(app, title, list, fields, buttons, screen.listContinues, closed, all, pictureText)
    }

    // ---- the words ---------------------------------------------------------------------------------------------

    /** «Telegram, Чаты. Список: 1. Мама, 2 новых; … Видно 8, дальше есть ещё. Поле: Поиск. Кнопки: … Скажи …». */
    fun describe(r: Reading): String {
        r.closed?.let { return closedText(r, it) }
        val parts = ArrayList<String>()
        parts += where(r.app, r.title)
        if (r.list.isNotEmpty()) {
            val first = r.list.take(LIST_SAID).mapIndexed { k, e -> "${k + 1}. ${e.spoken}" }.joinToString("; ")
            parts += tr("List: $first.", "목록: $first.")
            if (r.list.size > LIST_SAID) parts += tr("${r.list.size} items in view.", "화면에 ${r.list.size}개.")
            if (r.continues) parts += tr("There is more below.", "아래에 더 있어요.")
        } else if (r.continues) {
            parts += tr("There is more below.", "아래에 더 있어요.")
        }
        if (r.fields.isNotEmpty()) {
            val f = r.fields.take(2).joinToString(", ") { it.spoken }
            parts += tr("Input field: $f.", "입력란: $f.")
        }
        val buttons = r.buttons.filter { b -> r.list.none { it.match == b.match } }.take(BUTTONS_SAID)
        if (buttons.isNotEmpty()) parts += tr("Buttons: ${buttons.joinToString(", ") { it.spoken }}.", "버튼: ${buttons.joinToString(", ") { it.spoken }}.")
        parts += when {
            r.list.isNotEmpty() -> tr("Say «open the first», «tap …» or «read all».", "«첫 번째 열어», «… 눌러» 또는 «전부 읽어»라고 말하세요.")
            r.buttons.isNotEmpty() -> tr("Say «tap …» or «read all».", "«… 눌러» 또는 «전부 읽어»라고 말하세요.")
            else -> tr("Say «read all» to hear everything.", "전부 들으려면 «전부 읽어»라고 말하세요.")
        }
        return parts.joinToString(" ")
    }

    /** The short «where am I» line: «Telegram, Чаты.», or the honest word for a screen that cannot be read. */
    fun whereText(r: Reading): String {
        val closed = r.closed
        return if (closed != null && closed != Closed.EMPTY && closed != Closed.MEDIA) closedText(r, closed) else where(r.app, r.title)
    }

    /** «Now on screen: Telegram, Чаты.», for the end of a task (K65 item 3). */
    fun nowLine(r: Reading): String = when (r.closed) {
        Closed.OWN_APP -> tr("Now: the $APP_NAME chat.", "지금: $APP_NAME 대화.")
        else -> tr("Now on screen: ${placeOf(r.app, r.title)}.", "지금 화면: ${placeOf(r.app, r.title)}.")
    }

    /** A brief look at a screen after an action («Без экрана»): where, and up to two list items or buttons. */
    fun brief(r: Reading): String {
        if (r.closed != null) return whereText(r)
        val more = r.list.take(2).map { it.spoken }.ifEmpty { r.buttons.take(2).map { it.spoken } }
        val tail = if (more.isEmpty()) "" else " " + tr("First: ${more.joinToString("; ")}.", "처음: ${more.joinToString("; ")}.")
        return nowLine(r) + tail
    }

    private fun placeOf(app: String?, title: String?): String {
        val a = app ?: tr("an unknown app", "알 수 없는 앱")
        return if (title.isNullOrBlank() || title.equals(a, ignoreCase = true)) a else "$a, $title"
    }

    private fun where(app: String?, title: String?): String = "${placeOf(app, title)}."

    private fun closedText(r: Reading, closed: Closed): String {
        val app = r.app ?: tr("this app", "이 앱")
        return when (closed) {
            Closed.OWN_APP -> tr(
                "$APP_NAME itself is open. Open the app you need, say «open …», and I will describe its screen.",
                "$APP_NAME 자체가 열려 있어요. 필요한 앱을 «… 열어»라고 말하면 그 화면을 설명할게요.",
            )
            Closed.BANK -> tr(
                "$app is a banking or payment app: I do not read its screen and press nothing in it.",
                "$app 은(는) 은행·결제 앱이라 화면을 읽지 않고 아무것도 누르지 않아요.",
            )
            Closed.CLOUD_PRIVATE -> tr(
                "The screen of $app stays closed while the brain is a cloud model. On the phone's model I can describe it.",
                "클라우드 모델일 때는 $app 화면을 열지 않아요. 휴대폰 모델이면 설명할 수 있어요.",
            )
            Closed.PROTECTED -> tr(
                "The screen of $app is protected from reading, so I cannot say what is on it.",
                "$app 화면은 읽기가 막혀 있어서 무엇이 있는지 말할 수 없어요.",
            )
            Closed.EMPTY -> tr(
                "$app: I see no text or buttons on this screen. It may still be loading; ask again in a moment.",
                "$app: 이 화면에 글자나 버튼이 보이지 않아요. 아직 열리는 중일 수 있어요. 잠시 후 다시 물어보세요.",
            )
            Closed.MEDIA -> {
                val own = r.pictureText?.let { tr(" Its caption: «${short(it, MAX_READ)}».", " 설명: «${short(it, MAX_READ)}».") }.orEmpty()
                tr(
                    "$app: there is a picture or a video without text here.$own I can describe a photo through My computer or the cloud, if you allow it.",
                    "$app: 글자 없는 사진이나 동영상이 있어요.$own 허락하면 내 컴퓨터나 클라우드로 사진을 설명할 수 있어요.",
                )
            }
        }
    }

    // ---- helpers -----------------------------------------------------------------------------------------------

    private fun closedKind(screen: CompressedScreen, bank: Boolean): Closed? {
        if (!screen.captureBlocked) return if (bank) Closed.BANK else null
        val text = screen.text
        return when {
            screen.packageName == null && text.contains(OWN_APP_MARK) -> Closed.OWN_APP
            bank -> Closed.BANK
            CLOUD_MARKS.any { text.contains(it) } -> Closed.CLOUD_PRIVATE
            else -> Closed.PROTECTED
        }
    }

    /** GOLOS's own screen (ToolExecutor.OWN_APP) and the cloud gate's notices (CloudScreenGuard). */
    private const val OWN_APP_MARK = "OWN APP:"
    private val CLOUD_MARKS = listOf("PRIVATE APP:", "NOT SENT:")

    /** A list item for the ear: its first line of text, cut short, and its unread counter («Мама, 2 новых»). */
    private fun itemSpoken(n: UiNode, label: String): String {
        val first = firstText(n) ?: label
        val unread = unreadOf(n)
        val name = short(first)
        return if (unread != null) tr("$name, $unread new", "$name, 새 메시지 $unread") else name
    }

    private fun buttonSpoken(n: UiNode, label: String): String {
        val name = short(label)
        return if (n.checkable) {
            if (n.checked) tr("$name (on)", "$name (켜짐)") else tr("$name (off)", "$name (꺼짐)")
        } else {
            name
        }
    }

    /** The first non-blank text in [n]'s subtree, top to bottom (the chat's name, not its last message). */
    private fun firstText(n: UiNode): String? {
        n.text?.trim()?.takeIf { it.isNotEmpty() && !COUNTER.matches(it) }?.let { return it }
        for (c in n.children) firstText(c)?.let { return it }
        return n.contentDescription?.trim()?.takeIf { it.isNotEmpty() && n.children.isEmpty() }
    }

    /** An unread counter in [n]'s subtree: a small badge holding only a number, or a description saying «unread». */
    private fun unreadOf(n: UiNode): Int? {
        fun walk(x: UiNode, top: Boolean): Int? {
            if (!top) {
                val t = x.text?.trim()
                val small = x.bounds.right - x.bounds.left <= (n.bounds.right - n.bounds.left) / 6
                if (t != null && COUNTER.matches(t) && small) return t.toIntOrNull()
                x.contentDescription?.let { d -> UNREAD.find(d.lowercase())?.let { m -> return m.groupValues[1].toIntOrNull() } }
            }
            for (c in x.children) walk(c, false)?.let { return it }
            return null
        }
        return walk(n, true)?.takeIf { it > 0 }
    }

    private val COUNTER = Regex("^\\d{1,4}\\+?$")
    private val UNREAD = Regex("(\\d{1,4})\\s*(?:непрочитан|новых|новое|новое сообщение|unread|new)")

    /** The largest picture or video on the screen (an image, a surface or a player covering much of it), or null. */
    private fun pictureOf(screen: CompressedScreen): UiNode? {
        val screenArea = screen.displayWidth.toLong() * screen.displayHeight
        var best: UiNode? = null
        fun walk(n: UiNode) {
            if (isImage(n.className) && area(n) >= screenArea * PICTURE_SHARE && (best == null || area(n) > area(best!!))) best = n
            for (c in n.children) walk(c)
        }
        for (n in screen.elements.values) walk(n)
        return best
    }

    private fun isImage(className: String?): Boolean {
        val c = className?.substringAfterLast('.') ?: return false
        return IMAGE_CLASSES.any { c.contains(it) }
    }

    private val IMAGE_CLASSES = listOf("ImageView", "SurfaceView", "TextureView", "VideoView", "PlayerView", "PhotoView")

    private fun inSystemBar(n: UiNode, h: Int): Boolean = n.bounds.bottom <= h * STATUS_SHARE || n.bounds.top >= h * (1 - NAV_SHARE)

    private fun descendants(n: UiNode, out: MutableSet<UiNode>) {
        for (c in n.children) {
            out += c
            descendants(c, out)
        }
    }

    private fun wide(n: UiNode, w: Int): Boolean = n.bounds.right - n.bounds.left >= w * 0.6

    private fun area(n: UiNode): Long = (n.bounds.right - n.bounds.left).coerceAtLeast(0).toLong() * (n.bounds.bottom - n.bounds.top).coerceAtLeast(0)

    /** [text] cut at a word to at most [max] characters, for the ear. */
    fun short(text: String, max: Int = MAX_SPOKEN): String {
        val t = text.replace(Regex("\\s+"), " ").trim()
        if (t.length <= max) return t
        val cut = t.take(max)
        val space = cut.lastIndexOf(' ')
        return (if (space >= max / 2) cut.substring(0, space) else cut).trimEnd(',', ';', ':', ' ', '.') + "…"
    }

    /** «org.telegram.messenger» → «Messenger»: the last part of the package, when the launcher has no name for it. */
    private fun fromPackage(pkg: String): String = pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }

    private const val TOP_SHARE = 0.08
    private const val TITLE_SHARE = 0.2
    private const val STATUS_SHARE = 0.035
    private const val NAV_SHARE = 0.04
    private const val PICTURE_SHARE = 0.35
    private const val MAX_BUTTON = 30
    private const val MAX_READ = 120
}
