package com.vasmarfas.UniversalAmbientLight.common.util

/**
 * Плавное разгорание ленты при запуске захвата экрана и после сна ТВ.
 *
 * ТВ при пробуждении сразу отдаёт картинку на полной яркости, а плавно разгорается только
 * подсветка экрана, которую захват не видит. Без разгорания лента вспыхивает раньше экрана.
 *
 * Само разгорание не взводится: только через [arm] при запуске подсветки и через
 * [armAfterDark] при ACTION_SCREEN_OFF. Затемнения в фильме, паузы в музыке и перезапуск
 * захвата с новыми настройками ленту не трогают.
 *
 * Взвод по ACTION_SCREEN_OFF, а не по ACTION_SCREEN_ON: сигнал о пробуждении система
 * доставляет с задержкой, и первые кадры с картинкой часто приходят раньше него. Пока ТВ
 * гаснет, захват ещё успевает отдать несколько кадров уходящей картинки, поэтому после
 * [armAfterDark] разгорание ждёт темноты: чёрного кадра или паузы в кадрах дольше [pauseMs]
 * (часть способов захвата во сне кадров не отдаёт вовсе).
 *
 * Яркость за [durationMs] растёт от нуля до полной по кривой t²: глаз воспринимает
 * яркость нелинейно, и при равномерном росте лента выглядела бы вспыхнувшей в первые же
 * доли секунды.
 *
 * Время передаётся снаружи, поэтому класс проверяется без Android и без часов. Взвод
 * приходит с главного потока, кадры — с потока захвата. Гонка между ними стоит в худшем
 * случае одного кадра без разгорания.
 *
 * Вне разгорания [apply] возвращает тот же массив без копий и выделений.
 */
class FadeIn(
    private val durationMs: Long = 1000L,
    private val pauseMs: Long = 2000L,
    private val darkThreshold: Int = 8,
) {
    // Взведено: ближайший непустой кадр после темноты начнёт разгорание
    @Volatile
    private var mArmed = false

    // Был ли предыдущий кадр непустым и когда он пришёл; -1 — кадров ещё не было
    @Volatile
    private var mLastBright = false

    @Volatile
    private var mLastFrameMs = -1L

    // Начало разгорания; -1 — разгорания нет
    @Volatile
    private var mStartMs = -1L

    /** Запуск подсветки: разгорание начнётся с первого же непустого кадра. */
    fun arm() {
        mStartMs = -1L
        mLastBright = false
        mLastFrameMs = -1L
        mArmed = true
    }

    /** Экран гаснет: разгорание начнётся с первого непустого кадра после темноты. */
    fun armAfterDark() {
        mArmed = true
    }

    /**
     * Кадр с текущей яркостью разгорания. Входной массив не меняется.
     *
     * [hold] — кадры пока не доходят до ленты (после сна сеть открывается позже первых
     * кадров с картинкой): разгорание стоит в начале и пойдёт с первого дошедшего кадра.
     */
    fun apply(rgb: ByteArray, nowMs: Long, hold: Boolean = false): ByteArray {
        val bright = !isDark(rgb)
        if (bright && mArmed) {
            val last = mLastFrameMs
            if (!mLastBright || last < 0 || nowMs - last >= pauseMs) {
                mArmed = false
                mStartMs = nowMs
            }
        }
        mLastBright = bright
        mLastFrameMs = nowMs

        if (hold && mStartMs >= 0) mStartMs = nowMs
        val start = mStartMs
        if (start < 0) return rgb
        val t = (nowMs - start).toFloat() / durationMs
        if (t >= 1f) {
            mStartMs = -1L
            return rgb
        }
        return scale(rgb, t.coerceAtLeast(0f).let { it * it })
    }

    private fun isDark(rgb: ByteArray): Boolean {
        for (b in rgb) {
            if ((b.toInt() and 0xFF) > darkThreshold) return false
        }
        return true
    }

    // Новый массив, а не правка входного: задержка вывода может ещё держать ссылку на кадр
    private fun scale(rgb: ByteArray, level: Float): ByteArray {
        val out = ByteArray(rgb.size)
        if (level <= 0f) return out
        for (i in rgb.indices) {
            out[i] = ((rgb[i].toInt() and 0xFF) * level + 0.5f).toInt().toByte()
        }
        return out
    }
}
