package com.autoreply.bot.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionUtilsTest {

    @Test
    fun `saca la version de los tags normales y de prueba`() {
        assertEquals("2.3", VersionUtils.fromTag("v2.3"))
        assertEquals("2.2.22", VersionUtils.fromTag("prueba-pr2-v2.2.22"))
        assertEquals("1.10", VersionUtils.fromTag("V1.10 "))
    }

    @Test
    fun `una version de prueba nueva se ofrece sobre la instalada`() {
        assertTrue(VersionUtils.isNewer("2.2.23", "2.2.22"))
        assertTrue(VersionUtils.isNewer("2.2.22", "2.2"))
        assertFalse(VersionUtils.isNewer("2.2.22", "2.2.22"))
    }

    @Test
    fun `la version publicada 2_3 gana a cualquier prueba 2_2_x`() {
        assertTrue(VersionUtils.isNewer("2.3", "2.2.40"))
        assertFalse(VersionUtils.isNewer("2.2.40", "2.3"))
    }

    @Test
    fun `elige la mas nueva de la lista`() {
        val list = listOf("2.2", "2.2.21", "2.2.22", "2.1")
        assertEquals("2.2.22", VersionUtils.newest(list) { it })
        assertEquals(null, VersionUtils.newest(emptyList<String>()) { it })
        assertEquals("2.3", VersionUtils.newest(listOf("2.2.30", "2.3")) { it })
    }
}
