package eu.mrbali83.aiscalper.core.indicators

import kotlin.math.abs

data class Level(val price: Double, val touches: Int)

/**
 * Support / resistance from confirmed pivot highs and lows, clustered by price.
 * A pivot at bar j is only "confirmed" once k bars to its right exist (j + k <= upTo),
 * which keeps this causal for backtests.
 */
object SupportResistance {

    fun pivotHighs(h: DoubleArray, upTo: Int, k: Int = 3, lookback: Int = 300): List<Pair<Int, Double>> {
        val out = ArrayList<Pair<Int, Double>>()
        val start = maxOf(k, upTo - lookback)
        for (j in start..upTo - k) {
            if (j - k < 0 || j + k >= h.size) continue
            var isPivot = true
            for (x in j - k..j + k) if (x != j && h[x] > h[j]) { isPivot = false; break }
            if (isPivot) out.add(j to h[j])
        }
        return out
    }

    fun pivotLows(l: DoubleArray, upTo: Int, k: Int = 3, lookback: Int = 300): List<Pair<Int, Double>> {
        val out = ArrayList<Pair<Int, Double>>()
        val start = maxOf(k, upTo - lookback)
        for (j in start..upTo - k) {
            if (j - k < 0 || j + k >= l.size) continue
            var isPivot = true
            for (x in j - k..j + k) if (x != j && l[x] < l[j]) { isPivot = false; break }
            if (isPivot) out.add(j to l[j])
        }
        return out
    }

    /** Cluster pivot prices that lie within tolerancePct of each other. */
    fun levels(h: DoubleArray, l: DoubleArray, upTo: Int, k: Int = 3, tolerancePct: Double = 0.15, lookback: Int = 300): List<Level> {
        val prices = (pivotHighs(h, upTo, k, lookback) + pivotLows(l, upTo, k, lookback)).map { it.second }.sorted()
        val out = ArrayList<Level>()
        var clusterSum = 0.0
        var clusterCount = 0
        for (p in prices) {
            if (clusterCount == 0) { clusterSum = p; clusterCount = 1; continue }
            val mean = clusterSum / clusterCount
            if (abs(p - mean) / mean * 100.0 <= tolerancePct) {
                clusterSum += p; clusterCount++
            } else {
                out.add(Level(mean, clusterCount))
                clusterSum = p; clusterCount = 1
            }
        }
        if (clusterCount > 0) out.add(Level(clusterSum / clusterCount, clusterCount))
        return out
    }

    /** Nearest support below and resistance above the price. */
    fun nearest(levels: List<Level>, price: Double): Pair<Double?, Double?> {
        val support = levels.filter { it.price < price }.maxByOrNull { it.price }?.price
        val resistance = levels.filter { it.price > price }.minByOrNull { it.price }?.price
        return support to resistance
    }
}
