package io.github.xxparthparekhxx.composekeyboard.data

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FieldInputKindTest {

    @Test
    fun from_coversEveryAndroidInputClass() {
        assertEquals(FieldInputKind.TEXT, FieldInputKind.from(InputType.TYPE_CLASS_TEXT))
        assertEquals(
            FieldInputKind.EMAIL,
            FieldInputKind.from(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        )
        assertEquals(
            FieldInputKind.EMAIL,
            FieldInputKind.from(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)
        )
        assertEquals(
            FieldInputKind.URI,
            FieldInputKind.from(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        )
        assertEquals(
            FieldInputKind.PASSWORD,
            FieldInputKind.from(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        )
        assertEquals(
            FieldInputKind.PASSWORD,
            FieldInputKind.from(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        )
        assertEquals(
            FieldInputKind.PASSWORD,
            FieldInputKind.from(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
        )
        assertEquals(FieldInputKind.TERMINAL, FieldInputKind.from(InputType.TYPE_NULL))
        // Termux "enforce char based input": variation bits, no class.
        assertEquals(
            FieldInputKind.TERMINAL,
            FieldInputKind.from(InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        )
        assertEquals(FieldInputKind.NUMBER, FieldInputKind.from(InputType.TYPE_CLASS_NUMBER))
        assertEquals(
            FieldInputKind.NUMBER,
            FieldInputKind.from(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED)
        )
        assertEquals(
            FieldInputKind.DECIMAL,
            FieldInputKind.from(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        )
        assertEquals(
            FieldInputKind.NUMBER_PASSWORD,
            FieldInputKind.from(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        )
        assertEquals(FieldInputKind.PHONE, FieldInputKind.from(InputType.TYPE_CLASS_PHONE))
        assertEquals(FieldInputKind.DATETIME, FieldInputKind.from(InputType.TYPE_CLASS_DATETIME))
        assertEquals(
            FieldInputKind.DATETIME,
            FieldInputKind.from(InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME)
        )
    }

    @Test
    fun numpadKinds_openAsNumpad_textKindsDoNot() {
        assertTrue(FieldInputKind.PHONE.opensAsNumpad)
        assertTrue(FieldInputKind.NUMBER.opensAsNumpad)
        assertTrue(FieldInputKind.DECIMAL.opensAsNumpad)
        assertTrue(FieldInputKind.NUMBER_PASSWORD.opensAsNumpad)
        assertTrue(FieldInputKind.DATETIME.opensAsNumpad)
        assertFalse(FieldInputKind.TEXT.opensAsNumpad)
        assertFalse(FieldInputKind.EMAIL.opensAsNumpad)
        assertFalse(FieldInputKind.PASSWORD.opensAsNumpad)
    }

    @Test
    fun passwordAndPin_hideSuggestionsAndSwipe() {
        assertFalse(FieldInputKind.PASSWORD.allowsSuggestions)
        assertFalse(FieldInputKind.PASSWORD.allowsSwipe)
        assertFalse(FieldInputKind.NUMBER_PASSWORD.allowsSuggestions)
        assertFalse(FieldInputKind.NUMBER_PASSWORD.allowsSwipe)
        assertTrue(FieldInputKind.TEXT.allowsSuggestions)
        assertTrue(FieldInputKind.TEXT.allowsSwipe)
        assertTrue(FieldInputKind.EMAIL.allowsSuggestions)
        assertFalse(FieldInputKind.EMAIL.allowsSwipe)
        assertFalse(FieldInputKind.TERMINAL.opensAsNumpad)
        assertFalse(FieldInputKind.TERMINAL.allowsSuggestions)
        assertFalse(FieldInputKind.TERMINAL.allowsSwipe)
        assertTrue(FieldInputKind.URI.allowsSuggestions)
        assertFalse(FieldInputKind.URI.allowsSwipe)
        assertFalse(FieldInputKind.PHONE.allowsSuggestions)
        assertFalse(FieldInputKind.DATETIME.allowsSwipe)
    }

    @Test
    fun otpNumberField_opensAsNumpad() {
        val otp = FieldInputKind.from(InputType.TYPE_CLASS_NUMBER, isOtp = true)
        assertEquals(FieldInputKind.OTP, otp)
        assertTrue(otp.opensAsNumpad)
        assertFalse(otp.allowsSuggestions)
        assertFalse(otp.allowsSwipe)
    }

    @Test
    fun otpPhoneField_staysPhone() {
        // A10: hint text alone must not turn a phone class field into OTP; only
        // TYPE_CLASS_NUMBER fields (or text fields with real OTP signals) may.
        val kind = FieldInputKind.from(InputType.TYPE_CLASS_PHONE, isOtp = true)
        assertEquals(FieldInputKind.PHONE, kind)
        assertNotSame(FieldInputKind.OTP, kind)
        assertTrue(kind.opensAsNumpad)
        assertFalse(kind.allowsSuggestions)
        assertFalse(kind.allowsSwipe)
    }

    @Test
    fun otpNumberPasswordField_staysNumberPassword() {
        // T8: a PIN field whose hint says "code" is still secret. The OTP
        // override must not take the password variation away, or the field
        // loses its hidden text and gets a key preview for every digit.
        val kind = FieldInputKind.from(
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
            isOtp = true
        )
        assertEquals(FieldInputKind.NUMBER_PASSWORD, kind)
        assertFalse(kind.allowsSuggestions)
    }

    @Test
    fun noSuggestionsFlag_hidesWordCompletions() {
        val flagged = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        assertFalse(FieldInputKind.allowsWordSuggestions(flagged, FieldInputKind.TEXT))
        assertTrue(FieldInputKind.allowsWordSuggestions(InputType.TYPE_CLASS_TEXT, FieldInputKind.TEXT))
        assertFalse(FieldInputKind.allowsWordSuggestions(InputType.TYPE_CLASS_TEXT, FieldInputKind.PASSWORD))
    }

    @Test
    fun isRawKeyEditor_matchesTerminalsOnly() {
        // Termux default mode.
        assertTrue(FieldInputKind.isRawKeyEditor(InputType.TYPE_NULL))
        // Termux "enforce char based input": variation bits with no class.
        assertTrue(
            FieldInputKind.isRawKeyEditor(
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            )
        )
        assertFalse(FieldInputKind.isRawKeyEditor(InputType.TYPE_CLASS_TEXT))
        assertFalse(
            FieldInputKind.isRawKeyEditor(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        )
        assertFalse(FieldInputKind.isRawKeyEditor(InputType.TYPE_CLASS_NUMBER))
        assertFalse(FieldInputKind.isRawKeyEditor(InputType.TYPE_CLASS_PHONE))
    }

    @Test
    fun allowsLearning_isFalseForSecretsTerminalsAndAddresses() {
        val text = InputType.TYPE_CLASS_TEXT
        val number = InputType.TYPE_CLASS_NUMBER
        listOf(
            text or InputType.TYPE_TEXT_VARIATION_PASSWORD,
            text or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            text or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            number or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
            // T9: an address or URL is not vocabulary for other apps.
            text or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            text or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            text or InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_NULL
        ).forEach { type ->
            assertFalse("type=$type", FieldInputKind.from(type).allowsLearning)
        }
        listOf(
            text,
            number,
            InputType.TYPE_CLASS_PHONE
        ).forEach { type ->
            assertTrue("type=$type", FieldInputKind.from(type).allowsLearning)
        }
    }
}
