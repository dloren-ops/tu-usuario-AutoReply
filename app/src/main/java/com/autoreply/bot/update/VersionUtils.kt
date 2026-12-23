package com.autoreply.bot.update

/**
 * Comparacion de versiones tipo "1.2.3" sin dependencias externas.
 */
object VersionUtils {

    /** Quita prefijos como "v" y espacios. */
    fun normalize(version: String): String =
        version.trim().removePrefix("v").removePrefix("V").trim()

    /**
     * Devuelve true si [remote] es estrictamente mayor que [current].
     * Compara numericamente segmento a segmento (1.10 > 1.9).
     */
    fun isNewer(remote: String, current: String): Boolean = compare(remote, current) > 0

    /** Compara dos versiones: negativo si a < b, 0 si iguales, positivo si a > b. */
    fun compare(a: String, b: String): Int {
        val r = parse(normalize(a))
        val c = parse(normalize(b))
        val max = maxOf(r.size, c.size)
        for (i in 0 until max) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv.compareTo(cv)
        }
        return 0
    }

    /**
     * Saca la version de un tag de GitHub: "v2.3" -> "2.3",
     * "prueba-pr2-v2.2.22" -> "2.2.22" (versiones de prueba).
     */
    fun fromTag(tag: String): String {
        val clean = tag.trim()
        return Regex("""(\d+(\.\d+)*)$""").find(clean)?.value ?: normalize(clean)
    }

    /** De varias versiones disponibles, devuelve la mas nueva (o null si no hay). */
    fun <T> newest(items: List<T>, version: (T) -> String): T? =
        items.maxWithOrNull { a, b -> compare(version(a), version(b)) }

    private fun parse(version: String): List<Int> =
        version.split(".", "-", "_")
            .mapNotNull { part -> part.takeWhile { it.isDigit() }.toIntOrNull() }
}
