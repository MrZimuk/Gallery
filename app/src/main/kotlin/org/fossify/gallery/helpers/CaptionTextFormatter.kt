package org.fossify.gallery.helpers

/**
 * Inserts invisible Unicode Word Joiners (`U+2060`) between non-whitespace text and
 * adjacent symbol/emoji clusters (`Character.OTHER_SYMBOL` plus tilde/wave-dash variants,
 * e.g. `❤️`, `♪`, `☆`, `~`, `〜`, `～`) so Android's ICU line breaker treats attached
 * symbols as part of the word instead of wrapping them onto the next line. Display-only;
 * never written back to media files.
 */
@Suppress("MagicNumber")
internal object CaptionTextFormatter {
    private const val WORD_JOINER = '\u2060'
    private const val CODE_WORD_JOINER = 0x2060
    private const val CODE_ZWJ = 0x200D
    private const val CODE_ZWSP = 0x200B
    private const val CODE_SOFT_HYPHEN = 0x00AD
    private const val CODE_BOM = 0xFEFF
    private const val CODE_VS15 = 0xFE0E
    private const val CODE_VS16 = 0xFE0F
    private const val VS_SUPPLEMENT_START = 0xE0100
    private const val VS_SUPPLEMENT_END = 0xE01EF
    private const val SKIN_TONE_START = 0x1F3FB
    private const val SKIN_TONE_END = 0x1F3FF
    private const val REGIONAL_INDICATOR_START = 0x1F1E6
    private const val REGIONAL_INDICATOR_END = 0x1F1FF
    private const val TAG_CHAR_START = 0xE0020
    private const val TAG_CHAR_END = 0xE007F
    private val EXTRA_JOIN_SYMBOLS = intArrayOf(0x007E, 0x223C, 0x301C, 0xFF5E)

    private class JoinState {
        var prevCp: Int = -1
        var prevInSymbolCluster: Boolean = false
        var regionalIndicatorCount: Int = 0

        fun shouldInsertJoinerBefore(cp: Int): Boolean {
            if (prevCp == -1 || isClusterExtender(cp)) return false
            if (prevCp == CODE_ZWJ || cp == CODE_ZWJ) return false
            return when {
                isRegionalIndicator(cp) -> regionalIndicatorCount % 2 == 0 && !isNoJoinNeighbor(prevCp)
                isJoinableSymbol(cp) -> !isNoJoinNeighbor(prevCp)
                isNoJoinNeighbor(cp) -> false
                else -> prevInSymbolCluster
            }
        }

        fun advance(cp: Int) {
            when {
                cp == CODE_ZWJ -> regionalIndicatorCount = 0
                prevCp == CODE_ZWJ -> {
                    if (isJoinableSymbol(cp)) prevInSymbolCluster = true
                    regionalIndicatorCount = 0
                }
                isClusterExtender(cp) -> Unit
                isRegionalIndicator(cp) -> {
                    regionalIndicatorCount++
                    prevInSymbolCluster = true
                }
                isJoinableSymbol(cp) -> {
                    regionalIndicatorCount = 0
                    prevInSymbolCluster = true
                }
                else -> {
                    regionalIndicatorCount = 0
                    prevInSymbolCluster = false
                }
            }
            prevCp = cp
        }
    }

    fun joinSymbolsToWords(text: String): String {
        if (text.length < 2 || !containsJoinableSymbol(text)) return text

        val out = StringBuilder(text.length + 8)
        val state = JoinState()
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (state.shouldInsertJoinerBefore(cp)) {
                out.append(WORD_JOINER)
            }
            out.appendCodePoint(cp)
            state.advance(cp)
            i += Character.charCount(cp)
        }
        return out.toString()
    }

    private fun containsJoinableSymbol(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (isJoinableSymbol(cp)) return true
            i += Character.charCount(cp)
        }
        return false
    }

    private fun isJoinableSymbol(cp: Int): Boolean =
        Character.getType(cp) == Character.OTHER_SYMBOL.toInt() || cp in EXTRA_JOIN_SYMBOLS

    private fun isRegionalIndicator(cp: Int): Boolean =
        cp in REGIONAL_INDICATOR_START..REGIONAL_INDICATOR_END

    private fun isClusterExtender(cp: Int): Boolean {
        val type = Character.getType(cp)
        val isCombining = type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt()
        val isVariationSelector = cp == CODE_VS15 || cp == CODE_VS16 || cp in VS_SUPPLEMENT_START..VS_SUPPLEMENT_END
        val isEmojiModifier = cp in SKIN_TONE_START..SKIN_TONE_END || cp in TAG_CHAR_START..TAG_CHAR_END
        return isCombining || isVariationSelector || isEmojiModifier
    }

    private fun isNoJoinNeighbor(cp: Int): Boolean {
        return Character.isWhitespace(cp) ||
            Character.isSpaceChar(cp) ||
            cp == CODE_WORD_JOINER ||
            cp == CODE_ZWSP ||
            cp == CODE_SOFT_HYPHEN ||
            cp == CODE_BOM
    }
}
