package com.phoneuse.agent

import com.phoneuse.privacy.SecretScreen
import com.phoneuse.screen.CompressedScreen
import com.phoneuse.screen.UiNode

/**
 * GOLOS K89 (audit finding S4): a field whose content only the user types: a password or PIN, a bank card's number, term,
 * holder and CVV, a code from an SMS. Judged by what names the field (its hint, description, view id; for a field with
 * none of them the text right above or beside it), in Russian, English and the owner's other languages; never by what
 * is typed in it. Pure.
 */
object SecretField {
    /** A bank card's details and identity papers. */
    private val CARD = Regex(
        """(?iu)номер\s+(?:банковской\s+)?карт|карт[аыу]\s*№|срок\s+(?:действия|карты)|держател[ья]\s+карт|владел[а-я]+\s+карт|им[яі]\s+на\s+карт|""" +
            """(?<![a-zа-яё])(?:cvc|cvv|cvn|цвв|цвц|сvv)[2]?(?![a-zа-яё])|мм\s*/\s*гг|(?<![a-z])mm\s*/\s*yy|секретный\s+код|код\s+безопасности|""" +
            """номер\s+картк|термін\s+дії|номер\s+на\s+карта|card\s*(?:number|no\.?|holder)|name\s+on\s+card|expir(?:y|ation)|security\s*code|""" +
            """n[uú]mero\s+de\s+(?:la\s+)?tarjeta|(?:серия|номер)\s+(?:и\s+номер\s+)?паспорт|passport\s*(?:number|no)|кодовое\s+слово""",
    )

    /** Codes that are no secret: a discount, a city, a country, a parcel, an entrance, a QR. */
    private val PLAIN_CODE = Regex(
        """(?iu)(?:промо|штрих|qr|кьюар|почтовый|post(?:al)?|zip|promo|coupon|discount|country|area|city|region|bar|qr|product|item|invite|invitation|referral|source|dial|voucher|gift)[\s_-]*(?:код[а-я]*|code)|""" +
            """код[а-я]*\s+(?:город|стран|регион|товар|купон|приглаш|домофон|подъезд|скидк|промо|област|издели|заказ|отслеж|предложен|организац)[а-я]*|código\s+(?:postal|promocional|de\s+(?:descuento|área|pa[ií]s))""",
    )

    private val CAMEL = Regex("""(?<=[a-z0-9])(?=[A-Z])""")

    fun named(vararg names: String?): Boolean = names.filterNotNull().any { raw ->
        val s = PLAIN_CODE.replace(raw, " ")
        CARD.containsMatchIn(s) || SecretScreen.secretField(s)
    }

    /** Whether [node] of [screen] is such a field. */
    fun names(node: UiNode, screen: CompressedScreen): Boolean {
        val id = node.viewId?.substringAfterLast('/')?.replace(CAMEL, "_")?.replace(Regex("[_-]+"), " ")
        if (named(node.hint, node.contentDescription, id)) return true
        if (!node.hint.isNullOrBlank() || !node.contentDescription.isNullOrBlank()) return false
        return above(node, screen)?.let { it.length <= LABEL_CHARS && named(it) } == true
    }

    /** The caption of a field that has no name of its own: the nearest text above it, or on its left in the same row. */
    private fun above(node: UiNode, screen: CompressedScreen): String? = screen.elements.entries
        .filter { (_, n) -> n !== node && !n.editable && !n.isActionable && n.windowId == node.windowId }
        .mapNotNull { (i, n) ->
            val label = screen.fullLabels[i]?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val overlapsX = minOf(n.bounds.right, node.bounds.right) > maxOf(n.bounds.left, node.bounds.left)
            val overlapsY = minOf(n.bounds.bottom, node.bounds.bottom) > maxOf(n.bounds.top, node.bounds.top)
            val gap = when {
                overlapsX && n.bounds.bottom <= node.bounds.top -> node.bounds.top - n.bounds.bottom
                overlapsY && n.bounds.right <= node.bounds.left -> node.bounds.left - n.bounds.right
                else -> return@mapNotNull null
            }
            gap to label
        }
        .filter { it.first <= PointRisk.radiusPx(screen.density) }
        .minByOrNull { it.first }?.second

    private const val LABEL_CHARS = 60
}
