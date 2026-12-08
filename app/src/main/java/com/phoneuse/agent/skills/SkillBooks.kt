package com.phoneuse.agent.skills

import android.content.Context
import java.io.File

/** GOLOS K59: the app's one [SkillBook], its saved skills in the app's private storage (`files/skills.json`). */
object SkillBooks {
    @Volatile private var book: SkillBook? = null

    fun of(context: Context): SkillBook = book ?: synchronized(this) {
        book ?: SkillBook(SkillStore(File(context.applicationContext.filesDir, "skills.json"))).also { book = it }
    }
}
