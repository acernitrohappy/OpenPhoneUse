package com.phoneuse.agent.skills

import com.phoneuse.agent.AgentEvent
import com.phoneuse.agent.AppCopy
import com.phoneuse.agent.AppInfo
import com.phoneuse.agent.RunEvidence
import com.phoneuse.agent.ServiceUnavailableException
import com.phoneuse.agent.TaskStatus
import com.phoneuse.agent.ToolExecutor
import com.phoneuse.agent.ToolResult
import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import com.phoneuse.i18n.tr
import com.phoneuse.model.InputItem
import com.phoneuse.risk.BankAppPolicy
import com.phoneuse.screen.CompressedScreen
import com.phoneuse.screen.UiNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.random.Random

/**
 * GOLOS K70 «реакции в ленте»: what the user's message asks of Instagram's likes and 🔥 reactions, read by rule (no
 * model): «поставь 10 лайков в ленте инстаграма», «лайкни 5 постов», «поставь огонёк на 3 истории», «поставь 🔥 на
 * сообщения в чате с Машей». Comments and follows are never done by this skill ([Ask.extra] marks a message that asks
 * for them too, so the reply says so). Anything else is null and goes its usual way.
 */
object ReactPhrases {
    enum class Target { FEED_LIKES, STORIES_FIRE, DIRECT_FIRE }

    /** One part of the request: [target] and the number the user said ([asked]; null: none said). */
    data class Part(val target: Target, val asked: Int?)

    /**
     * [chats]: the Direct chats the user named (their names as said and nominatives); [extra]: comments or follows asked
     * too; [copy]: which copy of Instagram the user named (K73: «второй инстаграм», «инстаграм копия»; K75).
     */
    data class Ask(
        val parts: List<Part>,
        val chats: List<String> = emptyList(),
        val extra: Boolean = false,
        val copy: AppCopy.Want = AppCopy.Want.ANY,
    )

    private const val L = "а-яёa-z0-9"

    private val OTHER_APPS = Regex("(?<![$L])(?:тикток|tiktok|ютуб|youtube|фейсбук|facebook|вконтакте|вк|vk|телеграм|telegram|ватсап|whatsapp|твиттер|twitter|x\\.com|threads|тредс)")
    private val INSTAGRAM = Regex("(?<![$L])(?:инст[а-я]*|instagram|insta|ig)(?![$L])")
    private val LIKE = Regex("(?<![$L])(?:лайк[а-я]*|like[sd]?|нравится|❤️?|♥)")

    /** K75: likes in the plural, no number: «открой инсту и поставь лайки» (some posts of the feed, [FeedReactPath.DEFAULT]). */
    private val LIKES = Regex("(?<![$L])(?:лайки|лайков|лайкосы|likes)(?![$L])")
    private val FIRE = Regex("(?:🔥|(?<![$L])(?:огон[её]?к[а-я]*|огоньк[а-я]*|огонь|огня|fire|flames?)(?![$L]))")
    private val FEED = Regex("(?<![$L])(?:ленте|лента|ленту|постов|поста|посты|пост|публикаци[а-я]*|feed|posts?)(?![$L])")
    private val STORIES = Regex("(?<![$L])(?:истори[а-я]*|сторис|stories|story)(?![$L])")
    private val DIRECT = Regex("(?<![$L])(?:сообщени[а-я]*|директ[а-я]*|direct|dm|чат[а-я]*|переписк[а-я]*|messages?|chats?)(?![$L])")
    private val FEED_WORD = Regex("(?<![$L])(?:ленте|лента|ленту|feed)(?![$L])")
    private val SEARCH = Regex("(?<![$L])(?:найди|поищи|ищи|найти|search|find|открой\\s+профиль)(?![$L])")
    private val ACT = Regex("(?<![$L])(?:поставь|поставьте|ставь|лайкни|лайкните|лайкай|отлайкай|залайкай|накидай|сделай|react|like|put|give)(?![$L])")
    private val EXTRA = Regex("(?<![$L])(?:прокомментир[а-я]*|комментари[а-я]*|коммент[а-я]*|подпиш[а-я]*|подписк[а-я]*|follow[a-z]*|comment[a-z]*|subscribe)(?![$L])")
    private val CHATS = Regex("(?:в\\s+)?(?:чат[а-я]*|переписк[а-я]*|диалог[а-я]*|директе)\\s+(?:с|со|у)\\s+(.+?)(?=$|[,.;!?]|\\s+(?:и\\s+)?(?:поставь|лайк|ещ[её])|\\s+(?:по|на)\\s)")

