package com.phoneuse.agent.skills

/**
 * GOLOS K67: the names a family word may be saved under. «Позвони мамочке» finds the contact «Мама», «ответь матери»
 * the sender «Мама», «позвони маме» the contact «Мамочка». A word of a group in any case («маме», «мамочку», «матери»)
 * gives the other words of its group, in the nominative, for the contact search to try after the forms of the word
 * itself ([com.phoneuse.agent.QuickParser.nameForms]). Who is called is still the contact the phone found, and the CALL
 * card still names it and asks.
 */
object KinNames {
    private class Group(val names: List<String>, forms: List<String>) {
        val forms: Set<String> = (names + forms).map(::key).toSet()
    }

    private val GROUPS = listOf(
        Group(
            listOf("мама", "мамочка", "мамуля", "мать", "mom", "mum"),
            listOf("мамы", "маме", "маму", "мамой", "мам", "мамочки", "мамочке", "мамочку", "мамочкой", "мамуле", "мамулю", "мамули", "матери", "матерью", "mother", "mommy", "mummy"),
        ),
        Group(
            listOf("папа", "папочка", "папуля", "отец", "dad"),
            listOf("папы", "папе", "папу", "папой", "пап", "папочке", "папочку", "папуле", "папулю", "отца", "отцу", "отцом", "father", "daddy"),
        ),
        Group(
            listOf("бабушка", "бабуля", "grandma"),
            listOf("бабушке", "бабушку", "бабушки", "бабуле", "бабулю", "бабули", "granny", "grandmother"),
        ),
        Group(
            listOf("дедушка", "дед", "дедуля", "grandpa"),
            listOf("дедушке", "дедушку", "дедушки", "деда", "деду", "дедуле", "дедулю", "grandfather"),
        ),
        Group(listOf("сын", "сынок", "сыночек", "son"), listOf("сыном", "сыну", "сына", "сынку", "сыночку", "сынишке")),
        Group(
            listOf("дочь", "дочка", "доча", "доченька", "daughter"),
            listOf("дочери", "дочкой", "дочерью", "дочки", "дочке", "дочку", "доче", "дочу", "доченьке", "доченьку"),
        ),
        Group(listOf("жена", "жёнушка", "wife"), listOf("жене", "жену", "жены", "женой", "женушка", "женушке", "жёнушке")),
        Group(listOf("муж", "муженёк", "husband"), listOf("мужу", "мужа", "муженек", "муженьку")),
        Group(listOf("брат", "братик", "братишка", "brother"), listOf("брату", "брата", "братику", "братишке")),
        Group(listOf("внук", "внучок", "grandson"), listOf("внуку", "внука", "внуком", "внучек", "внучеку")),
        Group(listOf("внучка", "внученька", "granddaughter"), listOf("внучке", "внучку", "внучки", "внучкой", "внученьке", "внученьку")),
        Group(listOf("тётя", "тётка", "aunt"), listOf("тете", "тетю", "тети", "тетей", "тетке", "тетку")),
        Group(listOf("дядя", "дядька", "uncle"), listOf("дяде", "дядю", "дяди", "дядей")),
        Group(
            listOf("сестра", "сестрёнка", "сестричка", "sister"),
            listOf("сестре", "сестру", "сестры", "сестренка", "сестрёнке", "сестренке", "сестричке"),
        ),
    )

    /** «моей маме», «my mom»: the possessive is not part of the name. */
    private val OWN = setOf("моей", "моему", "моя", "мой", "мою", "моего", "моим", "моими", "нашей", "нашему", "наша", "наш", "my", "our")

    private fun key(s: String) = s.trim().lowercase().replace('ё', 'е')

    /** The other names of [said]'s family group (nominatives, said form's own first), or empty for any other name. */
    fun alternates(said: String): List<String> {
        val words = said.trim().split(Regex("\\s+")).filter { it.isNotEmpty() && key(it) !in OWN }
        val one = words.singleOrNull() ?: return emptyList()
        val group = GROUPS.firstOrNull { key(one) in it.forms } ?: return shortNames(one)
        return group.names
    }

