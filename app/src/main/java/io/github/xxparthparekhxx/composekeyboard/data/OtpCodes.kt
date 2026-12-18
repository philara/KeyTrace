package io.github.xxparthparekhxx.composekeyboard.data

import android.text.InputType
import android.view.inputmethod.EditorInfo

/**
 * SMS / email one-time-passcode detection, matching what Gboard surfaces as
 * an OTP chip above the keys.
 *
 * The IME never reads SMS itself. Codes arrive through:
 *  - Autofill inline suggestions (`smsOTPCode` / `oneTimeCode` hints)
 *  - the clipboard, when the user (or the SMS app) copied a short numeric code
 */
object OtpCodes {

    /** Autofill hint strings used by Android, Web, and androidx.autofill. */
    private val OTP_HINTS = setOf(
        "smsOTPCode",
        "emailOTPCode",
        "2faAppOTPCode",
        "oneTimeCode",
        "sms_otp",
        "otpCode",
        "otp",
        "2fa"
    )

    /**
     * Words that mark a field hint or a copied snippet as an OTP prompt.
     * `code` alone is deliberately included: a copied SMS body is only offered
     * as a code when it says so ("Your code is 123456"), which is what keeps
     * plain phone numbers and IDs out of the chip.
     */
    private val HINT_TEXT = Regex(
        """\b(otp|2fa|2-fa|one[-\s]?time|verif(?:y|ication)|security code|auth(?:entication)? code|code)\b""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Phrases that only a one-time-code message uses. Stricter than
     * [HINT_TEXT]: a bare "code" also appears in "zip code 94110" or "error
     * code 4031", which must still reach clipboard history, and a bare "one
     * time", "OTP" or "2FA" also appears in ordinary notes ("we only met one
     * time", "Fix OTP autofill crash"). So a phrase alone never excludes a
     * clip: [isOtpClip] also needs a code group tied to it.
     */
    private const val OTP_PHRASE =
        """\b(?:otp|2fa code|one[-\s]?time[-\s]?(?:pass ?code|code|password|pin)|pass ?code|""" +
            """verification code|security code|auth(?:entication)? code|""" +
            """(?:log[-\s]?in|sign[-\s]?in) code|login pin|security pin|confirmation code|reset code)\b"""

    private val STRONG_OTP_TEXT = Regex(OTP_PHRASE, RegexOption.IGNORE_CASE)

    /** "Don't share this code"-style warnings. They only confirm a bare "code" next to a code group. */
    private val DO_NOT_SHARE = Regex(
        """\b(?:do not share|don[’']?t share|never share|do not give|don[’']?t give|never give)\b""",
        RegexOption.IGNORE_CASE
    )

    /** Bounds the scan; the tie between phrase and code, not the length, keeps ordinary text out. */
    private const val MAX_OTP_CLIP_CHARS = 480

    /**
     * A code as messages write it: 4–8 digits, or two groups of three ("482-913",
     * "482 913"). Not part of a longer number, a word ("SAVE2024", "1257L"), a
     * phone number ("415-555-0123", "555 1234") or an amount ("2500.00").
     * "G-482913" still counts: only a digit before the separator rules it out.
     */
    private const val CODE_GROUP =
        """(?<![\p{L}\d])(?<!\d[- ])(?<!\d[.,])(?:\d{3}[- ]\d{3}|\d{4,8})(?![\p{L}\d])(?![- ]\d)(?![.,]\d)"""

    private val BARE_CLIP_CODE = Regex("""^(?:\d{4,8}|\d{3}[- ]\d{3})$""")
    private val ANY_CODE_GROUP = Regex(CODE_GROUP)

    /** A word between "your" and "code"; a dot only inside a word ("Acme.com"), never ending a sentence. */
    private const val YOUR_CODE_WORD = """[^\s\d.!?,;:]+(?:\.[^\s\d.!?,;:]+)*"""

    /** "your code", "your Uber code", "your WhatsApp Business code": up to three words in between. */
    private val YOUR_CODE = Regex(
        """\byour((?:\s+$YOUR_CODE_WORD){0,3}?)\s+code\b""",
        RegexOption.IGNORE_CASE
    )

    private val BARE_CODE = Regex("""\bcode\b""", RegexOption.IGNORE_CASE)

    /** A phrase, then later "is 482913" or ": 482913" (bank texts put amounts and card digits between). */
    private val PHRASE_LATER_IS_GROUP = Regex(
        """$OTP_PHRASE[\s\S]*?(?:\bis\b\s*:?|:)\s*$CODE_GROUP""",
        RegexOption.IGNORE_CASE
    )

    /** "Use 482913 to verify", "Enter 482913 as your PIN". */
    private val USE_GROUP_TO = Regex(
        """\b(?:use|enter)\s+$CODE_GROUP\s+(?:to|as|for)\b""",
        RegexOption.IGNORE_CASE
    )

    /** "Use code 482913 to sign in": only with a sign-in or verify verb, so promo codes stay. */
    private val USE_CODE_GROUP_TO_SIGN_IN = Regex(
        """\b(?:use|enter)\s+(?:the\s+)?code\s+$CODE_GROUP\s+to\s+(?:(?:sign|log)[-\s]?in|verify|confirm)\b""",
        RegexOption.IGNORE_CASE
    )

    /**
     * What may sit between a phrase and the code after it for the two to be
     * tied: "is", a colon or dash, or "for <up to three words> is" ("code: 5824",
     * "code is 4821", "code for Notion is 482913"). Anything else, such as
     * "code review is due 2026" or "OTP crash, ticket 4821", is not a tie.
     */
    private val TIE_AFTER_PHRASE = Regex(
        """\s*(?:(?:for|to)\s+[^\s\d]+(?:\s+[^\s\d]+){0,2}\s+)?(?:is\b)?\s*[:=\-–]?\s*""",
        RegexOption.IGNORE_CASE
    )

    /**
     * What may sit between a code and the phrase after it: a dash or colon, or
     * "is/as your <up to three words>" ("482913 is your Google verification
     * code", "482913 - your WhatsApp Business code").
     */
    private val TIE_BEFORE_PHRASE = Regex(
        """\s*(?:[-–:]|(?:is|as)(?:\s+your(?:\s+[^\s\d]+){0,3})?)?\s*""",
        RegexOption.IGNORE_CASE
    )

    private val TRAILING_WORD = Regex("""([\p{L}\d]+)\W*$""")
    private val WHITESPACE = Regex("""\s+""")

    /**
     * Words that, before "code", name a code that is not a one-time code:
     * addresses (zip, postal, the Indian postal "PIN code"), phone prefixes,
     * shopping and bookings, error or status codes, and catalogue or record
     * codes. Keep them here only.
     */
    private val NON_OTP_CODE_QUALIFIERS = setOf(
        "zip", "postal", "post", "area", "country", "dial",
        "promo", "promotional", "discount", "coupon", "voucher", "gift",
        "booking", "reference", "ref", "tracking",
        "error", "status", "pin",
        "product", "item", "order", "source",
        "employee", "course", "tax", "hs", "section", "shipment"
    )

    private val STANDALONE_CODE = Regex("""^\d{4,8}$""")
    private val EMBEDDED_CODE = Regex("""(?<!\d)(\d{4,8})(?!\d)""")

    fun matchesField(
        inputType: Int,
        autofillHints: Array<String>?,
        hintText: CharSequence?,
        variationExtra: CharSequence? = null
    ): Boolean {
        if (autofillHints != null) {
            for (hint in autofillHints) {
                val key = hint.trim()
                if (key.isNotEmpty() && (key in OTP_HINTS || key.contains("otp", ignoreCase = true) ||
                        key.contains("oneTimeCode", ignoreCase = true))
                ) {
                    return true
                }
            }
        }
        val combined = buildString {
            if (!hintText.isNullOrBlank()) append(hintText).append(' ')
            if (!variationExtra.isNullOrBlank()) append(variationExtra)
        }
        if (combined.isNotEmpty() && HINT_TEXT.containsMatchIn(combined)) return true

        // Number fields that also ask for no suggestions are very often PIN/OTP
        // entry. Password-number (PIN) is handled separately by FieldInputKind.
        val klass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        if (klass == InputType.TYPE_CLASS_NUMBER &&
            variation != InputType.TYPE_NUMBER_VARIATION_PASSWORD &&
            inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0
        ) {
            return true
        }
        return false
    }

    fun isOtpField(info: EditorInfo): Boolean =
        matchesField(
            inputType = info.inputType,
            // EditorInfo.autofillHints does not exist on the platform, so the
            // reflection that used to read it is gone: autofill hints are no
            // longer a signal here. matchesField's other signals (hint text,
            // and number-with-no-suggestions) are kept.
            autofillHints = null,
            hintText = info.hintText,
            variationExtra = info.privateImeOptions
        )

    /** True when [text] itself is a 4–8 digit code, not a longer message. */
    fun isBareOtpCode(text: String): Boolean = STANDALONE_CODE.matches(text.trim())

    /**
     * Pulls a one-time code from clipboard text. Bare 4–8 digit strings win;
     * a longer snippet (an SMS body) is accepted only when it contains exactly
     * one such group *and* reads like a code prompt, so a copied phone number
     * or ID is not treated as an OTP.
     */
    fun fromClipboardText(text: String?): String? {
        val trimmed = text?.trim() ?: return null
        if (trimmed.isEmpty() || trimmed.length > 160) return null
        if (STANDALONE_CODE.matches(trimmed)) return trimmed
        if (!HINT_TEXT.containsMatchIn(trimmed)) return null
        val matches = EMBEDDED_CODE.findAll(trimmed).map { it.groupValues[1] }.toList()
        return matches.singleOrNull()
    }

    /**
     * True when a clip should be kept out of clipboard history as a one-time
     * code. Stricter than [fromClipboardText], which only runs in a field
     * already known to want a code. Precision over recall: dropping an
     * ordinary clip is worse than keeping a code in local history for an
     * hour, so a code group must be tied to a one-time-code phrase:
     *  1. the whole clip is a code ("482913", "482-913", "482 913");
     *  2. a phrase ([STRONG_OTP_TEXT], or "your … code" not named by a
     *     [NON_OTP_CODE_QUALIFIERS] word) and a code group joined only by
     *     connecting words ("is", ":", "for Notion is", "is your Google");
     *  3. a phrase, then later "is <code>" or ": <code>" (bank OTPs);
     *  4. a bare "code" next to a code group, and a "don't share" warning
     *     anywhere ("Telegram code: 51234. Do not give this code to anyone");
     *  5. "use/enter <code> to/as/for", or "use code <code> to sign in/verify".
     */
    fun isOtpClip(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_OTP_CLIP_CHARS) return false
        if (BARE_CLIP_CODE.matches(trimmed)) return true
        val groups = ANY_CODE_GROUP.findAll(trimmed).map { it.range }.toList()
        if (groups.isEmpty()) return false
        val phrases = STRONG_OTP_TEXT.findAll(trimmed).map { it.range }.toList() +
            YOUR_CODE.findAll(trimmed)
                .filterNot { match -> match.groupValues[1].trim().split(WHITESPACE).any(::isNonOtpQualifier) }
                .map { it.range }
        if (anyTied(trimmed, phrases, groups)) return true
        if (PHRASE_LATER_IS_GROUP.containsMatchIn(trimmed)) return true
        if (DO_NOT_SHARE.containsMatchIn(trimmed)) {
            val codes = BARE_CODE.findAll(trimmed)
                .filterNot { match -> isQualifiedCode(trimmed, match.range.first) }
                .map { it.range }
                .toList()
            if (anyTied(trimmed, codes, groups)) return true
        }
        return USE_GROUP_TO.containsMatchIn(trimmed) || USE_CODE_GROUP_TO_SIGN_IN.containsMatchIn(trimmed)
    }

    /**
     * True when some phrase and some code group are joined only by connecting
     * words ([TIE_AFTER_PHRASE], [TIE_BEFORE_PHRASE]), not merely nearby.
     */
    private fun anyTied(text: String, phrases: List<IntRange>, groups: List<IntRange>): Boolean =
        phrases.any { phrase ->
            groups.any { group ->
                when {
                    group.first > phrase.last ->
                        TIE_AFTER_PHRASE.matches(text.substring(phrase.last + 1, group.first))
                    phrase.first > group.last ->
                        TIE_BEFORE_PHRASE.matches(text.substring(group.last + 1, phrase.first))
                    else -> false
                }
            }
        }

    /** True when the word right before the "code" at [codeAt] is a [NON_OTP_CODE_QUALIFIERS] word. */
    private fun isQualifiedCode(text: String, codeAt: Int): Boolean {
        val word = TRAILING_WORD.find(text.substring(0, codeAt))?.groupValues?.get(1) ?: return false
        return isNonOtpQualifier(word)
    }

    private fun isNonOtpQualifier(word: String): Boolean = word.lowercase() in NON_OTP_CODE_QUALIFIERS
}
