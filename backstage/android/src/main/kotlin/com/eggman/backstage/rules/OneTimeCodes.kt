package com.eggman.backstage.rules

import java.text.Normalizer

/** Makes other people's text safe to quote: no invisible characters, no line breaks other than "\n". */
internal object UntrustedText {
    fun clean(text: String): String = buildString {
        // Compatibility forms (full-width, circled and styled digits or letters) become the plain characters they show.
        Normalizer.normalize(text, Normalizer.Form.NFKC).codePoints().forEach { c ->
            when (Character.getType(c).toByte()) {
                Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> append('\n')
                // Zero-width, direction and tag characters hide text from the user or split a code.
                Character.FORMAT, Character.ENCLOSING_MARK, Character.PRIVATE_USE, Character.SURROGATE -> Unit
                Character.CONTROL -> if (c == '\n'.code || c == '\t'.code) appendCodePoint(c) else append(' ')
                else -> if (c !in 0xFE00..0xFE0F) appendCodePoint(c)
            }
        }
    }
}

/**
 * Masks one-time codes. Text that talks about a code or a sign-in loses every digit group and every token that mixes
 * letters and digits; other text only loses digit groups that look like a code (not years or amounts).
 */
object OneTimeCodes {
    private const val REDACTED = "[code masked]"
    private const val START = "(?<![\\p{L}\\p{Nd}])"
    private const val END = "(?![\\p{L}\\p{Nd}])"

    private val codeTalk = Regex(
        START + "(?:otp|2fa|mfa|pin|tan|mtan|one[- ]?time|pass-?(?:code|word|phrase)|log-?in|sign(?:ing)?[- ]?in|log(?:ging)? in|" +
            "einmal\\p{L}*|anmeld\\p{L}*|passwor[dt]|kennwort|clave|contrase[ñn]a|mot de passe|senha|parola|şifre|пароль)" + END +
            "|code|verif|v[ée]rif|authenti|bestätigung|sicherheits|c[óo]digo|codice|код(?!\\p{L})|인증|비밀번호|رمز|doğrulama|" +
            "認証|認證|認証|確認|検証|暗証|コード|パスワード|验证|驗證|校验|校驗|密码|密碼|動態碼",
        RegexOption.IGNORE_CASE,
    )
    private const val LABEL = "(?:otp|pin|tan|passcode|password|code|passwort|kennwort|コード|番号|码|碼)"
    /** A code made of letters only is recognisable by its label alone. */
    private val labelledLetters = Regex("($LABEL)(\\s*(?:is|ist|es|est|:|：|=|–|-)\\s*)(\\p{L}{4,12}(?:-\\p{L}{2,8})*)$END", RegexOption.IGNORE_CASE)
    private val labelledCapitals = Regex("((?i:$LABEL)\\s+)(\\p{Lu}{4,12}(?:-\\p{Lu}{2,8})*)$END")
    private val singles = Regex("$START[\\p{L}\\p{Nd}](?:[ .,_*·–-]{1,3}[\\p{L}\\p{Nd}]){3,15}$END")
    private val tokens = Regex("[\\p{L}\\p{Nd}]+(?:[-_][\\p{L}\\p{Nd}]+)*")
    private val digitGroups = Regex("(?<!\\p{Nd})\\p{Nd}+(?:[\\s.,/_*·–-]{1,3}\\p{Nd}+)*(?!\\p{Nd})")

    private val year = Regex("(?:19|20)\\p{Nd}{2}")
    private val plainDigits = Regex("(?<![\\p{Nd}]|\\p{Nd}[.,/:-])\\p{Nd}{4,10}(?!\\p{Nd}|[.,/:-]\\p{Nd})")
    private val splitDigits = Regex("(?<!\\p{Nd}|\\p{Nd}[ .,/:-])(?:\\p{Nd}{3}[ -]\\p{Nd}{3}|\\p{Nd}(?:[ -]\\p{Nd}){3,9})(?!\\p{Nd}|[ .,/:-]\\p{Nd})")
    private val amountAfter = Regex("^\\s?(?:\\p{Sc}|円|元|(?:eur|usd|gbp|jpy|chf|euros?|dollars?|yen)$END)", RegexOption.IGNORE_CASE)
    private val amountBefore = Regex("(?:\\p{Sc}|$START(?:eur|usd|gbp|jpy|chf))\\s?$", RegexOption.IGNORE_CASE)

    /** [context] is all the text [text] belongs to: a title that announces a code covers a body that only holds it. */
    fun mask(text: String, context: String = text): String =
        if (codeTalk.containsMatchIn(context)) maskAnnounced(text) else maskLikely(text)

    /** [mask] for text as an app shows it, with invisible characters removed first. */
    fun maskShown(text: String): String = mask(UntrustedText.clean(text))

    private fun maskAnnounced(text: String): String {
        var out = labelledLetters.replace(text) { it.groupValues[1] + it.groupValues[2] + REDACTED }
        out = labelledCapitals.replace(out) { it.groupValues[1] + REDACTED }
        out = singles.replace(out) { if (it.value.any(Char::isDigit)) REDACTED else it.value }
        out = tokens.replace(out) { m -> if (m.value.any(Char::isDigit) && m.value.any(Char::isLetter) && m.value.count(Char::isLetterOrDigit) >= 4) REDACTED else m.value }
        return digitGroups.replace(out) { if (it.value.count(Char::isDigit) >= 4) REDACTED else it.value }
    }

    private fun maskLikely(text: String): String {
        val split = splitDigits.replace(text, REDACTED)
        return plainDigits.replace(split) { m ->
            val amount = amountAfter.containsMatchIn(split.drop(m.range.last + 1).take(12)) ||
                amountBefore.containsMatchIn(split.take(m.range.first).takeLast(8))
            if (amount || year.matches(m.value)) m.value else REDACTED
        }
    }
}