    /**
     * GOLOS K93: first names and what people call each other by («серёга», «димон», «леночка»): the contact may be saved under
     * any of them. One short name of several people («Саша», «Женя») belongs to each full name; who is meant is then the
     * contact found, or a question when there are several.
     */
    private val SHORT_NAMES: Map<String, String> = linkedMapOf(
        "Сергей" to "серёга серёжа серёжка сергуня",
        "Александр" to "саша саня сашка сашенька шурик санёк сашок",
        "Александра" to "саша сашка сашенька шура",
        "Алексей" to "лёша лёха лёшка алёша алёшка",
        "Дмитрий" to "дима димон димка митя димочка",
        "Иван" to "ваня ванька ванечка ванёк",
        "Михаил" to "миша мишка мишаня мишенька",
        "Николай" to "коля колька колян коленька",
        "Андрей" to "андрюха андрюша дрюня",
        "Владимир" to "вова володя вовка вовчик вован",
        "Владислав" to "влад владик",
        "Вячеслав" to "слава славик",
        "Евгений" to "женя женёк женька",
        "Евгения" to "женя женька женечка",
        "Константин" to "костя костик костян",
        "Павел" to "паша пашка павлик пашенька",
        "Пётр" to "петя петька петруха",
        "Роман" to "рома ромка ромчик",
        "Юрий" to "юра юрка юрик юрчик",
        "Виктор" to "витя витька витёк",
        "Василий" to "вася васька васёк",
        "Анатолий" to "толя толик толян",
        "Борис" to "боря борька",
        "Григорий" to "гриша гришка",
        "Денис" to "дениска дэн ден",
        "Егор" to "егорка гоша",
        "Игорь" to "игорёк игорёша",
        "Илья" to "илюха илюша",
        "Кирилл" to "кирюха кирюша",
        "Максим" to "макс максимка максик",
        "Антон" to "антоха антошка тоха",
        "Артём" to "тёма артёмка",
        "Никита" to "никитос никитка",
        "Олег" to "олежка олежек",
        "Станислав" to "стас стасик",
        "Степан" to "стёпа стёпка",
        "Тимофей" to "тима тимоша",
        "Тимур" to "тимурчик",
        "Фёдор" to "федя федька",
        "Леонид" to "лёня лёнька",
        "Лев" to "лёва лёвушка",
        "Геннадий" to "гена генка",
        "Валентин" to "валя валик",
        "Валентина" to "валя валюша валечка",
        "Вадим" to "вадик",
        "Виталий" to "виталик",
        "Георгий" to "гоша жора",
        "Семён" to "сёма сеня",
        "Руслан" to "русик",
        "Анна" to "аня анечка анька нюра анюта",
        "Мария" to "маша машка машенька маруся маня",
        "Елена" to "лена ленка леночка алёна",
        "Екатерина" to "катя катька катюша катенька",
        "Ольга" to "оля олька оленька",
        "Наталья" to "наташа наташка ната",
        "Наталия" to "наташа наташка ната",
        "Татьяна" to "таня танька танечка танюша",
        "Ирина" to "ира ирка ирочка ириша",
        "Светлана" to "света светка светочка",
        "Юлия" to "юля юлька юленька",
        "Анастасия" to "настя настька настенька ася",
        "Дарья" to "даша дашка дашенька",
        "Ксения" to "ксюша ксюха",
        "Людмила" to "люда люся милочка",
        "Любовь" to "любаша",
        "Надежда" to "надюша надя",
        "Галина" to "галя галка галочка",
        "Нина" to "ниночка нинка",
        "Вера" to "верочка верка",
        "Зинаида" to "зина зиночка",
        "Тамара" to "тома тамарочка",
        "Раиса" to "рая",
        "Лидия" to "лида лидочка",
        "Лариса" to "лара лариска",
        "Маргарита" to "рита риточка",
        "Марина" to "маринка мариночка",
        "Виктория" to "вика викуля викуся",
        "Вероника" to "ника",
        "Полина" to "поля полинка",
        "Софья" to "соня софа сонечка",
        "София" to "соня софа сонечка",
        "Елизавета" to "лиза лизка лизонька",
        "Алла" to "аллочка",
        "Алина" to "алинка",
        "Кристина" to "кристя крис",
        "Яна" to "янка",
        "Оксана" to "ксана оксанка",
        "Диана" to "дианка",
        "Валерий" to "валера валерка",
        "Валерия" to "лера леруся",
        "Антонина" to "тоня",
        "Римма" to "риммочка",
        "Клавдия" to "клава",
        "Арсений" to "сеня арсюша",
        "Богдан" to "богданчик",
        "Матвей" to "матвейка мотя",
        "Даниил" to "даня данила данька",
        "Глеб" to "глебушка",
        "Марк" to "маркуша",
        "Эдуард" to "эдик",
        "Ярослав" to "ярик",
        "Арина" to "ариша",
        "Варвара" to "варя",
        "Ульяна" to "уля",
        "Инна" to "инночка",
        "Эльвира" to "эля",
    )

