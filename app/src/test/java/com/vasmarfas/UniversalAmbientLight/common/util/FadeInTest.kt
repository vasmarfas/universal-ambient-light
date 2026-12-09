package com.vasmarfas.UniversalAmbientLight.common.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class FadeInTest {

    private fun frame(value: Int) = ByteArray(6) { value.toByte() }

    private fun ByteArray.first() = this[0].toInt() and 0xFF

    /** Запуск подсветки с доведённым до конца разгоранием: дальше обычная работа. */
    private fun settled(nowMs: Long): FadeIn {
        val fadeIn = FadeIn()
        fadeIn.arm()
        fadeIn.apply(frame(200), nowMs)
        fadeIn.apply(frame(200), nowMs + 1000)
        return fadeIn
    }

    @Test
    fun `without arming frames pass unchanged`() {
        val fadeIn = FadeIn()
        val rgb = frame(200)

        assertSame(rgb, fadeIn.apply(rgb, nowMs = 0))
        assertSame(rgb, fadeIn.apply(rgb, nowMs = 5000))
    }

    @Test
    fun `arming starts the fade from the first bright frame`() {
        val fadeIn = FadeIn()
        fadeIn.arm()

        assertEquals(0, fadeIn.apply(frame(200), nowMs = 1000).first())
        assertEquals(50, fadeIn.apply(frame(200), nowMs = 1500).first())
        assertEquals(162, fadeIn.apply(frame(200), nowMs = 1900).first())

        val rgb = frame(200)
        assertSame(rgb, fadeIn.apply(rgb, nowMs = 2000))
        assertSame(rgb, fadeIn.apply(rgb, nowMs = 3000))
    }

    @Test
    fun `dark frames after arming pass unchanged and do not start the fade`() {
        val fadeIn = FadeIn()
        fadeIn.arm()
        val dark = frame(8)

        assertSame(dark, fadeIn.apply(dark, nowMs = 0))
        assertSame(dark, fadeIn.apply(dark, nowMs = 5000))

        // Отсчёт пошёл только с первого непустого кадра
        assertEquals(0, fadeIn.apply(frame(200), nowMs = 6000).first())
        assertEquals(50, fadeIn.apply(frame(200), nowMs = 6500).first())
    }

    @Test
    fun `darkness without arming does not start the fade`() {
        // Затемнение в фильме или пауза в музыке
        val fadeIn = settled(nowMs = 0)
        fadeIn.apply(frame(0), nowMs = 1500)
        fadeIn.apply(frame(0), nowMs = 9000)
        val rgb = frame(200)

        assertSame(rgb, fadeIn.apply(rgb, nowMs = 9000))
    }

    @Test
    fun `a pause in frames without arming does not start the fade`() {
        val fadeIn = settled(nowMs = 0)
        val rgb = frame(200)

        assertSame(rgb, fadeIn.apply(rgb, nowMs = 9000))
    }

    @Test
    fun `screen off waits for darkness before the fade`() {
        val fadeIn = settled(nowMs = 0)
        fadeIn.armAfterDark()

        // Уходящая картинка после SCREEN_OFF проходит как есть
        val leaving = frame(200)
        assertSame(leaving, fadeIn.apply(leaving, nowMs = 1100))

        // Сон: захват отдаёт чёрные кадры
        fadeIn.apply(frame(0), nowMs = 1400)
        fadeIn.apply(frame(0), nowMs = 60_000)

        // Пробуждение
        assertEquals(0, fadeIn.apply(frame(200), nowMs = 60_100).first())
        assertEquals(50, fadeIn.apply(frame(200), nowMs = 60_600).first())
    }

    @Test
    fun `screen off then a pause in frames starts the fade`() {
        // Часть способов захвата во сне кадров не отдаёт
        val fadeIn = settled(nowMs = 0)
        fadeIn.armAfterDark()
        fadeIn.apply(frame(200), nowMs = 1100)

        assertEquals(0, fadeIn.apply(frame(200), nowMs = 60_000).first())
    }

    @Test
    fun `screen off fades in only once`() {
        val fadeIn = settled(nowMs = 0)
        fadeIn.armAfterDark()
        fadeIn.apply(frame(0), nowMs = 1100)
        fadeIn.apply(frame(200), nowMs = 2000)
        fadeIn.apply(frame(200), nowMs = 3000)

        // Затемнение после пробуждения разгорание не повторяет
        fadeIn.apply(frame(0), nowMs = 4000)
        val rgb = frame(200)
        assertSame(rgb, fadeIn.apply(rgb, nowMs = 9000))
    }

    @Test
    fun `arming during the light starts over from the next bright frame`() {
        val fadeIn = settled(nowMs = 0)

        fadeIn.arm()

        assertEquals(0, fadeIn.apply(frame(200), nowMs = 1100).first())
        assertEquals(50, fadeIn.apply(frame(200), nowMs = 1600).first())
    }

    @Test
    fun `fade waits while frames do not reach the strip`() {
        val fadeIn = FadeIn()
        fadeIn.arm()

        assertEquals(0, fadeIn.apply(frame(200), nowMs = 1000, hold = true).first())
        assertEquals(0, fadeIn.apply(frame(200), nowMs = 1600, hold = true).first())
        assertEquals(50, fadeIn.apply(frame(200), nowMs = 2100).first())
        assertEquals(200, fadeIn.apply(frame(200), nowMs = 2600).first())
    }

    @Test
    fun `fade does not modify the input frame`() {
        val fadeIn = FadeIn()
        fadeIn.arm()
        fadeIn.apply(frame(200), nowMs = 0)
        val rgb = frame(200)

        fadeIn.apply(rgb, nowMs = 500)

        assertEquals(200, rgb.first())
    }
}
