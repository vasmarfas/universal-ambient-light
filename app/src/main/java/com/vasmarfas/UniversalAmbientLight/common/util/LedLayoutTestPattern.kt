package com.vasmarfas.UniversalAmbientLight.common.util

import com.vasmarfas.UniversalAmbientLight.common.network.ColorRgb

/**
 * Адресная проверка раскладки: каждый реальный LED получает цвет своей стороны.
 * Не используем виртуальный видеокадр, поэтому границы зависят только от настроек
 * количества светодиодов, стартового угла, направления и сдвига индексов.
 *
 * С [frame] >= 0 цвета сторон приглушаются, и по ленте в порядке нумерации бежит
 * белая «комета»: видно старт, направление обхода и порядок сторон — то, чего
 * статичная картинка не показывала.
 */
object LedLayoutTestPattern {

    /** Сколько светодиодов тянется за головой кометы с затуханием. */
    private const val COMET_TAIL = 5

    /** Во сколько раз приглушаются цвета сторон под кометой. */
    private const val BACKGROUND_DIM = 4

    fun build(layout: LedLayout, frame: Int = -1): Array<ColorRgb> {
        val top = layout.topLed.coerceAtLeast(0)
        val right = layout.rightLed.coerceAtLeast(0)
        val bottom = layout.bottomLed.coerceAtLeast(0)
        val left = layout.leftLed.coerceAtLeast(0)
        val total = listOf(
            top.takeUnless { layout.sideTop == "not_installed" } ?: 0,
            right.takeUnless { layout.sideRight == "not_installed" } ?: 0,
            bottom.takeUnless { layout.sideBottom == "not_installed" } ?: 0,
            left.takeUnless { layout.sideLeft == "not_installed" } ?: 0,
        ).sum()
        if (total == 0) return emptyArray()

        val leds = Array(total) { ColorRgb(0, 0, 0) }
        // Светодиоды за подставкой: цвет не получают, комета их тоже не зажигает
        val covered = BooleanArray(total)
        val gapStart = if (layout.bottomGap > 0) (bottom - layout.bottomGap) / 2 else -1
        val gapEnd = if (layout.bottomGap > 0) gapStart + layout.bottomGap else -1
        var index = 0

        for (edge in LedDataExtractor.getEdgeOrder(layout.startCorner, layout.direction)) {
            val side = when {
                edge.startsWith("top_") -> "top"
                edge.startsWith("right_") -> "right"
                edge.startsWith("bottom_") -> "bottom"
                edge.startsWith("left_") -> "left"
                else -> null
            } ?: continue
            val mode = when (side) {
                "top" -> layout.sideTop
                "right" -> layout.sideRight
                "bottom" -> layout.sideBottom
                else -> layout.sideLeft
            }
            if (mode == "not_installed") continue

            val count = LedDataExtractor.edgeLedCount(edge, top, right, bottom, left)
            val color = when (side) {
                "top" -> 0xFF0000
                "right" -> 0x00FF00
                "bottom" -> 0x0000FF
                else -> 0xFFFF00
            }
            for (position in 0 until count) {
                val physicalIndex = when (side) {
                    "bottom" -> LedDataExtractor.bottomLedIndexForEdge(edge, position, bottom)
                    else -> {
                        val sideCount = when (side) {
                            "top" -> top
                            "right" -> right
                            else -> left
                        }
                        val reverse = edge.endsWith("_rl") || edge.endsWith("_bt")
                        if (reverse) sideCount - 1 - position else position
                    }
                }
                val gap = side == "bottom" && physicalIndex >= gapStart && physicalIndex < gapEnd
                if (mode == "enabled" && !gap) {
                    leds[index].set(color shr 16, color shr 8, color)
                } else {
                    // Выключенная сторона и промежуток за подставкой остаются чёрными —
                    // в том числе под кометой
                    covered[index] = true
                }
                index++
            }
        }

        // Сдвиг нумерации: и цвета, и метки подставки едут вместе
        val offset = ((layout.ledOffset % total) + total) % total
        if (offset != 0) {
            val rotated = Array(total) { ColorRgb(0, 0, 0) }
            val rotatedCovered = BooleanArray(total)
            for (i in 0 until total) {
                val target = (i + offset) % total
                rotated[target].set(leds[i])
                rotatedCovered[target] = covered[i]
            }
            for (i in 0 until total) {
                leds[i].set(rotated[i])
                covered[i] = rotatedCovered[i]
            }
        }

        if (frame < 0) return leds

        // Анимация: приглушённый фон + комета по порядку ленты
        for (led in leds) {
            led.set(led.red / BACKGROUND_DIM, led.green / BACKGROUND_DIM, led.blue / BACKGROUND_DIM)
        }
        val head = ((frame % total) + total) % total
        val tail = COMET_TAIL.coerceAtMost(total - 1)
        for (k in 0..tail) {
            val idx = ((head - k) % total + total) % total
            if (covered[idx]) continue
            val level = (255f * (1f - k.toFloat() / (tail + 1f))).toInt()
            leds[idx].set(level, level, level)
        }
        return leds
    }
}