    /** The words that are a name only with a capital or beside a verb of calling: «вера», «слава», «света» mean something else too. */
    private val ALSO_WORDS = setOf("вера", "веры", "вере", "веру", "верой", "слава", "славы", "славе", "славу", "славой", "любовь", "любви", "лев", "льва", "тома", "рая", "ника", "поля", "полю", "полем", "поле", "тоня", "галка", "галки", "ден", "марк", "софа", "софу", "крис", "ната", "рома", "роман", "романа", "рому")

    /** The case forms of [name] (nominative, lower case). */
    private fun forms(name: String): List<String> {
        val n = key(name)
        val stem = n.dropLast(1)
        val soft = stem.lastOrNull()?.let { it in "гкхжшчщ" } == true
        return when (n.last()) {
            'а' -> listOf(n, stem + "е", stem + "у", stem + if (soft) "и" else "ы", stem + "ой", stem + "ей")
            'я' -> listOf(n, stem + "е", stem + "и", stem + "ю", stem + "ей")
            'й' -> listOf(n, stem + "я", stem + "ю", stem + "ем", stem + "е")
            'ь' -> listOf(n, stem + "я", stem + "ю", stem + "ем", stem + "и")
            'к' -> listOf(n, n + "а", n + "у", n + "ом", if (n.endsWith("ек") && n.length > 3) n.dropLast(2) + "ьку" else n + "у", if (n.endsWith("ек") && n.length > 3) n.dropLast(2) + "ьком" else n + "ом")
            in 'а'..'я' -> listOf(n, n + "а", n + "у", n + "ом", n + "е")
            else -> listOf(n)
        }
    }

    /** Every case form → the full names it may be («саше» → Александр, Александра). */
    private val BY_FORM: Map<String, List<String>> by lazy {
        val out = HashMap<String, LinkedHashSet<String>>()
        for ((full, shorts) in SHORT_NAMES) for (n in shorts.split(' ') + full) for (f in forms(n)) out.getOrPut(f) { LinkedHashSet() } += full
        // Irregular ones the endings do not give.
        for ((f, full) in listOf("льву" to "Лев", "павлу" to "Павел", "петру" to "Пётр", "любови" to "Любовь", "павла" to "Павел", "петра" to "Пётр", "павлом" to "Павел", "петром" to "Пётр")) out.getOrPut(f) { LinkedHashSet() } += full
        out.mapValues { it.value.toList() }
    }

    /** The other names of a person called [said] (one word, any case), or empty for a word that is no known first name. */
    private fun shortNames(said: String): List<String> {
        val fulls = BY_FORM[key(said)] ?: return emptyList()
        // The very name said comes first, then the full names, then the other short ones.
        val own = fulls.flatMap { f -> (SHORT_NAMES.getValue(f).split(' ') + f).filter { key(said) in forms(it) } }
        return (own + fulls + fulls.flatMap { SHORT_NAMES.getValue(it).split(' ') }).map { it.replaceFirstChar(Char::uppercase) }.distinct()
    }

    private val PATRONYMIC = Regex("^[а-я]+(?:вич|вич[ауе]|вичем|вн[ауые]|вной|ичн[ауые]|ичной)$")

    /** Whether [word] (any case) is a family word, a first name people go by, or a patronymic. */
    fun known(word: String): Boolean = key(word).let { k -> k.length >= 3 && (GROUPS.any { k in it.forms } || k in BY_FORM && k !in ALSO_WORDS || k.length > 6 && PATRONYMIC.matches(k)) }

    /** Whether [word] is a family word («мамочке»): its names are one person's. */
    fun family(word: String): Boolean = GROUPS.any { key(word) in it.forms }

    /** [known], and the names that are everyday words too: only where a person is expected (after «позвони», «напиши»). */
    fun person(word: String): Boolean = known(word) || key(word) in BY_FORM

    /** Whether [word] is a patronymic («Петровне»): the second word of a name. */
    fun patronymic(word: String): Boolean = PATRONYMIC.matches(key(word))

    /** Whether [name] (a sender, a contact) is one of [said]'s family names ([alternates]): «Мама» for «мамочке». */
    fun matches(said: String, name: String): Boolean = alternates(said).any { key(it) == key(name) }
}
