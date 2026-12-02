package com.phoneuse.proactive

/**
 * The order of the background work that looks places up on the internet (GOLOS K20, audit finding 6). Leave times
 * and the briefing's weather send an event's place or the phone's area to OpenStreetMap (Nominatim); that happens
 * only with Settings › Proactive help › "Look up places on the internet" on (NudgePrefs.backgroundGeocode, off by
 * default), and the weather's area is looked up only once the on-phone model that would use it is there.
 */
internal object BackgroundGeo {
    /** Whether leave times may look an event's place up ([switchOn]: the setting). */
    fun travel(switchOn: Boolean): Boolean = switchOn

    /**
     * The weather's model and area, in the order that sends nothing needlessly: the setting, then the on-phone [model],
     * and only then the [area] lookup. Null, with nothing looked up past the first "no", when any step has none.
     */
    suspend fun <M : Any> weather(switchOn: Boolean, model: suspend () -> M?, area: suspend () -> String?): Pair<M, String>? {
        if (!switchOn) return null
        val m = model() ?: return null
        val a = area() ?: return null
        return m to a
    }
}
