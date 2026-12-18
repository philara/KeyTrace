package io.github.xxparthparekhxx.composekeyboard.data

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OtpCodesTest {

    @Test
    fun isOtpField_smsHint() {
        assertTrue(
            OtpCodes.matchesField(
                inputType = InputType.TYPE_CLASS_NUMBER,
                autofillHints = arrayOf("smsOTPCode"),
                hintText = null
            )
        )
        assertTrue(
            OtpCodes.matchesField(
                inputType = InputType.TYPE_CLASS_TEXT,
                autofillHints = arrayOf("oneTimeCode"),
                hintText = null
            )
        )
    }

    @Test
    fun isOtpField_hintText() {
        assertTrue(
            OtpCodes.matchesField(
                inputType = InputType.TYPE_CLASS_TEXT,
                autofillHints = null,
                hintText = "Enter verification code"
            )
        )
        assertFalse(
            OtpCodes.matchesField(
                inputType = InputType.TYPE_CLASS_TEXT,
                autofillHints = null,
                hintText = "Email address"
            )
        )
    }

    @Test
    fun isOtpField_realEditorInfo() {
        // A11: the reflection on EditorInfo.autofillHints is gone, so isOtpField
        // relies on hint text and the number-with-no-suggestions signal.
        assertTrue(
            OtpCodes.isOtpField(
                EditorInfo().apply {
                    inputType = InputType.TYPE_CLASS_TEXT
                    hintText = "Enter verification code"
                }
            )
        )
        assertFalse(
            OtpCodes.isOtpField(
                EditorInfo().apply {
                    inputType = InputType.TYPE_CLASS_TEXT
                    hintText = "Email address"
                }
            )
        )
        // A phone field whose hint mentions "code" still matches the hint, but
        // FieldInputKind keeps it as PHONE (it never becomes OTP from hint alone).
        assertTrue(
            OtpCodes.isOtpField(
                EditorInfo().apply {
                    inputType = InputType.TYPE_CLASS_PHONE
                    hintText = "Country code"
                }
            )
        )
    }

    @Test
    fun fromClipboardText_bareDigits() {
        assertEquals("123456", OtpCodes.fromClipboardText("123456"))
        assertEquals("0000", OtpCodes.fromClipboardText("  0000  "))
        assertNull(OtpCodes.fromClipboardText("123"))
        assertNull(OtpCodes.fromClipboardText("123456789"))
    }

    @Test
    fun fromClipboardText_embeddedInSms() {
        assertEquals("847291", OtpCodes.fromClipboardText("Your code is 847291. Do not share it."))
        assertNull(OtpCodes.fromClipboardText("Call 5551234 or 5559876"))
        assertNull(OtpCodes.fromClipboardText(null))
        assertNull(OtpCodes.fromClipboardText(""))
    }

    @Test
    fun fromClipboardText_embeddedCodeNeedsOtpLanguage() {
        assertNull(OtpCodes.fromClipboardText("Call 555-1234567 now"))
        assertEquals("482913", OtpCodes.fromClipboardText("Please enter the code 482913 to verify."))
        assertEquals("987654", OtpCodes.fromClipboardText("Your security code is 987654."))
    }

    @Test
    fun isBareOtpCode() {
        assertTrue(OtpCodes.isBareOtpCode("847291"))
        assertFalse(OtpCodes.isBareOtpCode("Your code is 847291"))
        assertFalse(OtpCodes.isBareOtpCode("12ab56"))
    }

    @Test
    fun isOtpClip_excludesBareCodesAndStrongOtpMessages() {
        assertTrue(OtpCodes.isOtpClip("123456"))
        assertTrue(OtpCodes.isOtpClip("Your verification code is 482913"))
        assertTrue(OtpCodes.isOtpClip("482913 is your Google verification code"))
        assertTrue(OtpCodes.isOtpClip("G-482913 is your Google verification code."))
        assertTrue(OtpCodes.isOtpClip("Use 7731 as your one-time passcode for Acme."))
        assertTrue(OtpCodes.isOtpClip("Your code is 4821"))
        assertTrue(OtpCodes.isOtpClip("Your Uber code is 4821. Never share this code."))
        assertTrue(OtpCodes.isOtpClip("482-913"))
        assertTrue(OtpCodes.isOtpClip("482 913"))
        assertTrue(OtpCodes.isOtpClip(LONG_OTP_SMS))
    }

    @Test
    fun isOtpClip_keepsOrdinaryTextThatMentionsCode() {
        assertFalse(OtpCodes.isOtpClip("Zip code 94110"))
        assertFalse(OtpCodes.isOtpClip("Error code 4031 on checkout"))
        assertFalse(OtpCodes.isOtpClip("Use promo code SAVE2024 by 2025"))
        assertFalse(OtpCodes.isOtpClip("Meet at 10, room 1234"))
        assertFalse(OtpCodes.isOtpClip("The error code is 4031"))
        assertFalse(OtpCodes.isOtpClip("The zip code is 94110"))
        assertFalse(OtpCodes.isOtpClip("123"))
        assertFalse(OtpCodes.isOtpClip("   "))
    }

    @Test
    fun isOtpClip_excludesRealWorldOtpShapes() {
        // R2R-2: "code:" without "is", hyphenated codes, a dotted brand name,
        // and transaction OTPs that also carry amounts and card digits.
        val otps = listOf(
            "Your Uber code: 5824. Never share this code.",
            "Telegram code: 51234. Do not give this code to anyone",
            "Your WhatsApp code: 482-913",
            "482-913",
            "482 913",
            "482913 is your OTP for txn of INR 2500.00 on card ending 4417",
            "OTP for transaction of Rs. 1,499.00 on your SBI card XX1234 is 482913",
            "Your Acme.com code is 4821",
            "Use code 482913 to sign in to your account.",
            "Your verification code is 482913, ref 55512",
            "4821 is your Acme.com code",
            "Your login code: 482913"
        )
        for (text in otps) assertTrue(text, OtpCodes.isOtpClip(text))
    }

    @Test
    fun isOtpClip_excludesSpacedVerbFirstAndPinCodes() {
        // R3R-3: the spaced "482 913" form inside a message, verb-first
        // messages, PIN phrasings and "your … code" after the code.
        val otps = listOf(
            "Your verification code is 482 913",
            "Your code: 482 913",
            "Hi Alex, your security code is 482 913.",
            "Use 482913 to verify your account",
            "Enter 482913 to verify your Apple ID. Apple will never ask you to share this.",
            "Your login PIN is 482913",
            "Your code for Notion is 482913",
            "482913 - your WhatsApp Business code",
            "Use 482913 as your password reset code"
        )
        for (text in otps) assertTrue(text, OtpCodes.isOtpClip(text))
    }

    @Test
    fun isOtpClip_keepsOrdinaryClipsThatLookLikeCodes() {
        // R2R-3: "one time" in plain English, and codes that are not one-time
        // codes (address, commerce, errors), must still reach history.
        val ordinary = listOf(
            "We only met one time, back in 2019.",
            "One-time payment of \$1200 due Friday",
            "Your zip code is 94110",
            "Your postal code is 560001",
            "Here is your promo code SAVE10, valid until 2026",
            "Your booking code is 7782, table for 4 at 8pm",
            "Zip code 94110",
            "Error code 4031 on checkout",
            "The error code is 4031",
            "Use promo code SAVE2024 by 2025",
            "Meet at 10, room 1234",
            "Call me at 555-1234",
            "Your PIN code is 400001",
            "7782 is your booking code"
        )
        for (text in ordinary) assertFalse(text, OtpCodes.isOtpClip(text))
    }

    @Test
    fun isOtpClip_keepsNotesWhereAPhraseAndANumberAreUnrelated() {
        // R3R-1: "don't share", "OTP", "2FA", "passcode" or "security code"
        // somewhere in a note, and a year, time, address or phone number
        // somewhere else, is not a one-time code.
        val ordinary = listOf(
            "Please don't share my number with anyone: 415-555-0123",
            "Don't share this doc outside the team. Q3 2026 roadmap attached.",
            "Never share your seed phrase. Wallet created on 12/10/2026.",
            "Do not share. Board meeting at 1400 in room 2201.",
            "Don't share my address: 42 Elm St, Springfield 62704",
            "Do not share this link: https://meet.google.com/abc-defg-hij, call at 1530",
            "Fix OTP autofill crash, ticket 4821",
            "Enable 2FA on the AWS account before 2026-01-01",
            "The security code on the back of the card is 3 digits; my card expires 2028",
            "Passcode reminder: building opens 0800",
            "Call 555 1234 now"
        )
        for (text in ordinary) assertFalse(text, OtpCodes.isOtpClip(text))
    }

    @Test
    fun isOtpClip_keepsOtherKindsOfCodeNextToANumber() {
        // R3R-2: a bare "code" next to a number is not enough; it needs a
        // one-time-code phrase, "your … code", or a "don't share" warning.
        // "Code: 7731" is kept too: it cannot be told apart from
        // "Lines of code: 12000" without a phrase.
        val ordinary = listOf(
            "Lines of code: 12000",
            "Code 4821 means paper jam",
            "Course code 4821 is full",
            "HS code 8471 applies to computers",
            "The ICD-10 code is 4821 for this",
            "See section code 4821 in the tax manual",
            "Shipment code 4821 arrived",
            "My employee code is 4821",
            "Your employee code is 4821. Don't share it.",
            "Tax code 1257L for 2026",
            "Write code 2024 style",
            // A phrase near a number is not a tie: only connecting words are.
            "Your code review is due 2026",
            "Fix OTP crash, ticket 4821",
            "Your verification code expired in 2025",
            "Code: 7731"
        )
        for (text in ordinary) assertFalse(text, OtpCodes.isOtpClip(text))
    }

    private companion object {
        /** A real-shaped OTP SMS a little over one 160-character segment. */
        val LONG_OTP_SMS: String =
            "Acme Bank: 482913 is your one-time passcode to approve the payment to " +
                "Example Store from your card ending in x. It expires in 10 minutes. " +
                "Never share it with anyone, including Acme staff."
    }
}
