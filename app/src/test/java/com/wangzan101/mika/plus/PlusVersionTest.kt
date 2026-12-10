package com.wangzan101.mika.plus

import com.wangzan101.mika.about.AppVersion
import com.wangzan101.mika.plugin.SemVer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Формат версий форка (app/plus.gradle): <версия автора>-plus.<N>. */
class PlusVersionTest {
    @Test fun updaterOrdersForkBuilds() {
        assertTrue(AppVersion.isNewer("v0.1.58-plus.2", "0.1.58-plus.1"))
        assertTrue(AppVersion.isNewer("v0.1.58-plus.10", "0.1.58-plus.9"))
        assertTrue(AppVersion.isNewer("v0.1.59-plus.1", "0.1.58-plus.42"))
        assertFalse(AppVersion.isNewer("v0.1.58-plus.3", "0.1.58-plus.3"))
    }

    @Test fun pluginsAcceptForkVersion() {
        assertTrue(SemVer.isValid("0.1.58-plus.1"))
        assertTrue(SemVer.compare("0.1.46", "0.1.58-plus.1") < 0)
        assertTrue(SemVer.compare("0.1.9", "0.1.58-plus.1") < 0)
    }
}
