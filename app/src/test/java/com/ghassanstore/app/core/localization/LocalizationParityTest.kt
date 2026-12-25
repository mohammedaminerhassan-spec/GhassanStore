package com.ghassanstore.app.core.localization

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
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
