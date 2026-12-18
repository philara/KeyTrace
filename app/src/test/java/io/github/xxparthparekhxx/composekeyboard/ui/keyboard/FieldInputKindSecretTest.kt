package io.github.xxparthparekhxx.composekeyboard.ui.keyboard

import io.github.xxparthparekhxx.composekeyboard.data.FieldInputKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FieldInputKindSecretTest {

    @Test
    fun passwordAndPinAreSecret() {
        assertTrue(FieldInputKind.PASSWORD.isSecret)
        assertTrue(FieldInputKind.NUMBER_PASSWORD.isSecret)
    }

    @Test
    fun everyOtherFieldIsNotSecret() {
        val secrets = FieldInputKind.entries.filter { it.isSecret }.toSet()
        assertEquals(setOf(FieldInputKind.PASSWORD, FieldInputKind.NUMBER_PASSWORD), secrets)
        assertFalse(FieldInputKind.TEXT.isSecret)
        assertFalse(FieldInputKind.OTP.isSecret)
    }
}
