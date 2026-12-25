package org.fossify.gallery.helpers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class CaptionTextFormatterTest {

    private val wj = "\u2060"

    @Test
    fun plainTextWithoutSymbolsReturnsOriginalInstance() {
        val input = "Just regular text with punctuation! And numbers 123."
        assertSame(input, CaptionTextFormatter.joinSymbolsToWords(input))
    }

    @Test
    fun joinsTrailingHeartAndMusicNoteToWord() {
        assertEquals("hello$wj❤️", CaptionTextFormatter.joinSymbolsToWords("hello❤️"))
        assertEquals("hello$wj♪", CaptionTextFormatter.joinSymbolsToWords("hello♪"))
        assertEquals("hello!$wj♪", CaptionTextFormatter.joinSymbolsToWords("hello!♪"))
        assertEquals("ねえ$wj〜$wj❤️", CaptionTextFormatter.joinSymbolsToWords("ねえ〜❤️"))
        assertEquals("star$wj☆", CaptionTextFormatter.joinSymbolsToWords("star☆"))
    }

    @Test
    fun joinsTildeAndWaveDashVariantsToWord() {
        assertEquals("hello$wj~", CaptionTextFormatter.joinSymbolsToWords("hello~"))
        assertEquals("hello$wj~$wj~", CaptionTextFormatter.joinSymbolsToWords("hello~~"))
        assertEquals("hello$wj~$wj♪", CaptionTextFormatter.joinSymbolsToWords("hello~♪"))
        assertEquals("~${wj}hello", CaptionTextFormatter.joinSymbolsToWords("~hello"))
        assertEquals("word$wj～", CaptionTextFormatter.joinSymbolsToWords("word～"))
        assertEquals("approx$wj∼", CaptionTextFormatter.joinSymbolsToWords("approx∼"))
        assertEquals("a ~ b", CaptionTextFormatter.joinSymbolsToWords("a ~ b"))
    }

    @Test
    fun joinsLeadingSymbolToFollowingWord() {
        assertEquals("♪${wj}La la", CaptionTextFormatter.joinSymbolsToWords("♪La la"))
        assertEquals("❤️${wj}Love", CaptionTextFormatter.joinSymbolsToWords("❤️Love"))
    }

    @Test
    fun preservesSpacesAroundStandaloneSymbols() {
        assertEquals("hello ❤️ world", CaptionTextFormatter.joinSymbolsToWords("hello ❤️ world"))
        assertEquals("line1\n♪\nline2", CaptionTextFormatter.joinSymbolsToWords("line1\n♪\nline2"))
        assertEquals("全角　♪　文字", CaptionTextFormatter.joinSymbolsToWords("全角　♪　文字"))
    }

    @Test
    fun preservesZwjEmojiSkinToneAndFlagClusters() {
        val heartOnFire = "\u2764\uFE0F\u200D\uD83D\uDD25"
        assertEquals("hot$wj$heartOnFire$wj!", CaptionTextFormatter.joinSymbolsToWords("hot$heartOnFire!"))

        val thumbsUpMedium = "\uD83D\uDC4D\uD83C\uDFFD"
        assertEquals("nice$wj$thumbsUpMedium", CaptionTextFormatter.joinSymbolsToWords("nice$thumbsUpMedium"))

        val usFlag = "\uD83C\uDDFA\uD83C\uDDF8"
        assertEquals("made$wj$usFlag$wj!", CaptionTextFormatter.joinSymbolsToWords("made$usFlag!"))
    }

    @Test
    fun joinsConsecutiveSymbolsAndAvoidsDuplicateWordJoiners() {
        assertEquals("yes$wj❤️$wj❤️", CaptionTextFormatter.joinSymbolsToWords("yes❤️❤️"))
        assertEquals("song$wj♪$wj♫", CaptionTextFormatter.joinSymbolsToWords("song♪♫"))
        assertEquals("already$wj❤️", CaptionTextFormatter.joinSymbolsToWords("already$wj❤️"))
    }
}