    private val NUMBERS = mapOf(
        "один" to 1, "одну" to 1, "одного" to 1, "одна" to 1, "пару" to 2, "два" to 2, "две" to 2, "двух" to 2, "три" to 3, "трех" to 3,
        "четыре" to 4, "четырех" to 4, "пять" to 5, "пяти" to 5, "шесть" to 6, "шести" to 6, "семь" to 7, "семи" to 7,
        "восемь" to 8, "восьми" to 8, "девять" to 9, "девяти" to 9, "десять" to 10, "десяти" to 10, "десяток" to 10, "десятку" to 10,
        "пятнадцать" to 15, "двадцать" to 20, "двадцати" to 20, "тридцать" to 30, "сорок" to 40, "пятьдесят" to 50, "пятидесяти" to 50,
        "сто" to 100, "сотню" to 100, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9, "ten" to 10, "twenty" to 20, "fifty" to 50, "hundred" to 100,
    )

    fun parse(message: String): Ask? {
        val t = message.trim().lowercase().replace('ё', 'е').replace(Regex("[«»\"“”„]"), "").replace(Regex("\\s+"), " ")
        if (t.isEmpty() || t.length > 300) return null
        if (!ACT.containsMatchIn(t) && !t.startsWith("лайк")) return null
        val likes = LIKE.find(t)
        val fire = FIRE.find(t)
        if (likes == null && fire == null) return null
        // Another app named, and Instagram not: that app's way (the model's).
        if (OTHER_APPS.containsMatchIn(t) && !INSTAGRAM.containsMatchIn(t)) return null
        // «найди в инстаграме платье и поставь лайк»: one post found by a search is the model's (and its cards).
        if (SEARCH.containsMatchIn(t)) return null
        val parts = ArrayList<Part>()
        if (likes != null) {
            // Likes go to the feed's posts: the feed, posts or Instagram must be named (a like on a message is not a feed's).
            // «поставь лайк на последний пост Маши» (one post, no number, no feed) stays the model's.
            val n = countNear(t, likes.range)
            // K75: «открой мой инстаграм копию и поставь лайки»: Instagram named, likes in the plural, no post or person named.
            val plural = n == null && INSTAGRAM.containsMatchIn(t) && LIKES.containsMatchIn(t) && !FEED.containsMatchIn(t) && !TO_WHOM.containsMatchIn(t)
            if ((FEED.containsMatchIn(t) || INSTAGRAM.containsMatchIn(t)) && (n != null || FEED_WORD.containsMatchIn(t) || plural)) parts += Part(Target.FEED_LIKES, n)
        }
        if (fire != null) {
            val after = t.substring(fire.range.first)
            val target = when {
                STORIES.containsMatchIn(after) -> Target.STORIES_FIRE
                DIRECT.containsMatchIn(after) -> Target.DIRECT_FIRE
                STORIES.containsMatchIn(t) -> Target.STORIES_FIRE
                DIRECT.containsMatchIn(t) -> Target.DIRECT_FIRE
                else -> null
            }
            if (target != null) parts += Part(target, countNear(t, fire.range))
        }
        if (parts.isEmpty()) return null
        val chats = CHATS.find(t)?.groupValues?.get(1)?.let(::names).orEmpty()
        return Ask(parts, chats, EXTRA.containsMatchIn(t), copy(t))
    }

    /**
     * K73/K75: the copy of Instagram the words next to its name ask for: «второй инстаграм», «мой инстаграм копия»,
     * «основной инстаграм». Only the words right before and after the name: «поставь 2 лайка» is no copy.
     */
    private fun copy(t: String): AppCopy.Want {
        val w = t.split(' ').map { it.trim(',', '.', '!', '?', ':') }
        val at = w.indexOfFirst { INSTAGRAM.matches(it) }
        if (at < 0) return AppCopy.Want.ANY
        val near = listOfNotNull(w.getOrNull(at - 1), w[at], w.getOrNull(at + 1)).filter { it.toIntOrNull() == null }
        return AppCopy.parse(near.joinToString(" ")).want
    }

    /** «лайки Маше», «лайки на посты Пети»: someone's posts, the model's (and its cards). */
    private val TO_WHOM = Regex("(?<![$L])(?:на\\s+(?:странице|профиле|аккаунте)|у\\s+[а-я]+|[а-я]+(?:е|у)\\s+в\\s+инст)")

    /** The number said next to the word at [range]: just before it («10 лайков», «по десять лайков»), else just after. */
    private fun countNear(t: String, range: IntRange): Int? {
        val before = t.substring(0, range.first).trim().split(' ').takeLast(3).asReversed()
        before.firstNotNullOfOrNull(::number)?.let { return it }
        val after = t.substring(range.last + 1).trim().split(' ').take(3)
        return after.firstNotNullOfOrNull(::number)
    }

    private fun number(word: String): Int? {
        val w = word.trim(',', '.', '!', '?', ':')
        return w.toIntOrNull()?.takeIf { it in 1..1000 } ?: NUMBERS[w]
    }

    /** «машей и петей» → [Маша, Петя]; each name as said comes with its nominatives (the chat's title). */
    private fun names(raw: String): List<String> =
        raw.split(Regex("\\s*(?:,|\\s+и\\s+|\\s+and\\s+)\\s*")).map { it.trim() }.filter { it.isNotEmpty() && it.split(' ').size <= 3 }
            .map { n -> SkillPhrases.nominative(n).let { f -> f.firstOrNull { !SPELLING.containsMatchIn(it) } ?: f.first() }.replaceFirstChar { it.uppercase() } }
            .distinct().take(MAX_CHATS)

