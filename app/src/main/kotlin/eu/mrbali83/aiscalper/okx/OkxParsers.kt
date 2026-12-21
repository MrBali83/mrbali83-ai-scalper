package eu.mrbali83.aiscalper.okx

import eu.mrbali83.aiscalper.core.execution.Balance
import eu.mrbali83.aiscalper.core.execution.OrderState
import eu.mrbali83.aiscalper.core.execution.OrderStatus
import eu.mrbali83.aiscalper.core.execution.ProtectionState
import eu.mrbali83.aiscalper.core.execution.ProtectionStatus
import eu.mrbali83.aiscalper.core.model.Candle
import eu.mrbali83.aiscalper.core.model.InstrumentSpec
import eu.mrbali83.aiscalper.core.model.OrderBookTop
import eu.mrbali83.aiscalper.core.model.Side
import org.json.JSONArray
import org.json.JSONObject

/** Defensive parsing of OKX payloads: invalid numbers are rejected instead of trusted. */
object OkxParsers {

    fun num(s: String?): Double = s?.toDoubleOrNull()?.takeIf { !it.isNaN() && !it.isInfinite() } ?: 0.0

    /** Candle row: [ts, o, h, l, c, vol, volCcy, volCcyQuote, confirm]. */
    fun candleRow(row: JSONArray): Candle? {
        val ts = row.optString(0).toLongOrNull() ?: return null
        val o = num(row.optString(1))
        val h = num(row.optString(2))
        val l = num(row.optString(3))
        val c = num(row.optString(4))
        if (o <= 0 || h <= 0 || l <= 0 || c <= 0 || h < l) return null
        val confirmed = row.length() < 9 || row.optString(8, "1") == "1"
        return Candle(ts, o, h, l, c, num(row.optString(5)), confirmed)
    }

    /** OKX returns newest first; we return oldest first. */
    fun candles(arr: JSONArray): List<Candle> {
        val out = ArrayList<Candle>(arr.length())
        for (i in 0 until arr.length()) arr.optJSONArray(i)?.let { r -> candleRow(r)?.let { out += it } }
        return out.sortedBy { it.openTime }
    }

    fun instrument(o: JSONObject): InstrumentSpec? {
        val id = o.optString("instId").ifBlank { return null }
        val lot = num(o.optString("lotSz"))
        val min = num(o.optString("minSz"))
        val tick = num(o.optString("tickSz"))
        if (lot <= 0 || tick <= 0) return null
        return InstrumentSpec(id, o.optString("baseCcy"), o.optString("quoteCcy"), lot, min, tick)
    }

    fun book(o: JSONObject, ts: Long): OrderBookTop? {
        val asks = o.optJSONArray("asks") ?: return null
        val bids = o.optJSONArray("bids") ?: return null
        if (asks.length() == 0 || bids.length() == 0) return null
        fun depth(a: JSONArray): Double {
            var d = 0.0
            for (i in 0 until a.length()) {
                val lvl = a.optJSONArray(i) ?: continue
                d += num(lvl.optString(0)) * num(lvl.optString(1))
            }
            return d
        }
        val bestAsk = num(asks.optJSONArray(0)?.optString(0))
        val bestBid = num(bids.optJSONArray(0)?.optString(0))
        if (bestAsk <= 0 || bestBid <= 0) return null
        return OrderBookTop(bestBid, bestAsk, depth(bids), depth(asks), o.optString("ts").toLongOrNull() ?: ts)
    }

    fun order(o: JSONObject): OrderStatus {
        val state = when (o.optString("state")) {
            "live" -> OrderState.LIVE
            "partially_filled" -> OrderState.PARTIALLY_FILLED
            "filled" -> OrderState.FILLED
            "canceled", "mmp_canceled" -> OrderState.CANCELED
            else -> OrderState.UNKNOWN
        }
        // OKX: negative fee = charged, positive = rebate. We store cost as positive.
        val fee = -num(o.optString("fee"))
        return OrderStatus(
            orderId = o.optString("ordId"),
            clientOrderId = o.optString("clOrdId").ifBlank { null },
            instId = o.optString("instId"),
            side = if (o.optString("side") == "sell") Side.SELL else Side.BUY,
            state = state,
            filledQty = num(o.optString("accFillSz")),
            avgPrice = num(o.optString("avgPx")),
            fee = fee,
            feeCcy = o.optString("feeCcy"),
            updatedAt = o.optString("uTime").toLongOrNull() ?: System.currentTimeMillis(),
        )
    }

    fun protection(o: JSONObject): ProtectionStatus {
        val st = when (o.optString("state")) {
            "live", "pause" -> ProtectionState.ACTIVE
            "effective", "partially_effective" -> when (o.optString("actualSide")) {
                "tp" -> ProtectionState.TRIGGERED_TP
                "sl" -> ProtectionState.TRIGGERED_SL
                else -> ProtectionState.TRIGGERED
            }
            "canceled" -> ProtectionState.CANCELED
            "order_failed" -> ProtectionState.FAILED
            else -> ProtectionState.UNKNOWN
        }
        val ids = o.optJSONArray("ordIdList")
        val trig = ids?.optString(0)?.ifBlank { null } ?: o.optString("ordId").ifBlank { null }
        return ProtectionStatus(st, trig)
    }

    fun balances(arr: JSONArray): Map<String, Balance> {
        val details = arr.optJSONObject(0)?.optJSONArray("details") ?: return emptyMap()
        val out = HashMap<String, Balance>()
        for (i in 0 until details.length()) {
            val d = details.optJSONObject(i) ?: continue
            val ccy = d.optString("ccy")
            if (ccy.isBlank()) continue
            val avail = num(d.optString("availBal"))
            val eq = num(d.optString("eq")).takeIf { it > 0 } ?: num(d.optString("cashBal"))
            out[ccy] = Balance(ccy, avail, maxOf(eq, avail))
        }
        return out
    }
}
