package com.wangzan101.mika.plus

import android.content.Context
import android.content.SharedPreferences

/**
 * Mika Plus: настройки форка. Отдельный файл SharedPreferences, чтобы не пересекаться с настройками автора
 * ([com.wangzan101.mika.settings.FeatureFlags]) и не ловить конфликты при слиянии.
 */
class PlusPrefs(private val prefs: SharedPreferences) {
    /** «Эй, Мика»: слушать ключевую фразу в фоне, в том числе при выключенном экране и заблокированном телефоне. */
    fun wakeWord(): Boolean = prefs.getBoolean(WAKE_WORD, true)

    fun setWakeWord(on: Boolean) = prefs.edit().putBoolean(WAKE_WORD, on).apply()

    /** Чувствительность 0..1: выше — срабатывает с тихого голоса и издалека, но чаще ложно. */
    fun wakeSensitivity(): Float = prefs.getFloat(WAKE_SENSITIVITY, DEFAULT_SENSITIVITY).coerceIn(0f, 1f)

    fun setWakeSensitivity(value: Float) = prefs.edit().putFloat(WAKE_SENSITIVITY, value.coerceIn(0f, 1f)).apply()

    /** Персона «Джарвис» уже предлагалась (добавляем один раз, дальше — как решит человек). */
    fun personaSeeded(): Boolean = prefs.getBoolean(PERSONA_SEEDED, false)

    fun setPersonaSeeded() = prefs.edit().putBoolean(PERSONA_SEEDED, true).apply()

    companion object {
        private const val PERSONA_SEEDED = "persona_seeded"
        private const val FILE = "mika_plus"
        private const val WAKE_WORD = "wake_word"
        private const val WAKE_SENSITIVITY = "wake_sensitivity"
        const val DEFAULT_SENSITIVITY = 0.5f

        fun get(context: Context) = PlusPrefs(context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE))
    }
}
