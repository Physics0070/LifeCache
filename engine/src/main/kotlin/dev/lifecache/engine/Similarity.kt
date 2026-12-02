package dev.lifecache.engine

import kotlin.math.*

private val STOP = ("a an the and or of to in on at is are was were be for with from this that it we i you my our " +
    "your will has have had as by not but so if then than there here me us do did").split(" ").toSet()

fun tokens(s: String): List<String> =
    Regex("[\\p{L}\\p{N}]+").findAll(s.lowercase()).map { it.value }.filter { it.length > 1 && it !in STOP }.toList()

/** Capitalised words: a deliberately simple, explainable entity heuristic. */
fun entities(s: String): Set<String> =
    Regex("\\b\\p{Lu}[\\p{L}\\p{N}]+").findAll(s).map { it.value.lowercase() }.filter { it !in STOP }.toSet()

fun jaccard(a: Set<String>, b: Set<String>) =
    if (a.isEmpty() || b.isEmpty()) 0.0 else (a intersect b).size.toDouble() / (a union b).size

fun haversine(a: Geo, b: Geo): Double {
    val p1 = Math.toRadians(a.lat)
    val p2 = Math.toRadians(b.lat)
    val h = sin((p2 - p1) / 2).pow(2) + cos(p1) * cos(p2) * sin(Math.toRadians(b.lon - a.lon) / 2).pow(2)
    return 2 * 6_371_000.0 * asin(sqrt(h.coerceIn(0.0, 1.0)))
}

fun samePlace(a: String, b: String): Boolean {
    val x = tokens(a).toSet()
    val y = tokens(b).toSet()
    return x.isNotEmpty() && y.isNotEmpty() && (x.containsAll(y) || y.containsAll(x))
}

class TfIdf(docs: List<String>) {
    private val n = docs.size
    private val df = HashMap<String, Int>().also { m ->
        docs.forEach { d -> tokens(d).toSet().forEach { t -> m[t] = (m[t] ?: 0) + 1 } }
    }
    private val cache = HashMap<String, Map<String, Double>>()
    private fun vec(s: String) = cache.getOrPut(s) {
        tokens(s).groupingBy { it }.eachCount().mapValues { (t, c) -> c * (ln((n + 1.0) / ((df[t] ?: 0) + 1)) + 1) }
    }
    fun cosine(a: String, b: String): Double {
        val x = vec(a)
        val y = vec(b)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        val dot = x.entries.sumOf { (t, w) -> w * (y[t] ?: 0.0) }
        return dot / (sqrt(x.values.sumOf { it * it }) * sqrt(y.values.sumOf { it * it }))
    }
}
