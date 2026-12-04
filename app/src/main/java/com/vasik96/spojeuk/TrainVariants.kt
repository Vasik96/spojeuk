package com.vasik96.spojeuk

/**
 * Linka vlaku z čísla vlaku (stejné pravidlo jako train-line.js na webu).
 *
 * Varianty vlaku (výluky, NAD, změněné trasy) mají k číslu přičteno 100 000, 200 000… (R 101322 je vlak 1322 = R14).
 * V jízdním řádu pak často nemají linku, jen surové označení "R 300941 (NAD)"; linka se vezme z původního čísla.
 */
object TrainVariants {
    private val NAD = Regex("""\s*\(NAD\)\s*$""", RegexOption.IGNORE_CASE)
    private val DIGITS3 = Regex("""\d{3,}""")

    /** Číslo vlaku bez úvodních nul. */
    fun trainNo(num: String): String = num.trim().trimStart('0')

    /** Původní číslo varianty (101322 → 1322), jinak null. */
    fun baseTrainNo(num: String): String? {
        val n = trainNo(num)
        if (n.length <= 5 || !n.all { it in '0'..'9' }) return null
        val b = (n.toLongOrNull() ?: return null) % 100_000
        return if (b == 0L) null else b.toString()
    }

    /** Je "linka" jen druh + číslo vlaku ("Os 6805", "R 300941 (NAD)"), ne skutečná linka (R14, S1, U5)? */
    fun isRaw(line: String?): Boolean {
        val l = (line ?: "").replace(NAD, "").trim()
        return l.isEmpty() || l == "?" || DIGITS3.containsMatchIn(l)
    }

    /**
     * Skutečná linka vlaku: vlastní, pokud ji má; jinak linka původního čísla varianty (s "(NAD)", když jde o NAD).
     * [lookup]: číslo vlaku → linka (stačí první skutečná).
     */
    fun resolve(line: String, num: String, lookup: (String) -> String?): String {
        if (!isRaw(line)) return line
        val base = baseTrainNo(num) ?: return line
        val bl = lookup(base)?.takeUnless { isRaw(it) } ?: return line
        val plain = bl.replace(NAD, "").trim()
        return if (NAD.containsMatchIn(line)) "$plain (NAD)" else plain
    }

    /** Linka vlaku [num] podle [lookup] (číslo → linka); varianta bez linky dostane linku původního čísla. */
    fun lineFor(num: String, lookup: (String) -> String?): String? {
        val n = trainNo(num)
        if (n.isEmpty()) return null
        val own = lookup(n)
        val l = resolve(own ?: "", n, lookup)
        return if (!isRaw(l)) l else own
    }
}
