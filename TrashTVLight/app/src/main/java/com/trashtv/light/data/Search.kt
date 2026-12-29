package com.trashtv.light.data

import java.text.Normalizer

/** Recherche tolérante : sans accents ni ponctuation, mots dans n'importe quel ordre, « & » = « and » = « et ». */
object Search {
    private val marks = Regex("\\p{Mn}+")
    private val apart = Regex("[^\\p{L}\\p{N}]+")
    private val links = setOf("and", "et")

    class Entry(val item: Item) {
        val text = norm(item.name)
        val glued = text.replace(" ", "")   // « spiderman » trouve « Spider-Man »
    }

    fun norm(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(marks, "").lowercase().replace(apart, " ").trim()

    fun words(q: String): List<String> {
        val all = norm(q).split(' ').filter { it.isNotEmpty() }
        return all.filter { it !in links }.ifEmpty { all }
    }

    private fun Entry.has(w: String): Boolean {
        if (w in text || w in glued) return true
        // pluriel en trop : « keys » trouve « key »
        return w.length > 3 && w.endsWith('s') && w.dropLast(1).let { it in text || it in glued }
    }

    /** Titres contenant tous les mots ; à défaut, ceux qui en contiennent le plus. */
    fun find(index: List<Entry>, q: String, max: Int = 300): List<Item> {
        val w = words(q)
        if (w.isEmpty()) return emptyList()
        var best = 1
        val out = ArrayList<Item>()
        for (e in index) {
            val n = w.count { e.has(it) }
            if (n < best) continue
            if (n > best) { best = n; out.clear() }
            if (out.size < max) out += e.item
        }
        return out
    }
}
