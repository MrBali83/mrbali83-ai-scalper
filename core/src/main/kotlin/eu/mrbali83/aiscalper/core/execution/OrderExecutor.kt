package eu.mrbali83.aiscalper.core.execution

import eu.mrbali83.aiscalper.core.model.Side
import kotlinx.coroutines.delay

enum class FillOutcome { FILLED, PARTIAL, NOT_FILLED, REJECTED, UNKNOWN }

data class VerifiedFill(
    val outcome: FillOutcome,
    val status: OrderStatus?,
    val filledQty: Double,
    val avgPrice: Double,
    /** Fee converted to quote currency (positive = cost). */
    val feeQuote: Double,
    /** Base quantity actually received (BUY, after base-currency fee) or sold (SELL). */
    val netBaseQty: Double,
    val message: String,
) {
    val hasFill: Boolean get() = filledQty > 0.0
}

/**
 * Places an order and VERIFIES it. An accepted API request is never treated as an execution:
 * the order is polled until a terminal state; on timeout the remainder is cancelled and the final
 * filled quantity is re-read. Network errors trigger a lookup by client order id so an order that
 * did reach the exchange is never duplicated or forgotten.
 */
class OrderExecutor(
    private val broker: Broker,
    private val pollMs: Long = 400,
    private val marketTimeoutMs: Long = 10_000,
    private val limitTimeoutMs: Long = 20_000,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
) {

    suspend fun execute(req: OrderRequest, baseCcy: String): VerifiedFill {
        val ack: OrderAck? = try {
            broker.placeOrder(req)
        } catch (e: Exception) {
            null
        }
        if (ack != null && !ack.accepted) {
            return VerifiedFill(FillOutcome.REJECTED, null, 0.0, 0.0, 0.0, 0.0, ack.error ?: "Order rejected")
        }
        val orderId = ack?.orderId
        val timeout = if (req.type == OrderType.MARKET) marketTimeoutMs else limitTimeoutMs
        val deadline = clock() + timeout
        var last: OrderStatus? = null
        var misses = 0
        while (clock() < deadline) {
            val st = safeGet(req.instId, orderId ?: last?.orderId, req.clientOrderId)
            if (st != null) {
                last = st
                if (st.state == OrderState.FILLED || st.state == OrderState.CANCELED || st.state == OrderState.REJECTED) break
            } else {
                misses++
                // Placement threw and the exchange has no record after several lookups: nothing was placed.
                if (ack == null && misses >= 5) {
                    return VerifiedFill(FillOutcome.UNKNOWN, null, 0.0, 0.0, 0.0, 0.0, "Order not found after network error — reconcile before trading")
                }
            }
            sleeper(pollMs)
        }
        val current = last ?: return VerifiedFill(
            FillOutcome.UNKNOWN, null, 0.0, 0.0, 0.0, 0.0, "Order status could not be verified",
        )
        var final: OrderStatus = current
        if (final.state == OrderState.LIVE || final.state == OrderState.PARTIALLY_FILLED || final.state == OrderState.UNKNOWN) {
            try { broker.cancelOrder(req.instId, final.orderId) } catch (_: Exception) { }
            for (attempt in 0 until 8) {
                val st = safeGet(req.instId, final.orderId, req.clientOrderId)
                if (st != null) {
                    final = st
                    if (st.state != OrderState.LIVE && st.state != OrderState.PARTIALLY_FILLED && st.state != OrderState.UNKNOWN) break
                }
                sleeper(pollMs)
            }
            if (final.state == OrderState.LIVE || final.state == OrderState.PARTIALLY_FILLED || final.state == OrderState.UNKNOWN) {
                return toFill(final, req, baseCcy, FillOutcome.UNKNOWN, "Order still open after cancel — reconcile required")
            }
        }
        val outcome = when {
            final.filledQty <= 0.0 && final.state == OrderState.REJECTED -> FillOutcome.REJECTED
            final.filledQty <= 0.0 -> FillOutcome.NOT_FILLED
            final.filledQty >= req.qty * 0.999 -> FillOutcome.FILLED
            else -> FillOutcome.PARTIAL
        }
        return toFill(final, req, baseCcy, outcome, "Verified ${final.state.name.lowercase()}")
    }

    private suspend fun safeGet(instId: String, orderId: String?, clientOrderId: String?): OrderStatus? = try {
        broker.getOrder(instId, orderId, clientOrderId)
    } catch (e: Exception) {
        null
    }

    private fun toFill(st: OrderStatus, req: OrderRequest, baseCcy: String, outcome: FillOutcome, msg: String): VerifiedFill {
        val feeInBase = st.feeCcy.equals(baseCcy, ignoreCase = true)
        val feeQuote = if (feeInBase) st.fee * st.avgPrice else st.fee
        val net = if (req.side == Side.BUY && feeInBase) (st.filledQty - st.fee).coerceAtLeast(0.0) else st.filledQty
        return VerifiedFill(outcome, st, st.filledQty, st.avgPrice, feeQuote, net, msg)
    }
}
