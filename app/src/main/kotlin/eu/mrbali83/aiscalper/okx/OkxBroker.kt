package eu.mrbali83.aiscalper.okx

import eu.mrbali83.aiscalper.core.execution.Balance
import eu.mrbali83.aiscalper.core.execution.Broker
import eu.mrbali83.aiscalper.core.execution.OrderAck
import eu.mrbali83.aiscalper.core.execution.OrderRequest
import eu.mrbali83.aiscalper.core.execution.OrderStatus
import eu.mrbali83.aiscalper.core.execution.OrderType
import eu.mrbali83.aiscalper.core.execution.ProtectionAck
import eu.mrbali83.aiscalper.core.execution.ProtectionStatus
import eu.mrbali83.aiscalper.core.model.InstrumentSpec
import eu.mrbali83.aiscalper.core.model.Precision
import eu.mrbali83.aiscalper.core.model.Side
import eu.mrbali83.aiscalper.core.model.TradingMode
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

data class PendingAlgo(val instId: String, val algoId: String, val clientId: String?)

/**
 * OKX spot broker (cash mode, no leverage). Stop-loss and take-profit live on the exchange as an
 * OCO algo order, so positions stay protected even if the phone loses power or connection.
 */
class OkxBroker(val rest: OkxRest, override val mode: TradingMode) : Broker {
    override val supportsExchangeProtection: Boolean = true

    override suspend fun placeOrder(req: OrderRequest): OrderAck {
        val body = JSONObject()
            .put("instId", req.instId)
            .put("tdMode", "cash")
            .put("side", if (req.side == Side.BUY) "buy" else "sell")
            .put("clOrdId", req.clientOrderId)
            .put("sz", Precision.plain(req.qty))
        when (req.type) {
            OrderType.MARKET -> {
                body.put("ordType", "market")
                if (req.side == Side.BUY) body.put("tgtCcy", "base_ccy") // size in coins, not USDT
            }
            OrderType.LIMIT -> {
                body.put("ordType", "limit")
                body.put("px", Precision.plain(req.price ?: throw IllegalArgumentException("limit price")))
            }
        }
        return try {
            val d = rest.privatePost("/api/v5/trade/order", body.toString()).optJSONObject(0)
            val sCode = d?.optString("sCode") ?: "0"
            if (sCode == "0") OrderAck(true, d?.optString("ordId")?.ifBlank { null }, req.clientOrderId)
            else OrderAck(false, null, req.clientOrderId, "$sCode ${d?.optString("sMsg").orEmpty()}")
        } catch (e: OkxApiException) {
            // A non-JSON gateway error is ambiguous: let the executor look the order up by clOrdId.
            if (e.code.startsWith("HTTP")) throw IOException(e.message)
            OrderAck(false, null, req.clientOrderId, "${e.code} ${e.message}")
        }
    }

    override suspend fun getOrder(instId: String, orderId: String?, clientOrderId: String?): OrderStatus? {
        val p = mutableMapOf("instId" to instId)
        when {
            orderId != null -> p["ordId"] = orderId
            clientOrderId != null -> p["clOrdId"] = clientOrderId
            else -> return null
        }
        return try {
            rest.privateGet("/api/v5/trade/order", p).optJSONObject(0)?.let { OkxParsers.order(it) }
        } catch (e: OkxApiException) {
            if (e.code == "51603") null else throw e // 51603 = order does not exist
        }
    }

    override suspend fun cancelOrder(instId: String, orderId: String): Boolean = try {
        val d = rest.privatePost("/api/v5/trade/cancel-order", JSONObject().put("instId", instId).put("ordId", orderId).toString()).optJSONObject(0)
        d?.optString("sCode") == "0"
    } catch (e: OkxApiException) {
        false
    }

