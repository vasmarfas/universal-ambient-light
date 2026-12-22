package com.vasmarfas.UniversalAmbientLight.common.util

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round

/**
 * Конвейер цветокоррекции, по порядку:
 *  - гамма по каналам (независимые кривые R/G/B)
 *  - общая яркость, помноженная на поканальную
 *  - контраст (относительно 128)
 *  - насыщенность (смешивает каналы, поэтому быстрый путь через LUT становится неприменим)
 *  - уровни чёрного и белого (обрезка и растяжка)
 */
object ColorProcessor {

    /** Вариант для одного пикселя; нужен вызывающим вне горячего пути (например, режиму среднего цвета). */
    fun processColor(
        r: Int,
        g: Int,
        b: Int,
        brightness: Int = 100,
        contrast: Int = 100,
        blackLevel: Int = 0,
        whiteLevel: Int = 100,
        saturation: Int = 100,
        brightnessR: Int = 100,
        brightnessG: Int = 100,
        brightnessB: Int = 100,
        gammaR: Int = 100,
        gammaG: Int = 100,
        gammaB: Int = 100,
    ): Triple<Int, Int, Int> {
        var rf = applyGamma(r.toFloat(), gammaR)
        var gf = applyGamma(g.toFloat(), gammaG)
        var bf = applyGamma(b.toFloat(), gammaB)

        val globalFactor = brightness / 100f
        rf *= globalFactor * (brightnessR / 100f)
        gf *= globalFactor * (brightnessG / 100f)
        bf *= globalFactor * (brightnessB / 100f)

        if (contrast != 100) {
            val cf = 1f + (contrast - 100) / 100f
            rf = 128f + (rf - 128f) * cf
            gf = 128f + (gf - 128f) * cf
            bf = 128f + (bf - 128f) * cf
        }

        if (saturation != 100) {
            val luminance = 0.299f * rf + 0.587f * gf + 0.114f * bf
            val sf = saturation / 100f
            rf = luminance + (rf - luminance) * sf
            gf = luminance + (gf - luminance) * sf
            bf = luminance + (bf - luminance) * sf
        }

        val blackThreshold = (blackLevel / 100f) * 255f
        val whiteThreshold = (whiteLevel / 100f) * 255f
        val range = whiteThreshold - blackThreshold
        if (range > 0) {
            rf = (rf - blackThreshold) / range * 255f
            gf = (gf - blackThreshold) / range * 255f
            bf = (bf - blackThreshold) / range * 255f
        } else {
            rf = 0f; gf = 0f; bf = 0f
        }

        return Triple(
            max(0, min(255, round(rf).toInt())),
            max(0, min(255, round(gf).toInt())),
            max(0, min(255, round(bf).toInt()))
        )
    }

    /** Массовая обработка на месте по массиву байт с упакованным RGB. */
    fun processRgbData(rgbData: ByteArray, options: AppOptions) {
        if (!options.colorProcessingEnabled) return

        // Быстрый выход, если менять всё равно нечего.
        if (options.brightness == 100 &&
            options.contrast == 100 &&
            options.blackLevel == 0 &&
            options.whiteLevel == 100 &&
            options.saturation == 100 &&
            options.brightnessR == 100 && options.brightnessG == 100 && options.brightnessB == 100 &&
            options.gammaR == 100 && options.gammaG == 100 && options.gammaB == 100
        ) return

        // Насыщенность смешивает каналы → путь через LUT неприменим, уходим на попиксельный ниже.
        if (options.saturation == 100) {
            val luts = luts(options)
            var i = 0
            val n = rgbData.size - 2
            while (i < n) {
                rgbData[i] = luts.red[rgbData[i].toInt() and 0xFF]
                rgbData[i + 1] = luts.green[rgbData[i + 1].toInt() and 0xFF]
                rgbData[i + 2] = luts.blue[rgbData[i + 2].toInt() and 0xFF]
                i += 3
            }
            return
        }

        // Медленный попиксельный путь (насыщенность смешивает каналы, поканальные LUT не подходят).
        val globalFactor = options.brightness / 100f
        val rFactor = globalFactor * (options.brightnessR / 100f)
        val gFactor = globalFactor * (options.brightnessG / 100f)
        val bFactor = globalFactor * (options.brightnessB / 100f)
        val contrastFactor = 1f + (options.contrast - 100) / 100f
        val saturationFactor = options.saturation / 100f
        val blackThreshold = (options.blackLevel / 100f) * 255f
        val whiteThreshold = (options.whiteLevel / 100f) * 255f
        val range = whiteThreshold - blackThreshold
        val rangeFactor = if (range > 0) 255f / range else 0f

        // Таблицы гаммы переиспользуются, чтобы не звать Math.pow на каждый канал каждого пикселя.
        val luts = luts(options)
        val rGammaLut = luts.gammaRed
        val gGammaLut = luts.gammaGreen
        val bGammaLut = luts.gammaBlue

        var i = 0
        val n = rgbData.size - 2
        while (i < n) {
            var r = rGammaLut[rgbData[i].toInt() and 0xFF]
            var g = gGammaLut[rgbData[i + 1].toInt() and 0xFF]
            var b = bGammaLut[rgbData[i + 2].toInt() and 0xFF]

            if (options.brightness != 100 ||
                options.brightnessR != 100 || options.brightnessG != 100 || options.brightnessB != 100
            ) {
                r *= rFactor; g *= gFactor; b *= bFactor
            }

            if (options.contrast != 100) {
                r = 128f + (r - 128f) * contrastFactor
                g = 128f + (g - 128f) * contrastFactor
                b = 128f + (b - 128f) * contrastFactor
            }

            // Насыщенность (яркость по всем трём каналам сохраняется).
            val lum = 0.299f * r + 0.587f * g + 0.114f * b
            r = lum + (r - lum) * saturationFactor
            g = lum + (g - lum) * saturationFactor
            b = lum + (b - lum) * saturationFactor

            if (range > 0 && (options.blackLevel != 0 || options.whiteLevel != 100)) {
                r = (r - blackThreshold) * rangeFactor
                g = (g - blackThreshold) * rangeFactor
                b = (b - blackThreshold) * rangeFactor
            }

            rgbData[i] = clampToByte(r)
            rgbData[i + 1] = clampToByte(g)
            rgbData[i + 2] = clampToByte(b)
            i += 3
        }
    }

