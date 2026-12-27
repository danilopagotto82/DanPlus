package com.nuvio.tv.ui.screens.player

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerAiSubtitleTranslatorTest {

    @Test
    fun buildBatchOrderPrioritizesCurrentPositionForwardThenRewinds() {
        val batches = PlayerAiSubtitleTranslator.buildBatchOrder(
            totalCues = 120,
            anchorIndex = 50,
            batchSize = 30
        )
        assertEquals(
            listOf(30..59, 60..89, 90..119, 0..29),
            batches
        )
    }

    @Test
    fun renderSrtPreservesTimestampsAndAppliesTranslatedText() {
        val cues = listOf(
            SubtitleSyncCue(startTimeMs = 1_500L, endTimeMs = 4_250L, text = "Hello world"),
            SubtitleSyncCue(startTimeMs = 3_661_005L, endTimeMs = 3_665_000L, text = "Line one\nLine two")
        )
        val srt = PlayerAiSubtitleTranslator.buildSrtFromCues(
            cues = cues,
            translatedTexts = listOf("Olá mundo", "Linha um\nLinha dois")
        )
        assertTrue(srt.contains("00:00:01,500 --> 00:00:04,250\nOlá mundo"))
        assertTrue(srt.contains("01:01:01,005 --> 01:01:05,000\nLinha um\nLinha dois"))
    }

    @Test
    fun cacheFileForIsDeterministicAndScopedBySourceAndLanguage() {
        val tempDir = Files.createTempDirectory("ai_sub_cache_").toFile()
        try {
            val f1 = PlayerAiSubtitleTranslator.cacheFileFor(tempDir, "addon_sub_en_01.srt", "português brasileiro")
            val f2 = PlayerAiSubtitleTranslator.cacheFileFor(tempDir, "addon_sub_en_01.srt", "português brasileiro")
            val f3 = PlayerAiSubtitleTranslator.cacheFileFor(tempDir, "addon_sub_es_02.srt", "português brasileiro")
            assertEquals(f1.absolutePath, f2.absolutePath)
            assertTrue(f1.name.startsWith("ai_ptbr_") && f1.name.endsWith(".srt"))
            assertTrue(f1.absolutePath != f3.absolutePath)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
