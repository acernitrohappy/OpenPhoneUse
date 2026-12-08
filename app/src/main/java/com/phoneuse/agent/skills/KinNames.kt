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
        Group(listOf("сын", "сынок", "сыночек", "son"), listOf("сыну", "сына", "сынку", "сыночку", "сынишке")),
        Group(
            listOf("дочь", "дочка", "доча", "доченька", "daughter"),
            listOf("дочери", "дочке", "дочку", "доче", "дочу", "доченьке", "доченьку"),
        ),
        Group(listOf("жена", "жёнушка", "wife"), listOf("жене", "жену", "женой", "женушка", "женушке", "жёнушке")),
        Group(listOf("муж", "муженёк", "husband"), listOf("мужу", "мужа", "муженек", "муженьку")),
        Group(listOf("брат", "братик", "братишка", "brother"), listOf("брату", "брата", "братику", "братишке")),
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
        val group = GROUPS.firstOrNull { key(one) in it.forms } ?: return emptyList()
        return group.names
    }

    /** Whether [name] (a sender, a contact) is one of [said]'s family names ([alternates]): «Мама» for «мамочке». */
    fun matches(said: String, name: String): Boolean = alternates(said).any { key(it) == key(name) }
}