    const val MAX_CHATS = 3

    /** «Машя», «Даши»: a nominative guessed against Russian spelling (жи-ши, ча-ща), never the chat's name. */
    private val SPELLING = Regex("[жшщчц]я$|[жшщч]ы$")
}

/**
 * GOLOS K70: likes in Instagram's feed and 🔥 on stories or on the named Direct chats' messages, done by the code with
 * no model between the steps (as K59 and K67). Every touch is a call of the run's own [ToolExecutor], so RiskGuard (a
 * like is not a send, so it asks nothing by itself), BankAppPolicy and the screen checks apply as to a model's tap.
 *
 * The limits, by Instagram's rules and the owner's spec:
 * - at most [MAX] actions a request (more: [MAX], said why — Instagram limits automated activity and may block the
 *   account's actions);
 * - one card for the whole series before the first touch ([ToolExecutor.confirmSeries], voice «да/нет» included): it
 *   says what is done from the owner's name and who sees it; a «no» touches nothing;
 * - human pauses between actions, [PAUSE_MIN_MS]–[PAUSE_MAX_MS];
 * - a post is liked only while its button still reads «Нравится»/«Like»: an existing like is never taken back;
 * - 🔥 on personal messages only in the chats the user named, and named on the card; none named: a question, no touch;
 * - no comments, no follows; the reply names the first three authors and the count, and an honest stop where the
 *   elements are not found.
 */
