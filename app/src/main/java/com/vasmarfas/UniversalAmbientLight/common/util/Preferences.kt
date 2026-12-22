package com.vasmarfas.UniversalAmbientLight.common.util

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Resources
import android.util.Log
import androidx.annotation.StringRes
import androidx.core.content.edit
import com.vasmarfas.UniversalAmbientLight.BuildConfig
import com.vasmarfas.UniversalAmbientLight.R
import com.vasmarfas.UniversalAmbientLight.common.AlternativeCapture
import java.util.concurrent.ConcurrentHashMap

/**
 * Обёртка над SharedPreferences: значения по умолчанию собраны в ресурсах.
 * Числа хранятся строками — так их понимает EditTextPreference.
 *
 * [preferences] подменяется на зеркало настроек телевизора, когда экран настроек управляет
 * им с телефона: ключи и умолчания те же, меняется только хранилище. [keyPrefix] уводит те
 * же ключи в настройки дополнительного контроллера, см. [forOutput].
 */
class Preferences(
    private val context: Context,
    val preferences: SharedPreferences = defaultSharedPreferences(context),
    private val keyPrefix: String = "",
) {

    private val resources = context.resources

    /** Настройки контроллера из [ExtraOutputs]; [ExtraOutputs.MAIN] — основные. */
    fun forOutput(id: Int): Preferences =
        Preferences(context, preferences, ExtraOutputs.keyPrefix(id))

    fun contains(@StringRes keyResourceId: Int): Boolean = preferences.contains(key(keyResourceId))

    fun getString(@StringRes keyResourceId: Int, default: String? = null): String? {
        val value = try {
            preferences.getString(key(keyResourceId), default)
        } catch (_: ClassCastException) {
            // По этому ключу лежит значение другого типа (наследие старой установки).
            default
        }
        if (BuildConfig.FLAVOR == "playstore" && keyResourceId == R.string.pref_key_capture_method) {
            return value?.takeIf(AlternativeCapture::available) ?: "media_projection"
        }
        return value
    }

    fun putString(@StringRes keyResourceId: Int, value: String) {
        preferences.edit { putString(key(keyResourceId), value) }
    }

    fun getInt(@StringRes keyResourceId: Int): Int {
        val defaultResId = defaultKey(keyResourceId, "integer")
        val default = if (defaultResId == 0) 0 else try {
            resources.getInteger(defaultResId)
        } catch (_: Resources.NotFoundException) {
            0
        }
        return getInt(keyResourceId, default)
    }

    fun getInt(@StringRes keyResourceId: Int, default: Int = 0): Int {
        val raw = try {
            preferences.getString(key(keyResourceId), null)?.trim()
        } catch (_: ClassCastException) {
            // Значение записали прямо как Int (например, putInt мимо этой обёртки).
            return try {
                preferences.getInt(key(keyResourceId), default)
            } catch (_: ClassCastException) {
                default
            }
        }
        return raw?.toIntOrNull() ?: default
    }

    fun putInt(@StringRes keyResourceId: Int, value: Int) {
        putString(keyResourceId, value.toString())
    }

    fun getBoolean(@StringRes keyResourceId: Int): Boolean {
        val defaultResId = defaultKey(keyResourceId, "bool")
        val default = if (defaultResId == 0) false else try {
            resources.getBoolean(defaultResId)
        } catch (_: Resources.NotFoundException) {
            false
        }
        return getBoolean(keyResourceId, default)
    }

    fun getBoolean(@StringRes keyResourceId: Int, default: Boolean): Boolean {
        return try {
            preferences.getBoolean(key(keyResourceId), default)
        } catch (_: ClassCastException) {
            default
        }
    }

    fun putBoolean(@StringRes keyResourceId: Int, value: Boolean) {
        preferences.edit { putBoolean(key(keyResourceId), value) }
    }

    /**
     * Умолчание из ресурсов строкой. Списки в настройках хранят строки, а умолчание у них
     * бывает и строковым, и целым ресурсом (частота кадров, скорость порта).
     */
    fun getDefaultString(@StringRes keyResourceId: Int): String? {
        val stringRes = defaultKey(keyResourceId, "string", warnIfMissing = false)
        if (stringRes != 0) return resources.getString(stringRes)
        val integerRes = defaultKey(keyResourceId, "integer", warnIfMissing = false)
        return if (integerRes != 0) resources.getInteger(integerRes).toString() else null
    }

    /** Стирает значения одной правкой: дальше действуют умолчания, как на чистой установке. */
    fun remove(@StringRes vararg keyResourceIds: Int) {
        preferences.edit { keyResourceIds.forEach { remove(key(it)) } }
    }

    /** Стирает все настройки контроллера: их ключи нигде не перечислены. */
    fun removeOutput(id: Int) {
        val prefix = ExtraOutputs.keyPrefix(id)
        val keys = preferences.all.keys.filter { it.startsWith(prefix) }
        preferences.edit { keys.forEach { remove(it) } }
    }

    /*
     * Ключ собирается один раз на ресурс: разбор кадра читает настройки двадцать с лишним
     * раз на каждый кадр, и свежая строка на каждое чтение была заметной частью мусора на
     * этом пути. Ключ кэша — сам идентификатор ресурса, без упаковки числа в объект.
     */
    private var mKeyIds = IntArray(0)
    private var mKeyStrings = arrayOfNulls<String>(0)

    @Synchronized
    private fun key(keyResourceId: Int): String {
        val ids = mKeyIds
        for (i in ids.indices) {
            if (ids[i] == keyResourceId) return checkNotNull(mKeyStrings[i])
        }
        val key = keyPrefix + resources.getString(keyResourceId)
        mKeyIds = IntArray(ids.size + 1).also {
            ids.copyInto(it)
            it[ids.size] = keyResourceId
        }
        mKeyStrings = mKeyStrings.copyOf(ids.size + 1).also { it[ids.size] = key }
        return key
    }

    private fun defaultKey(keyResourceId: Int, type: String, warnIfMissing: Boolean = true): Int {
        val cacheKey = (keyResourceId.toLong() shl 8) or typeTag(type).toLong()
        sDefaultKeyCache[cacheKey]?.let { return it }

        val name =
            resources.getResourceEntryName(keyResourceId).replace("pref_key_", "pref_default_")
        val pkg = resources.getResourcePackageName(keyResourceId)
        val resolved = resources.getIdentifier(name, type, pkg)
        if (resolved == 0 && warnIfMissing) {
            // Ресурса нет — настройка молча получит 0/false. Так уже случалось, когда
            // шринкер вырезал pref_default_* из release-сборки (см. res/raw/keep.xml).
            Log.w(TAG, "No $type default resource for $name, falling back to zero")
        }
        sDefaultKeyCache[cacheKey] = resolved
        return resolved
    }

    private fun typeTag(type: String): Int = when (type) {
        "integer" -> 1
        "bool" -> 2
        "string" -> 3
        else -> 0
    }

    companion object {
        private const val TAG = "Preferences"
        private val sDefaultKeyCache = ConcurrentHashMap<Long, Int>()

        fun defaultSharedPreferences(context: Context): SharedPreferences =
            context.getSharedPreferences(
                context.packageName + "_preferences",
                Context.MODE_PRIVATE
            )
    }
}