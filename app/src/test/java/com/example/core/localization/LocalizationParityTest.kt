package com.example.core.localization

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F-60: all four language maps must carry identical key sets, and keys
 * referenced from UI code (e.g. no_mail_app) must resolve in every language
 * instead of rendering the raw key.
 */
class LocalizationParityTest {
    @Suppress("UNCHECKED_CAST")
    private fun translations(): Map<AppLanguage, Map<String, String>> {
        val field = Localization::class.java.getDeclaredField("translations")
        field.isAccessible = true
        return field.get(Localization) as Map<AppLanguage, Map<String, String>>
    }

    @Test
    fun `all languages carry identical key sets`() {
        val map = translations()
        assertEquals(AppLanguage.entries.toSet(), map.keys)
        val reference = map.getValue(AppLanguage.ARABIC).keys
        map.forEach { (lang, strings) ->
            assertEquals("key drift in $lang", reference, strings.keys)
        }
    }

    @Test
    fun `no_mail_app resolves in every language`() {
        translations().forEach { (lang, strings) ->
            assertTrue("no_mail_app missing in $lang", strings.containsKey("no_mail_app"))
        }
    }
}
