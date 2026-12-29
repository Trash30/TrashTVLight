package com.trashtv.light.data

import android.content.Context

data class Account(val type: String, val server: String, val user: String, val pass: String, val m3u: String) {
    val isXtream get() = type == "XTREAM"
}

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("ttl", Context.MODE_PRIVATE)

    fun loadAccount(): Account? {
        val t = sp.getString("type", null) ?: return null
        return Account(t, sp.getString("server", "")!!, sp.getString("user", "")!!, sp.getString("pass", "")!!, sp.getString("m3u", "")!!)
    }

    fun saveAccount(a: Account?) {
        sp.edit().apply {
            // Autre compte : tout est à recharger
            remove("lastSync"); remove("lastEpg"); remove("m3uEpg")
            if (a == null) remove("type")
            else { putString("type", a.type); putString("server", a.server); putString("user", a.user); putString("pass", a.pass); putString("m3u", a.m3u) }
        }.apply()
    }

    // Dernière saisie du formulaire : préremplit l'écran de connexion (même après une erreur ou un changement de compte)
    fun saveDraft(a: Account) {
        sp.edit().putString("d_type", a.type).putString("d_server", a.server).putString("d_user", a.user).putString("d_pass", a.pass).putString("d_m3u", a.m3u).apply()
    }
    fun loadDraft(): Account? = loadAccount() ?: sp.getString("d_type", null)?.let {
        Account(it, sp.getString("d_server", "")!!, sp.getString("d_user", "")!!, sp.getString("d_pass", "")!!, sp.getString("d_m3u", "")!!)
    }

    // Mode Kids : catégories autorisées, au format "KIND|id"
    fun kidsCats(): Set<String> = sp.getStringSet("kidsCats3", emptySet())!!.toSet()
    fun setKidsCats(s: Set<String>) = sp.edit().putStringSet("kidsCats3", HashSet(s)).apply()

    // Titres choisis un par un pour le mode Kids, au format "KIND|id|cid"
    fun kidsItems(): Set<String> = sp.getStringSet("kidsItems", emptySet())!!.toSet()
    fun setKidsItems(s: Set<String>) = sp.edit().putStringSet("kidsItems", HashSet(s)).apply()

    fun sortOf(kind: String): Int = sp.getInt("sort_$kind", 0)
    fun setSort(kind: String, v: Int) = sp.edit().putInt("sort_$kind", v).apply()

    var lastSync: Long get() = sp.getLong("lastSync", 0); set(v) = sp.edit().putLong("lastSync", v).apply()
    var lastEpg: Long get() = sp.getLong("lastEpg", 0); set(v) = sp.edit().putLong("lastEpg", v).apply()

    // Adresse du guide TV annoncée par la playlist M3U
    var m3uEpg: String? get() = sp.getString("m3uEpg", null); set(v) = sp.edit().putString("m3uEpg", v).apply()

    // Réglages
    var liveFmt: String get() = sp.getString("liveFmt", "ts")!!; set(v) = sp.edit().putString("liveFmt", v).apply()
    var bufferSec: Int get() = sp.getInt("bufferSec", 25); set(v) = sp.edit().putInt("bufferSec", v).apply()
    var resize: Int get() = sp.getInt("resize", 0); set(v) = sp.edit().putInt("resize", v).apply()
    var audioLang: String get() = sp.getString("audioLang", "fr")!!; set(v) = sp.edit().putString("audioLang", v).apply()
    var subLang: String get() = sp.getString("subLang", "")!!; set(v) = sp.edit().putString("subLang", v).apply()
}
