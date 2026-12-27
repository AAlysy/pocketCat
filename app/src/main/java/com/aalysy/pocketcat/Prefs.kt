package com.aalysy.pocketcat

import android.content.Context
import android.content.SharedPreferences

/** Réglages de l'app (SharedPreferences). La clé API reste sur le téléphone. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("pocketcat", Context.MODE_PRIVATE)

    var provider: String
        get() = sp.getString("provider", PROVIDER_ANTHROPIC)!!
        set(v) = sp.edit().putString("provider", v).apply()

    var anthropicKey: String
        get() = sp.getString("anthropic_key", "")!!
        set(v) = sp.edit().putString("anthropic_key", v.trim()).apply()

    var anthropicModel: String
        get() = sp.getString("anthropic_model", DEFAULT_ANTHROPIC_MODEL)!!
        set(v) = sp.edit().putString("anthropic_model", v.trim().ifEmpty { DEFAULT_ANTHROPIC_MODEL }).apply()

    var mistralKey: String
        get() = sp.getString("mistral_key", "")!!
        set(v) = sp.edit().putString("mistral_key", v.trim()).apply()

    var mistralModel: String
        get() = sp.getString("mistral_model", DEFAULT_MISTRAL_MODEL)!!
        set(v) = sp.edit().putString("mistral_model", v.trim().ifEmpty { DEFAULT_MISTRAL_MODEL }).apply()

    /** Recherche web côté Claude (outil serveur web_search) : indispensable pour vérifier une info récente. */
    var webSearch: Boolean
        get() = sp.getBoolean("web_search", true)
        set(v) = sp.edit().putBoolean("web_search", v).apply()

    var catName: String
        get() = sp.getString("cat_name", "Pixel")!!
        set(v) = sp.edit().putString("cat_name", v.trim().ifEmpty { "Pixel" }).apply()

    var skin: String
        get() = sp.getString("skin", "grey")!!
        set(v) = sp.edit().putString("skin", v).apply()

    /** Taille du chat en dp. */
    var size: Int
        get() = sp.getInt("size", 96)
        set(v) = sp.edit().putInt("size", v.coerceIn(64, 160)).apply()

    var messageAlerts: Boolean
        get() = sp.getBoolean("message_alerts", true)
        set(v) = sp.edit().putBoolean("message_alerts", v).apply()

    /** Écouter « Hey Pixel » (désactivé tant que l'utilisateur ne l'a pas choisi). */
    var wakeWord: Boolean
        get() = sp.getBoolean("wake_word", false)
        set(v) = sp.edit().putBoolean("wake_word", v).apply()

    /** Dragon : décalage vertical (unités du décor, + = plus bas) et taille en %. */
    var dragonHeight: Int
        get() = sp.getInt("dragon_height", 0)
        set(v) = sp.edit().putInt("dragon_height", v.coerceIn(-80, 60)).apply()

    var dragonSize: Int
        get() = sp.getInt("dragon_size", 100)
        set(v) = sp.edit().putInt("dragon_size", v.coerceIn(65, 125)).apply()

    /** Dragon éteint : il ne reste que le paysage, sans animation. */
    var dragonOn: Boolean
        get() = sp.getBoolean("dragon_on", true)
        set(v) = sp.edit().putBoolean("dragon_on", v).apply()

    /** Boutons déjà posés dans les réglages rapides. */
    var catTile: Boolean
        get() = sp.getBoolean("tile_cat", false)
        set(v) = sp.edit().putBoolean("tile_cat", v).apply()

    var dragonTile: Boolean
        get() = sp.getBoolean("tile_dragon", false)
        set(v) = sp.edit().putBoolean("tile_dragon", v).apply()

    fun watch(l: SharedPreferences.OnSharedPreferenceChangeListener) = sp.registerOnSharedPreferenceChangeListener(l)
    fun unwatch(l: SharedPreferences.OnSharedPreferenceChangeListener) = sp.unregisterOnSharedPreferenceChangeListener(l)

    var bestScore: Int
        get() = sp.getInt("best_score", 0)
        set(v) = sp.edit().putInt("best_score", v).apply()

    var bestDodges: Int
        get() = sp.getInt("best_dodges", 0)
        set(v) = sp.edit().putInt("best_dodges", v).apply()

    fun hasKey(): Boolean =
        if (provider == PROVIDER_MISTRAL) mistralKey.isNotBlank() else anthropicKey.isNotBlank()

    companion object {
        const val PROVIDER_ANTHROPIC = "anthropic"
        const val PROVIDER_MISTRAL = "mistral"
        const val DEFAULT_ANTHROPIC_MODEL = "claude-sonnet-5-5"
        const val DEFAULT_MISTRAL_MODEL = "mistral-medium-latest"
        val SKINS = listOf("grey", "black", "orange", "white", "red")
    }
}