    /*
     * Таблицы переживают кадр, пока настройки те же: обработка идёт на каждом кадре, а
     * настройки между кадрами меняются редко. Таблицы и ключ лежат в одном объекте, чтобы
     * замена проходила одним присваиванием.
     */
    private class Luts(key: IntArray, options: AppOptions) {
        val key = key
        val red = buildChannelLut(options, options.brightnessR, options.gammaR)
        val green = buildChannelLut(options, options.brightnessG, options.gammaG)
        val blue = buildChannelLut(options, options.brightnessB, options.gammaB)
        val gammaRed = buildGammaLut(options.gammaR)
        val gammaGreen = buildGammaLut(options.gammaG)
        val gammaBlue = buildGammaLut(options.gammaB)
    }

    @Volatile
    private var mLuts: Luts? = null

    private fun luts(options: AppOptions): Luts {
        val key = intArrayOf(
            options.brightness, options.contrast, options.blackLevel, options.whiteLevel,
            options.brightnessR, options.gammaR, options.brightnessG, options.gammaG,
            options.brightnessB, options.gammaB,
        )
        mLuts?.let { if (it.key.contentEquals(key)) return it }
        return Luts(key, options).also { mLuts = it }
    }

    private fun clampToByte(v: Float): Byte = when {
        v < 0f -> 0
        v > 255f -> -1
        else -> v.toInt().toByte()
    }

    /**
     * Поканальная таблица для быстрого пути. Учитывает гамму, поканальную и общую яркость,
     * контраст и уровни чёрного и белого. Насыщенности в ней НЕТ — она смешивает каналы.
     */
    private fun buildChannelLut(
        options: AppOptions,
        channelBrightness: Int,
        channelGamma: Int,
    ): ByteArray {
        val lut = ByteArray(256)
        val gammaTable = buildGammaLut(channelGamma)
        val factor = (options.brightness / 100f) * (channelBrightness / 100f)
        val contrastFactor = 1f + (options.contrast - 100) / 100f
        val blackThreshold = (options.blackLevel / 100f) * 255f
        val whiteThreshold = (options.whiteLevel / 100f) * 255f
        val range = whiteThreshold - blackThreshold
        val rangeFactor = if (range > 0) 255f / range else 0f

        for (i in 0..255) {
            var v = gammaTable[i] * factor
            if (options.contrast != 100) v = 128f + (v - 128f) * contrastFactor
            v = if (range > 0) (v - blackThreshold) * rangeFactor else 0f
            lut[i] = clampToByte(v)
        }
        return lut
    }

    /** Гамма для одного значения; используется в [processColor], который не на горячем пути. */
    private fun applyGamma(value: Float, gammaPct: Int): Float {
        if (gammaPct == 100) return value
        val safePct = gammaPct.coerceIn(MIN_GAMMA_PCT, MAX_GAMMA_PCT)
        val invGamma = 100.0 / safePct
        val norm = (value.coerceIn(0f, 255f) / 255.0).pow(invGamma)
        return (norm * 255.0).toFloat()
    }

    /** out = 255 * (in/255)^(100/gamma_pct); при gamma_pct = 100 значение не меняется. */
    private fun buildGammaLut(gammaPct: Int): FloatArray {
        val out = FloatArray(256)
        if (gammaPct == 100) {
            for (i in 0..255) out[i] = i.toFloat()
            return out
        }
        val safePct = gammaPct.coerceIn(MIN_GAMMA_PCT, MAX_GAMMA_PCT)
        val invGamma = 100.0 / safePct
        for (i in 0..255) {
            val norm = (i / 255.0).pow(invGamma)
            out[i] = (norm * 255.0).toFloat()
        }
        return out
    }

    private const val MIN_GAMMA_PCT = 10
    private const val MAX_GAMMA_PCT = 500
}
