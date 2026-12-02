package com.phoneuse.model.manager

import com.phoneuse.i18n.AppLanguage
import com.phoneuse.i18n.Lang
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/** GOLOS K21 (K19): model sizes with units in the app's language, "2,59 ГБ" / "24 МБ" in Russian. */
class ModelSizesTest {
    private val before = Lang.current
    private val locale = Locale.getDefault()

    @After fun restore() {
        Lang.choose(null)
        Lang.current = before
        Locale.setDefault(locale)
    }

    @Test fun russianUnits() {
        Locale.setDefault(Locale("ru", "RU"))
        Lang.choose(AppLanguage.RUSSIAN)
        assertEquals("2,59 ГБ", ModelSizes.format(ModelCatalog.GEMMA4_E2B.sizeBytes!!))
        assertEquals("24 МБ", ModelSizes.format(24_000_000L))
        assertEquals("129 МБ", ModelSizes.format(129_000_000L))
        assertEquals("1,00 ГБ", ModelSizes.format(1_000_000_000L))
    }

    @Test fun englishUnits() {
        Locale.setDefault(Locale.US)
        Lang.choose(AppLanguage.ENGLISH)
        assertEquals("2.59 GB", ModelSizes.format(2_590_000_000L))
        assertEquals("999 MB", ModelSizes.format(999_000_000L))
    }
}
