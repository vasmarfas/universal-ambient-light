package com.vasmarfas.UniversalAmbientLight.common.util

import com.vasmarfas.UniversalAmbientLight.common.network.ColorRgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LedLayoutTestPatternTest {
    private fun rgb(led: ColorRgb) = (led.red shl 16) or (led.green shl 8) or led.blue

    @Test
    fun `side colors follow actual configured LED counts`() {
        val leds = LedLayoutTestPattern.build(LedLayout(
            topLed = 72, rightLed = 40, bottomLed = 74, leftLed = 40,
            startCorner = "bottom_left", direction = "clockwise"
        ))
        assertEquals(226, leds.size)
        // От нижнего левого угла по часовой: левая, верхняя, правая, нижняя.
        assertEquals(0xFFFF00, rgb(leds[0]))
        assertEquals(0xFFFF00, rgb(leds[39]))
        assertEquals(0xFF0000, rgb(leds[40]))
        assertEquals(0xFF0000, rgb(leds[111]))
        assertEquals(0x00FF00, rgb(leds[112]))
        assertEquals(0x00FF00, rgb(leds[151]))
        assertEquals(0x0000FF, rgb(leds[152]))
        assertEquals(0x0000FF, rgb(leds[225]))
    }

    @Test
    fun `changing a side count changes the color boundary`() {
        val layout = LedLayout(topLed = 72, rightLed = 40, bottomLed = 74, leftLed = 40)
        val revised = layout.copy(leftLed = 41)
        assertEquals(0xFF0000, rgb(LedLayoutTestPattern.build(layout)[40]))
        assertEquals(0xFFFF00, rgb(LedLayoutTestPattern.build(revised)[40]))
        assertEquals(227, LedLayoutTestPattern.build(revised).size)
    }

    @Test
    fun `LED offset rotates physical color sequence`() {
        val original = LedLayoutTestPattern.build(LedLayout(
            topLed = 2, rightLed = 1, bottomLed = 2, leftLed = 1,
            startCorner = "top_left"
        ))
        val shifted = LedLayoutTestPattern.build(LedLayout(
            topLed = 2, rightLed = 1, bottomLed = 2, leftLed = 1,
            startCorner = "top_left", ledOffset = -1
        ))
        assertEquals(original.size, shifted.size)
        for (i in original.indices) {
            assertEquals(rgb(original[i]), rgb(shifted[(i + original.size - 1) % original.size]))
        }
    }

    @Test
    fun `disabled side remains black and missing side is omitted`() {
        val layout = LedLayout(
            topLed = 2, rightLed = 1, bottomLed = 2, leftLed = 1,
            startCorner = "top_left", sideRight = "disabled"
        )
        val disabled = LedLayoutTestPattern.build(layout)
        assertEquals(6, disabled.size)
        assertEquals(0, rgb(disabled[2]))
        val missing = LedLayoutTestPattern.build(layout.copy(sideRight = "not_installed"))
        assertEquals(5, missing.size)
        assertEquals(0x0000FF, rgb(missing[2]))
    }

    @Test
    fun `bottom center split still covers every bottom led once`() {
        val leds = LedLayoutTestPattern.build(
            LedLayout(
                bottomLed = 8,
                startCorner = "bottom_center",
                direction = "clockwise",
                sideTop = "not_installed",
                sideRight = "not_installed",
                sideLeft = "not_installed",
            )
        )
        assertEquals(8, leds.size)
        leds.forEach { assertEquals(0x0000FF, rgb(it)) }
    }

    @Test
    fun `bottom center start without bottom LEDs lights no phantom LED`() {
        for (direction in listOf("clockwise", "counterclockwise")) {
            val leds = LedLayoutTestPattern.build(
                LedLayout(
                    topLed = 1, rightLed = 1, leftLed = 1,
                    startCorner = "bottom_center", direction = direction,
                )
            )
            val expected = if (direction == "clockwise") {
                intArrayOf(0xFFFF00, 0xFF0000, 0x00FF00)
            } else {
                intArrayOf(0x00FF00, 0xFF0000, 0xFFFF00)
            }
            assertEquals(direction, expected.size, leds.size)
            expected.forEachIndexed { i, color -> assertEquals(direction, color, rgb(leds[i])) }
        }
    }

    @Test
    fun `bottom gap keeps physical LED slots black`() {
        val leds = LedLayoutTestPattern.build(LedLayout(
            topLed = 1, rightLed = 1, bottomLed = 6, leftLed = 1,
            startCorner = "top_left", bottomGap = 2,
        ))
        // Низ идёт справа налево; середина из двух LED остаётся тёмной.
        assertEquals(0, rgb(leds[1 + 1 + 2]))
        assertEquals(0, rgb(leds[1 + 1 + 3]))
        assertEquals(0x0000FF, rgb(leds[1 + 1 + 1]))
    }

    @Test
    fun `animation dims the side colors under the comet`() {
        val layout = LedLayout(topLed = 12, startCorner = "top_left")
        val leds = LedLayoutTestPattern.build(layout, 5)
        // Голова кометы — белая
        assertEquals(0xFFFFFF, rgb(leds[5]))
        // Фон перед головой — приглушённый цвет верхней стороны: 0xFF / 4
        assertEquals(0x3F0000, rgb(leds[11]))
        // Хвост за головой тускнеет
        assertTrue(rgb(leds[4]) > rgb(leds[3]))
        assertTrue(rgb(leds[3]) > rgb(leds[2]))
    }

    @Test
    fun `the comet advances one led per frame and wraps around`() {
        val layout = LedLayout(topLed = 4, startCorner = "top_left")
        val frame3 = LedLayoutTestPattern.build(layout, 3)
        assertEquals(0xFFFFFF, rgb(frame3[3]))
        val frame4 = LedLayoutTestPattern.build(layout, 4)
        assertEquals(0xFFFFFF, rgb(frame4[0]))
        // Хвост пересёк границу ленты: последний LED ещё светится
        assertTrue(rgb(frame4[3]) > 0)
    }

    @Test
    fun `negative frames fall back to the static pattern`() {
        val leds = LedLayoutTestPattern.build(LedLayout(topLed = 4, startCorner = "top_left"), -1)
        assertEquals(0xFF0000, rgb(leds[0]))
    }

    @Test
    fun `the comet does not light the gap behind the tv stand`() {
        // Тот же каркас, что в тесте про подставку: закрытые подставкой позиции 4 и 5
        val layout = LedLayout(
            topLed = 1, rightLed = 1, bottomLed = 6, leftLed = 1,
            startCorner = "top_left", bottomGap = 2,
        )
        val leds = LedLayoutTestPattern.build(layout, 4)
        // Голова попала на закрытый подставкой LED — он остаётся чёрным
        assertEquals(0, rgb(leds[4]))
        assertEquals(0, rgb(leds[5]))
        // А хвост перед ним — белый
        assertTrue(rgb(leds[3]) > 0)
    }

    @Test
    fun `a disabled side stays black under the comet`() {
        val layout = LedLayout(
            topLed = 2, rightLed = 1, bottomLed = 2, leftLed = 1,
            startCorner = "top_left", sideRight = "disabled",
        )
        val leds = LedLayoutTestPattern.build(layout, 2)
        assertEquals(0, rgb(leds[2]))
    }

    @Test
    fun `the comet follows the offset rotation`() {
        val layout = LedLayout(
            topLed = 4, rightLed = 0, bottomLed = 0, leftLed = 4,
            startCorner = "top_left", direction = "counterclockwise",
        )
        // Сдвиг на один: голова остаётся первым LED ленты, но жёлтая левая сторона
        // теперь начинается со второго
        val shifted = LedLayoutTestPattern.build(layout.copy(ledOffset = 1), 0)
        assertEquals(0xFFFFFF, rgb(shifted[0]))
        assertEquals(0x3F3F00, rgb(shifted[2]))
    }
}
