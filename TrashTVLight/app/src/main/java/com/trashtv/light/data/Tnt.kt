package com.trashtv.light.data

import java.text.Normalizer

/** Numéros de la TNT française (numérotation Arcom du 6 juin 2025), retrouvés d'après le nom de la chaîne. */
object Tnt {
    private val numbers: Map<String, Int> = listOf(
        "TF1", "FRANCE2", "FRANCE3", "FRANCE4", "FRANCE5", "M6", "ARTE", "LCP|PUBLICSENAT|LCPPUBLICSENAT", "W9", "TMC",
        "TFX", "GULLI", "BFMTV", "CNEWS", "LCI", "FRANCEINFO", "CSTAR", "T18", "NOVO19", "TF1SERIESFILMS",
        "LEQUIPE|LACHAINELEQUIPE", "6TER", "RMCSTORY", "RMCDECOUVERTE", "RMCLIFE|CHERIE25",
    ).flatMapIndexed { i, names -> names.split('|').map { it to i + 1 } }.toMap()

    private val country = Regex("^\\W*([A-Z]{2,3})\\s*[|:\\]]")
    private val prefix = Regex("^\\W*FR\\s*([|:\\]]|- )")
    private val noise = Regex("\\([^)]*\\)|\\b(SD|HD|FHD|UHD|4K|HDR|HEVC|H265)\\b")

    /** null pour une chaîne hors TNT, étrangère ou régionale. */
    fun number(name: String): Int? {
        var n = Normalizer.normalize(name, Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").uppercase()
        country.find(n)?.let { if (it.groupValues[1] != "FR") return null }
        n = n.replace(prefix, "").replace(noise, "")
        return numbers[n.filter { it.isLetterOrDigit() }]
    }

    /** Numéro à afficher : TNT si connue, sinon celui du fournisseur, sauf s'il se confond avec la TNT. */
    fun dial(i: Item): Int? = number(i.name) ?: i.num.takeIf { it > 25 }
}