internal class FeedReactPath(
    private val executor: ToolExecutor,
    private val evidence: RunEvidence,
    private val lookWaitMs: Int = SkillEngine.LOOK_WAIT_MS,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val random: Random = Random.Default,
) {
    private var seq = 0
    private var screen: CompressedScreen? = null

    private class Stop(val why: String) : Exception(why)

    suspend fun FlowCollector<AgentEvent>.perform(ask: ReactPhrases.Ask): AgentEvent.Finished? {
        if (!has("open_app") || !has("tap") || !has("get_screen")) return null
        val direct = ask.parts.firstOrNull { it.target == ReactPhrases.Target.DIRECT_FIRE }
        // 🔥 on personal messages without the chats named: asked, nothing touched.
        val askChats = direct != null && ask.chats.isEmpty()
        val parts = ask.parts.filterNot { askChats && it.target == ReactPhrases.Target.DIRECT_FIRE }
        if (parts.isEmpty()) return AgentEvent.Finished(chatsQuestion(), false, TaskStatus.COMPLETED)
        val app = instagram() ?: return failed(tr("Instagram is not on this phone. Nothing was done.", "이 휴대폰에 Instagram이 없어요. 아무것도 하지 않았어요."))
        // K73/K75: the copy the user named («мой инстаграм копия»), the one chosen earlier in the task, or the answer.
        val copy = copyOf(app, ask.copy)
        val plan = parts.map { it.target to (it.asked ?: DEFAULT).coerceIn(1, MAX) }
        val capped = parts.any { (it.asked ?: 0) > MAX }
        // One card for the whole series, before anything is opened or touched.
        if (!executor.confirmSeries(card(plan, ask.chats))) {
            return failed(tr("Did not put any: you did not confirm it. Nothing was touched.", "하나도 하지 않았어요. 확인하지 않았어요. 아무것도 누르지 않았어요."))
        }
        val lines = ArrayList<String>()
        var any = false
        var stopped = false
        try {
            open(app, copy)
            for ((target, n) in plan) {
                val r = when (target) {
                    ReactPhrases.Target.FEED_LIKES -> likeFeed(n)
                    ReactPhrases.Target.STORIES_FIRE -> fireStories(n)
                    ReactPhrases.Target.DIRECT_FIRE -> fireChats(n, ask.chats)
                }
                lines += r.text
                any = any || r.done > 0
                if (r.short) stopped = true
            }
        } catch (e: Stop) {
            lines += e.why
            stopped = true
        }
        if (capped) lines += capNote()
        if (askChats) lines += chatsQuestion()
        if (ask.extra) lines += tr("I do not write comments or follow anyone.", "댓글을 쓰거나 팔로우하지는 않아요.")
        val text = lines.joinToString(" ")
        return when {
            !any -> AgentEvent.Finished("", false, TaskStatus.FAILED, text)
            stopped -> AgentEvent.Finished("", false, TaskStatus.PARTIAL, text)
            else -> AgentEvent.Finished(text, false, TaskStatus.COMPLETED)
        }
    }

    private class Result(val done: Int, val text: String, val short: Boolean)

    // ---- the card ------------------------------------------------------------------------------------------------------

    private fun card(plan: List<Pair<ReactPhrases.Target, Int>>, chats: List<String>): String {
        val asks = plan.joinToString(" ") { (target, n) ->
            when (target) {
                ReactPhrases.Target.FEED_LIKES -> tr(
                    "Put ${count(n, Noun.LIKE)} in the Instagram feed on your behalf? The posts' authors will see it.",
                    "내 이름으로 Instagram 피드에 ${count(n, Noun.LIKE)}를 누를까요? 게시물 작성자가 보게 돼요.",
                )
                ReactPhrases.Target.STORIES_FIRE -> tr(
                    "Put 🔥 on ${count(n, Noun.STORY)} in Instagram on your behalf? The authors get the reaction in Direct.",
                    "내 이름으로 Instagram ${count(n, Noun.STORY)}에 🔥를 남길까요? 작성자가 Direct로 반응을 받아요.",
                )
                ReactPhrases.Target.DIRECT_FIRE -> tr(
                    "Put 🔥 on the last ${count(n, Noun.MESSAGE)} in Instagram Direct, in the chats: ${chats.joinToString(", ")}? The people in them will see it.",
                    "Instagram Direct 대화 ${chats.joinToString(", ")}의 최근 ${count(n, Noun.MESSAGE)}에 🔥를 남길까요? 상대가 보게 돼요.",
                )
            }
        }
        return asks
    }

    private fun capNote(): String = tr(
        "I do at most $MAX at a time: Instagram limits automated activity and may block the account's actions.",
        "한 번에 최대 ${MAX}개까지만 해요. Instagram이 자동 활동을 제한하고 계정 활동을 차단할 수 있어요.",
    )

    private fun chatsQuestion(): String = tr(
        "In which Direct chats should I put 🔥? I react to personal messages only in the chats you name, for example: «put a fire on the messages in the chat with Masha». Nothing was put on messages.",
        "어느 Direct 대화에 🔥를 남길까요? 개인 메시지에는 말씀하신 대화에만 반응해요. 예: «마샤와의 대화 메시지에 불꽃 남겨 줘». 메시지에는 아무것도 하지 않았어요.",
    )

    // ---- likes in the feed ---------------------------------------------------------------------------------------------

    private suspend fun FlowCollector<AgentEvent>.likeFeed(n: Int): Result {
        // The feed: the Home tab when it is there (the app may reopen on another tab).
        locate { s -> s.elements.entries.firstOrNull { (_, e) -> isHomeTab(e) }?.key }?.let { tap(it, tr("Feed", "피드")) }
        val authors = ArrayList<String>()
        val skipped = LinkedHashSet<String>()
        var unconfirmed = false
        var scrolls = 0
        var still = 0
        while (authors.size < n) {
            val s = screen ?: look() ?: break
            refuseBank(s)
            val buttons = likeButtons(s)
            val open = buttons.filter { (_, liked) -> !liked }.map { it.first }
            buttons.filter { it.second }.forEach { (i, _) -> author(s, i)?.takeIf { it !in authors }?.let { skipped += it } }
            val i = open.firstOrNull()
            if (i != null) {
                if (authors.isNotEmpty()) humanPause()
                val who = author(s, i)
                val bounds = s.elements[i]?.bounds
                val r = tap(i, tr("Like", "좋아요") + (who?.let { " $it" } ?: ""))
                if (confirmedLike(r.screen ?: screen, bounds) || confirmedLike(look(), bounds)) {
                    authors += who ?: tr("post ${authors.size + 1}", "게시물 ${authors.size + 1}")
                    evidence.action(tr("Like", "좋아요") + (who?.let { " $it" } ?: ""), true)
                    continue
                }
                // The button did not turn into «liked»: a second tap could take a like back, so the series stops here.
                unconfirmed = true
                break
            }
            if (scrolls >= n * SCROLLS_PER_ITEM + 2) break
            val before = s.text
            scrolls++
            val r = tool("scroll", buildJsonObject { put("direction", "down") }, tr("Scroll the feed", "피드 스크롤"), s)
            ending(r)
            screen = r.screen ?: look()
            if (screen?.text == before) {
                still++
                if (still >= 2) break
            } else {
                still = 0
            }
        }
        val skippedNote = if (skipped.isEmpty()) "" else " " + tr(
            "Already liked before, left as they were: ${skipped.size}.",
            "이미 좋아요가 눌린 ${skipped.size}개는 그대로 뒀어요.",
        )
        val unsure = if (!unconfirmed) "" else " " + tr(
            "The last «Like» did not show as liked, so I stopped rather than tap it again.",
            "마지막 좋아요가 눌린 것으로 보이지 않아 다시 누르지 않고 멈췄어요.",
        )
        if (authors.isEmpty() && unconfirmed) return Result(0, tr("No like was confirmed.", "확인된 좋아요가 없어요.") + unsure + skippedNote, true)
        if (authors.isEmpty()) {
            return Result(0, tr("I did not find a post to like in the feed: no «Like» button on the screen. Nothing was liked.", "피드에서 좋아요를 누를 게시물을 찾지 못했어요. 아무것도 누르지 않았어요.") + skippedNote, true)
        }
        val who = names(authors)
        if (authors.size < n) {
            return Result(
                authors.size,
                tr("Put ${count(authors.size, Noun.LIKE)} of $n: $who.", "$n 개 중 ${count(authors.size, Noun.LIKE)}를 눌렀어요: $who.") +
                    (unsure.ifEmpty { " " + tr("I found no more posts to like, so I stopped.", "더 누를 게시물이 없어서 멈췄어요.") }) + skippedNote,
                true,
            )
        }
        return Result(authors.size, tr("Put ${count(authors.size, Noun.LIKE)}: $who.", "${count(authors.size, Noun.LIKE)}를 눌렀어요: $who.") + skippedNote, false)
    }

    /** The like buttons of [s] with whether each is already liked (it reads «Unlike» / «Вам нравится», or is selected). */
    private fun likeButtons(s: CompressedScreen): List<Pair<Int, Boolean>> = s.elements.entries
        .filter { (_, e) -> e.clickable && !e.covered && likeState(e) != null && e.viewId?.let { id -> COMMENT_IDS.none { it in id.lowercase() } } != false }
        .sortedBy { (_, e) -> e.bounds.top }
        .map { (i, e) -> i to (likeState(e) == Liked.YES) }

    private enum class Liked { YES, NO }

    /** Whether [e] is a like button and its post is liked: its label («Нравится» / «Вам нравится»), or its selected state. */
    private fun likeState(e: UiNode): Liked? {
        val labels = listOfNotNull(e.contentDescription, e.text).map(::plain)
        return when {
            labels.any { it in UNLIKE } -> Liked.YES
            labels.any { it in LIKE } -> if (e.selected || e.checked) Liked.YES else Liked.NO
            else -> null
        }
    }

    /** The like at [bounds] now reads as liked on [s]. */
    private fun confirmedLike(s: CompressedScreen?, bounds: com.phoneuse.screen.Bounds?): Boolean {
        if (s == null || bounds == null) return false
        return s.elements.values.any { e -> near(e.bounds, bounds) && likeState(e) == Liked.YES }
    }

    private fun near(a: com.phoneuse.screen.Bounds, b: com.phoneuse.screen.Bounds) =
        kotlin.math.abs(a.centerX - b.centerX) <= NEAR_PX && kotlin.math.abs(a.centerY - b.centerY) <= NEAR_PX

    /** The post's author: the nearest profile name above element [i] («@name»), or null. */
    private fun author(s: CompressedScreen, i: Int): String? {
        val at = s.elements[i]?.bounds ?: return null
        val above = s.elements.values.filter { it.bounds.top < at.top && !it.text.isNullOrBlank() }
        val byId = above.filter { e -> e.viewId?.lowercase()?.let { id -> AUTHOR_IDS.any { it in id } } == true }.maxByOrNull { it.bounds.top }
        val name = (byId ?: above.filter { USERNAME.matches(it.text!!.trim()) }.maxByOrNull { it.bounds.top })?.text?.trim() ?: return null
        return if (name.startsWith("@")) name else "@$name"
    }

    private fun isHomeTab(e: UiNode): Boolean {
        val id = e.viewId?.lowercase().orEmpty()
        return e.clickable && (id.endsWith("feed_tab") || listOfNotNull(e.contentDescription, e.text).map(::plain).any { it in HOME })
    }

    // ---- 🔥 on stories -------------------------------------------------------------------------------------------------

    private suspend fun FlowCollector<AgentEvent>.fireStories(n: Int): Result {
        locate { s -> s.elements.entries.firstOrNull { (_, e) -> isHomeTab(e) }?.key }?.let { tap(it, tr("Feed", "피드")) }
        val first = locate { s -> storyRing(s) }
            ?: return Result(0, tr("I did not find stories at the top of the feed. No 🔥 was put.", "피드 위쪽에서 스토리를 찾지 못했어요. 🔥를 남기지 않았어요."), true)
        tap(first, tr("Open stories", "스토리 열기"))
        val authors = ArrayList<String>()
        while (authors.size < n) {
            val s = screen ?: look() ?: break
            val reply = find(s) { e -> e.editable || listOfNotNull(e.hint, e.text, e.contentDescription).map(::plain).any { l -> REPLY.any { l.startsWith(it) } } } ?: break
            val who = storyAuthor(s)
            if (authors.isNotEmpty()) humanPause()
            tap(reply, tr("Reactions", "반응"))
            val fire = locate { f -> fireButton(f) } ?: break
            val r = tap(fire, "🔥" + (who?.let { " $it" } ?: ""))
            if (r.output.trimStart().startsWith("OK")) {
                authors += who ?: tr("story ${authors.size + 1}", "스토리 ${authors.size + 1}")
                evidence.action("🔥" + (who?.let { " $it" } ?: ""), true)
            }
            if (authors.size >= n) break
            // The next story: a tap on the right edge, as a person does.
            val now = screen ?: look() ?: break
            val r2 = tool("tap", buildJsonObject { put("x", now.displayWidth * 9 / 10); put("y", now.displayHeight / 2) }, tr("Next story", "다음 스토리"), now)
            ending(r2)
            screen = r2.screen ?: look()
        }
        // Out of the stories, back to the feed.
        tool("press_key", buildJsonObject { put("key", "back") }, null, screen).let { r -> r.screen?.let { screen = it } }
        if (authors.isEmpty()) return Result(0, tr("I did not find the reactions of a story (🔥). No 🔥 was put.", "스토리 반응(🔥)을 찾지 못했어요. 🔥를 남기지 않았어요."), true)
        val who = names(authors)
        if (authors.size < n) return Result(authors.size, tr("Put 🔥 on ${count(authors.size, Noun.STORY)} of $n: $who. There were no more, so I stopped.", "$n 개 중 ${count(authors.size, Noun.STORY)}에 🔥를 남겼어요: $who. 더 없어서 멈췄어요."), true)
        return Result(authors.size, tr("Put 🔥 on ${count(authors.size, Noun.STORY)}: $who.", "${count(authors.size, Noun.STORY)}에 🔥를 남겼어요: $who."), false)
    }

    private fun storyRing(s: CompressedScreen): Int? = s.elements.entries.firstOrNull { (_, e) ->
        val labels = listOfNotNull(e.contentDescription, e.text).map(::plain)
        val id = e.viewId?.lowercase().orEmpty()
        e.clickable && labels.none { l -> OWN_STORY.any { it in l } } &&
            (labels.any { l -> STORY.any { it in l } } || "reel" in id && "avatar" in id)
    }?.key

    private fun storyAuthor(s: CompressedScreen): String? =
        s.elements.values.firstOrNull { e -> e.viewId?.lowercase()?.let { "reel_viewer_title" in it || "username" in it } == true && !e.text.isNullOrBlank() }
            ?.text?.trim()?.let { if (it.startsWith("@")) it else "@$it" }

    private fun fireButton(s: CompressedScreen): Int? = find(s) { e ->
        val raw = listOfNotNull(e.text, e.contentDescription)
        raw.any { "🔥" in it } || raw.map(::plain).any { l -> FIRE_WORDS.any { l == it || l.startsWith("$it ") } }
    }

    // ---- 🔥 on the named Direct chats ----------------------------------------------------------------------------------

    private suspend fun FlowCollector<AgentEvent>.fireChats(n: Int, chats: List<String>): Result {
        val done = ArrayList<String>()
        val missing = ArrayList<String>()
        for (chat in chats) {
            val inbox = locate { s -> find(s) { e -> e.clickable && (e.viewId?.lowercase()?.contains("inbox") == true || listOfNotNull(e.contentDescription, e.text).map(::plain).any { it in INBOX }) } }
            if (inbox != null) tap(inbox, tr("Direct", "Direct"))
            val row = locate { s -> s.elements.entries.firstOrNull { (_, e) -> e.clickable && SkillMatch.words(chat, listOfNotNull(e.text, e.contentDescription)) >= NAME_FIT }?.key }
            if (row == null) {
                missing += chat
                continue
            }
            tap(row, tr("Chat $chat", "대화 $chat"))
            val s = screen ?: look() ?: continue
            // Their messages: the bubbles on the left, the newest (lowest) first; one's own are on the right.
            val theirs = s.elements.entries.filter { (_, e) -> !e.text.isNullOrBlank() && !e.editable && e.bounds.right < s.displayWidth * 3 / 4 && e.bounds.left < s.displayWidth / 4 && e.bounds.top > s.displayHeight / 8 }
                .filter { (_, e) -> e.viewId?.lowercase()?.let { id -> "message" in id || "text" in id } ?: true }
                .sortedByDescending { (_, e) -> e.bounds.top }.map { it.key }.take(n)
            var put = 0
            for ((k, i) in theirs.withIndex()) {
                if (k > 0 || done.isNotEmpty()) humanPause()
                val on = screen ?: break
                val r = tool("long_press", buildJsonObject { put("index", i) }, tr("Hold the message", "메시지 길게 누르기"), on)
                ending(r)
                screen = r.screen ?: look()
                val fire = locate { f -> fireButton(f) } ?: break
                val t = tap(fire, "🔥 $chat")
                if (t.output.trimStart().startsWith("OK")) {
                    put++
                    evidence.action("🔥 $chat", true)
                }
            }
            if (put > 0) done += "$chat ($put)" else missing += chat
            tool("press_key", buildJsonObject { put("key", "back") }, null, screen).let { r -> r.screen?.let { screen = it } }
        }
        val missed = if (missing.isEmpty()) "" else " " + tr("Not done in: ${missing.joinToString(", ")} (the chat or its messages were not found).", "${missing.joinToString(", ")}: 대화나 메시지를 찾지 못했어요.")
        if (done.isEmpty()) return Result(0, tr("No 🔥 was put on messages.", "메시지에 🔥를 남기지 않았어요.") + missed, true)
        return Result(done.size, tr("Put 🔥 on messages in: ${done.joinToString(", ")}.", "메시지에 🔥를 남겼어요: ${done.joinToString(", ")}.") + missed, missing.isNotEmpty())
    }

    // ---- running -------------------------------------------------------------------------------------------------------

    private suspend fun instagram(): AppInfo? {
        val apps = try {
            executor.installedApps()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ServiceUnavailableException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }
        return apps.firstOrNull { it.packageName == PACKAGE } ?: apps.firstOrNull { SkillMatch.norm(it.label) == "instagram" }
    }

    /**
     * K73/K75: which copy of Instagram to open ([AppCopy.choose]): the one asked for, the one chosen earlier in this task,
     * the only one, or the user's answer to «Какой Instagram: основной или копию?». Kept for the rest of the task.
     */
    private suspend fun FlowCollector<AgentEvent>.copyOf(app: AppInfo, want: AppCopy.Want): Int {
        val copies = executor.appCopies(app.packageName)
        val copy = when (val c = AppCopy.choose(copies, want, executor.appCopyChoice[app.packageName])) {
            is AppCopy.Choice.Open -> c.copy
            AppCopy.Choice.Ask -> if (has("ask_user")) {
                val args = buildJsonObject {
                    put("question", AppCopy.question(app.label))
                    put("options", kotlinx.serialization.json.JsonArray(AppCopy.options.map { kotlinx.serialization.json.JsonPrimitive(it) }))
                }
                val out = tool("ask_user", args, null, null).output
                out.removePrefix("User answered:").trim().takeIf { out.startsWith("User answered:") }?.let { AppCopy.answer(it) }
                    ?.let { (AppCopy.choose(copies, it, null) as? AppCopy.Choice.Open)?.copy } ?: AppCopy.MAIN
            } else {
                AppCopy.MAIN
            }
        }
        executor.appCopyChoice[app.packageName] = copy
        return copy
    }

    private suspend fun FlowCollector<AgentEvent>.open(app: AppInfo, copy: Int) {
        val args = buildJsonObject { put("package", app.packageName); put("name", app.label); put("copy", copy) }
        val r = tool("open_app", args, tr("Open app: ${app.label}", "앱 열기: ${app.label}"), null)
        ending(r)
        evidence.action(tr("Open app: ${app.label}", "앱 열기: ${app.label}"), true)
        evidence.opened(app.label, app.packageName)
        screen = r.screen
        var looks = 0
        while (screen?.packageName != app.packageName && looks < SkillEngine.LOOKS) {
            looks++
            look()
        }
        if (screen?.packageName != app.packageName) throw Stop(tr("Instagram did not open. Nothing was put.", "Instagram이 열리지 않았어요. 아무것도 하지 않았어요."))
    }

    private suspend fun FlowCollector<AgentEvent>.tap(index: Int, shown: String): ToolResult {
        val on = screen ?: throw Stop(tr("I could not read the screen. Stopped.", "화면을 읽지 못해서 멈췄어요."))
        val r = tool("tap", buildJsonObject { put("index", index) }, shown, on)
        ending(r)
        screen = r.screen ?: on
        return r
    }

    /** An element of the latest screen by [pick]; read when there is none, and looked at twice more when not there yet. */
    private suspend fun FlowCollector<AgentEvent>.locate(pick: (CompressedScreen) -> Int?): Int? {
        if (screen == null) look()
        screen?.let { s -> refuseBank(s); pick(s)?.let { return it } }
        repeat(SkillEngine.LOOKS) {
            look()
            screen?.let { s -> refuseBank(s); pick(s)?.let { return it } }
        }
        return null
    }

    private fun find(s: CompressedScreen, test: (UiNode) -> Boolean): Int? =
        s.elements.entries.sortedBy { it.value.bounds.top }.firstOrNull { (_, e) -> !e.covered && test(e) }?.key

    private suspend fun FlowCollector<AgentEvent>.look(): CompressedScreen? {
        if (lookWaitMs > 0) tool("wait", buildJsonObject { put("ms", lookWaitMs) }, null, null)
        val r = tool("get_screen", JsonObject(emptyMap()), null, null)
        r.screen?.let { screen = it }
        return r.screen
    }

    private suspend fun refuseBank(s: CompressedScreen) {
        val pkg = s.packageName ?: return
        if (BankAppPolicy.isBlocked(pkg, executor.labelOf(pkg))) throw Stop(BankAppPolicy.userMessage())
    }

    /** A pause as a person makes between two likes: [PAUSE_MIN_MS]–[PAUSE_MAX_MS]. */
    private suspend fun humanPause() = pause(PAUSE_MIN_MS + random.nextLong(PAUSE_MAX_MS - PAUSE_MIN_MS + 1))

    /** Stops on a step that did not go through: a «no» on a card RiskGuard asked, a refusal, an error. */
    private fun ending(r: ToolResult) {
        val out = r.output.trimStart()
        r.screen?.let { screen = it }
        when {
            out.startsWith("CANCELLED") -> throw Stop(tr("You did not confirm a step, so I stopped there.", "단계를 확인하지 않아서 거기서 멈췄어요."))
            "BANK APP" in out -> throw Stop(BankAppPolicy.userMessage())
            out.startsWith("ERROR: LOCKED") || out.startsWith("LOCKED") -> throw Stop(tr("The phone is locked. Stopped.", "휴대폰이 잠겨 있어서 멈췄어요."))
            out.startsWith("ERROR") || out.startsWith("REFUSED") -> throw Stop(tr("A step failed: ${out.lineSequence().first().take(120)}. Stopped.", "단계가 실패했어요: ${out.lineSequence().first().take(120)}. 멈췄어요."))
        }
    }

    private suspend fun FlowCollector<AgentEvent>.tool(name: String, args: JsonObject, shown: String?, on: CompressedScreen?): ToolResult {
        if (name in ToolExecutor.DEVICE_TOOLS) emit(AgentEvent.DeviceUse)
        shown?.let { emit(AgentEvent.Acting("⚡ $it")) }
        val call = InputItem.FunctionCall("k70_${seq++}", name, args.toString())
        val r = executor.execute(call, on)
        r.card?.let { emit(AgentEvent.Card(it)) }
        return r
    }

    private fun has(tool: String): Boolean = tool !in executor.unavailable && executor.specs.any { it.name == tool }

    private fun failed(why: String) = AgentEvent.Finished("", false, TaskStatus.FAILED, why)

    enum class Noun { LIKE, STORY, MESSAGE }

    companion object {
        const val PACKAGE = "com.instagram.android"

        /** Actions a request at most (Instagram's limits on automated activity). */
        const val MAX = 10

        /** When the user said no number. */
        const val DEFAULT = 5
        const val PAUSE_MIN_MS = 1_500L
        const val PAUSE_MAX_MS = 3_000L

        private const val SCROLLS_PER_ITEM = 2
        private const val NEAR_PX = 24
        private const val NAME_FIT = 40

        private fun plain(s: String): String = s.trim().lowercase().replace('ё', 'е').replace(Regex("[«»\"“”„]"), "").replace(Regex("\\s+"), " ")

        private val LIKE = setOf("нравится", "like", "поставить отметку нравится", "좋아요")
        private val UNLIKE = setOf(
            "не нравится", "больше не нравится", "вам нравится", "убрать отметку нравится", "отменить отметку нравится", "удалить отметку нравится",
            "unlike", "liked", "좋아요 취소",
        )
        private val HOME = setOf("главная", "лента", "home", "feed", "홈")
        private val INBOX = setOf("сообщения", "direct", "директ", "messenger", "messages", "메시지")
        private val REPLY = listOf("отправить сообщение", "send message", "ответить", "reply", "메시지 보내기")
        private val STORY = listOf("история", "истории", "story", "stories", "스토리")
        private val OWN_STORY = listOf("ваша история", "your story", "내 스토리", "добавить")
        private val FIRE_WORDS = listOf("огонь", "огонек", "fire", "불꽃")
        private val COMMENT_IDS = listOf("comment", "reply")
        private val AUTHOR_IDS = listOf("profile_name", "username", "row_feed_photo_profile")
        private val USERNAME = Regex("@?[a-z0-9._]{2,30}")

        /** «@a, @b, @c и ещё 7»: the first three and how many more. */
        fun names(all: List<String>): String {
            val first = all.take(3).joinToString(", ")
            val more = all.size - 3
            return if (more > 0) first + " " + tr("and $more more", "외 ${more}개") else first
        }

        /** «10 лайков», «3 истории», «1 сообщение»: the number with its noun in the app language. */
        fun count(n: Int, noun: Noun): String = when (Lang.current) {
            AppLanguage.RUSSIAN -> "$n " + ru(n, noun)
            AppLanguage.KOREAN -> when (noun) {
                Noun.LIKE -> "좋아요 ${n}개"
                Noun.STORY -> "스토리 ${n}개"
                Noun.MESSAGE -> "메시지 ${n}개"
            }
            AppLanguage.ENGLISH -> "$n " + when (noun) {
                Noun.LIKE -> if (n == 1) "like" else "likes"
                Noun.STORY -> if (n == 1) "story" else "stories"
                Noun.MESSAGE -> if (n == 1) "message" else "messages"
            }
        }

        private fun ru(n: Int, noun: Noun): String {
            val forms = when (noun) {
                Noun.LIKE -> listOf("лайк", "лайка", "лайков")
                Noun.STORY -> listOf("историю", "истории", "историй")
                Noun.MESSAGE -> listOf("сообщение", "сообщения", "сообщений")
            }
            val d = n % 100
            return when {
                d in 11..14 -> forms[2]
                n % 10 == 1 -> forms[0]
                n % 10 in 2..4 -> forms[1]
                else -> forms[2]
            }
        }
    }
}
