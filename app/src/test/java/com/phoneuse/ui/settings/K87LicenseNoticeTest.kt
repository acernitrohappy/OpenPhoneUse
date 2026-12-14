package com.phoneuse.ui.settings

import org.junit.Assert.assertTrue
import org.junit.Test

/** K87: the app shows OpenPhoneUse's MIT notice in full (copyright line and permission notice). */
class K87LicenseNoticeTest {
    @Test
    fun theFullMitNoticeOfOpenPhoneUseIsInTheApp() {
        assertTrue(OPENPHONEUSE_LICENSE.contains("Copyright (c) 2026 joungminsung"))
        assertTrue(OPENPHONEUSE_LICENSE.contains("Permission is hereby granted, free of charge"))
        assertTrue(OPENPHONEUSE_LICENSE.contains("THE SOFTWARE IS PROVIDED \"AS IS\""))
    }
}
