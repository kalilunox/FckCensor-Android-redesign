package ru.fcensor.android.lyrics

import org.junit.Assert.assertEquals
import org.junit.Test

class LyricsServiceTest {
    @Test
    fun parsesFractionalAndRepeatedTimestampsInOrder() {
        val lines = LyricsService.parse("""
            [ar:FACE]
            [00:01.2]Первая строка
            [00:02.34][00:03.4]Повтор
        """.trimIndent())

        assertEquals(
            listOf(
                LyricsLine(0, 1_200, "Первая строка"),
                LyricsLine(1, 2_340, "Повтор"),
                LyricsLine(2, 3_400, "Повтор")
            ),
            lines
        )
    }

    @Test
    fun appliesLrcOffsetAndKeepsPlainLyricsReadable() {
        assertEquals(listOf(LyricsLine(0, 500, "Старт")), LyricsService.parse("[offset:-500]\n[00:00.00]Старт"))
        assertEquals(
            listOf(LyricsLine(0, null, "Первая"), LyricsLine(1, null, "Вторая")),
            LyricsService.parse("[ar:Исполнитель]\nПервая\n\nВторая")
        )
    }

    @Test
    fun ignoresInvalidTimestampSeconds() {
        assertEquals(
            listOf(LyricsLine(0, 1_000, "Хорошая строка")),
            LyricsService.parse("[00:60]Неверная строка\n[00:01]Хорошая строка")
        )
    }
}