    override suspend fun placeProtection(instId: String, qty: Double, stop: Double, takeProfit: Double, clientId: String): ProtectionAck {
        val body = JSONObject()
            .put("instId", instId)
            .put("tdMode", "cash")
            .put("side", "sell")
            .put("ordType", "oco")
            .put("sz", Precision.plain(qty))
            .put("tpTriggerPx", Precision.plain(takeProfit))
            .put("tpOrdPx", "-1")
            .put("slTriggerPx", Precision.plain(stop))
            .put("slOrdPx", "-1")
            .put("algoClOrdId", clientId)
        return try {
            val d = rest.privatePost("/api/v5/trade/order-algo", body.toString()).optJSONObject(0)
            if (d?.optString("sCode") == "0") ProtectionAck(true, d.optString("algoId"))
            else ProtectionAck(false, null, "${d?.optString("sCode")} ${d?.optString("sMsg")}")
        } catch (e: OkxApiException) {
            ProtectionAck(false, null, "${e.code} ${e.message}")
        } catch (e: IOException) {
            // It may have been placed: look it up by our client id before giving up.
            val found = runCatching { findProtection(clientId) }.getOrNull()
            if (found != null) ProtectionAck(true, found) else ProtectionAck(false, null, "Network error: ${e.message}")
        }
    }

    private suspend fun findProtection(clientId: String): String? =
        rest.privateGet("/api/v5/trade/order-algo", mapOf("algoClOrdId" to clientId)).optJSONObject(0)
            ?.takeIf { OkxParsers.protection(it).state == eu.mrbali83.aiscalper.core.execution.ProtectionState.ACTIVE }
            ?.optString("algoId")?.ifBlank { null }

    override suspend fun amendProtectionStop(instId: String, protectionId: String, newStop: Double): Boolean = try {
        val body = JSONObject()
            .put("instId", instId)
            .put("algoId", protectionId)
            .put("newSlTriggerPx", Precision.plain(newStop))
            .put("newSlOrdPx", "-1")
        rest.privatePost("/api/v5/trade/amend-algos", body.toString()).optJSONObject(0)?.optString("sCode") == "0"
    } catch (e: Exception) {
        false
    }

    override suspend fun cancelProtection(instId: String, protectionId: String): Boolean = try {
        val body = JSONArray().put(JSONObject().put("instId", instId).put("algoId", protectionId))
        rest.privatePost("/api/v5/trade/cancel-algos", body.toString()).optJSONObject(0)?.optString("sCode") == "0"
    } catch (e: Exception) {
        false
    }

    override suspend fun getProtection(instId: String, protectionId: String): ProtectionStatus? = try {
        rest.privateGet("/api/v5/trade/order-algo", mapOf("algoId" to protectionId)).optJSONObject(0)?.let { OkxParsers.protection(it) }
    } catch (e: OkxApiException) {
        null
    }

    override suspend fun balances(): Map<String, Balance> = OkxParsers.balances(rest.privateGet("/api/v5/account/balance"))

    override suspend fun openOrders(instIds: List<String>): List<OrderStatus> {
        val arr = rest.privateGet("/api/v5/trade/orders-pending", mapOf("instType" to "SPOT"))
        val out = ArrayList<OrderStatus>()
        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { o -> OkxParsers.order(o).takeIf { it.instId in instIds }?.let { out += it } }
        return out
    }

    suspend fun pendingAlgos(): List<PendingAlgo> {
        val arr = rest.privateGet("/api/v5/trade/orders-algo-pending", mapOf("ordType" to "oco", "instType" to "SPOT"))
        val out = ArrayList<PendingAlgo>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out += PendingAlgo(o.optString("instId"), o.optString("algoId"), o.optString("algoClOrdId").ifBlank { null })
        }
        return out
    }

    suspend fun instrument(instId: String): InstrumentSpec? =
        rest.publicGet("/api/v5/public/instruments", mapOf("instType" to "SPOT", "instId" to instId)).optJSONObject(0)?.let { OkxParsers.instrument(it) }

    /** Maker/taker fee in % (positive = cost). */
    suspend fun feeRates(instId: String): Pair<Double, Double>? {
        val d = rest.privateGet("/api/v5/account/trade-fee", mapOf("instType" to "SPOT", "instId" to instId)).optJSONObject(0) ?: return null
        val maker = -OkxParsers.num(d.optString("maker")) * 100.0
        val taker = -OkxParsers.num(d.optString("taker")) * 100.0
        return if (taker > 0) maker to taker else null
    }
}
