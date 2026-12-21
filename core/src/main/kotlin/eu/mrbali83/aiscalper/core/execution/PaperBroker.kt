package eu.mrbali83.aiscalper.core.execution

import eu.mrbali83.aiscalper.core.model.OrderBookTop
import eu.mrbali83.aiscalper.core.model.Side
import eu.mrbali83.aiscalper.core.model.TradingMode

/**
 * Paper trading against LIVE market data: market orders fill at the current best ask/bid plus
 * slippage, limit orders rest until the book crosses them. Fees follow OKX spot conventions
 * (buy fee charged in the base coin, sell fee in USDT). Stops/targets are engine-managed.
 */
class PaperBroker(
    initialBalances: Map<String, Double>,
    private val fees: FeeModel,
    private val slippagePct: Double,
    private val bookSource: (String) -> OrderBookTop?,
    private val clock: () -> Long = System::currentTimeMillis,
) : Broker {
    override val mode: TradingMode = TradingMode.PAPER
    override val supportsExchangeProtection: Boolean = false

    private val lock = Any()
    private val bal = HashMap<String, Double>(initialBalances)
    private val orders = LinkedHashMap<String, OrderStatus>()
    private val byClient = HashMap<String, String>()
    private val resting = LinkedHashMap<String, OrderRequest>()
    private var seq = 0L

    override suspend fun placeOrder(req: OrderRequest): OrderAck = synchronized(lock) { placeLocked(req) }

    private fun placeLocked(req: OrderRequest): OrderAck {
        if (byClient.containsKey(req.clientOrderId)) {
            return OrderAck(false, byClient[req.clientOrderId], req.clientOrderId, "Duplicate client order id")
        }
        if (req.qty <= 0.0) return OrderAck(false, null, req.clientOrderId, "Invalid quantity")
        if (req.type == OrderType.LIMIT && req.price == null) return OrderAck(false, null, req.clientOrderId, "Limit price missing")
        val book = bookSource(req.instId) ?: return OrderAck(false, null, req.clientOrderId, "No market data")
        val id = "P" + (++seq)
        byClient[req.clientOrderId] = id
        when (req.type) {
            OrderType.MARKET -> {
                val px = if (req.side == Side.BUY) book.bestAsk * (1 + slippagePct / 100.0) else book.bestBid * (1 - slippagePct / 100.0)
                orders[id] = fill(req, id, px, maker = false)
            }
            OrderType.LIMIT -> {
                val limit = req.price!!
                val marketable = if (req.side == Side.BUY) limit >= book.bestAsk else limit <= book.bestBid
                if (marketable) {
                    val px = if (req.side == Side.BUY) minOf(limit, book.bestAsk) else maxOf(limit, book.bestBid)
                    orders[id] = fill(req, id, px, maker = false)
                } else {
                    orders[id] = OrderStatus(id, req.clientOrderId, req.instId, req.side, OrderState.LIVE, 0.0, 0.0, 0.0, quoteOf(req.instId), clock())
                    resting[id] = req
                }
            }
        }
        val st = orders[id]!!
        return if (st.state == OrderState.REJECTED) OrderAck(false, id, req.clientOrderId, "Insufficient balance")
        else OrderAck(true, id, req.clientOrderId)
    }

    private fun fill(req: OrderRequest, id: String, px: Double, maker: Boolean): OrderStatus {
        val base = baseOf(req.instId)
        val quote = quoteOf(req.instId)
        return if (req.side == Side.BUY) {
            val cost = req.qty * px
            if ((bal[quote] ?: 0.0) + 1e-9 < cost) {
                OrderStatus(id, req.clientOrderId, req.instId, req.side, OrderState.REJECTED, 0.0, 0.0, 0.0, quote, clock())
            } else {
                val feeBase = req.qty * (if (maker) fees.makerPct else fees.takerPct) / 100.0
                bal[quote] = (bal[quote] ?: 0.0) - cost
                bal[base] = (bal[base] ?: 0.0) + req.qty - feeBase
                OrderStatus(id, req.clientOrderId, req.instId, req.side, OrderState.FILLED, req.qty, px, feeBase, base, clock())
            }
        } else {
            val have = bal[base] ?: 0.0
            if (have + 1e-12 < req.qty) {
                OrderStatus(id, req.clientOrderId, req.instId, req.side, OrderState.REJECTED, 0.0, 0.0, 0.0, quote, clock())
            } else {
                val proceeds = req.qty * px
                val fee = fees.fee(proceeds, maker)
                bal[base] = (have - req.qty).coerceAtLeast(0.0)
                bal[quote] = (bal[quote] ?: 0.0) + proceeds - fee
                OrderStatus(id, req.clientOrderId, req.instId, req.side, OrderState.FILLED, req.qty, px, fee, quote, clock())
            }
        }
    }

    /** Feed live book updates so resting limit orders can fill (maker fee). */
    fun onBook(instId: String, book: OrderBookTop) = synchronized(lock) {
        val done = ArrayList<String>()
        for ((id, req) in resting) {
            if (req.instId != instId) continue
            val limit = req.price ?: continue
            val crossed = if (req.side == Side.BUY) book.bestAsk <= limit else book.bestBid >= limit
            if (crossed) {
                orders[id] = fill(req, id, limit, maker = true)
                done += id
            }
        }
        done.forEach { resting.remove(it) }
    }

    override suspend fun getOrder(instId: String, orderId: String?, clientOrderId: String?): OrderStatus? = synchronized(lock) {
        val id = orderId ?: clientOrderId?.let { byClient[it] }
        id?.let { orders[it] }
    }

    override suspend fun cancelOrder(instId: String, orderId: String): Boolean = synchronized(lock) {
        resting.remove(orderId) ?: return@synchronized false
        val st = orders[orderId] ?: return@synchronized false
        orders[orderId] = st.copy(state = OrderState.CANCELED, updatedAt = clock())
        true
    }

    override suspend fun placeProtection(instId: String, qty: Double, stop: Double, takeProfit: Double, clientId: String): ProtectionAck =
        ProtectionAck(false, null, "Paper mode: stops are engine-managed")

    override suspend fun amendProtectionStop(instId: String, protectionId: String, newStop: Double): Boolean = false
    override suspend fun cancelProtection(instId: String, protectionId: String): Boolean = true
    override suspend fun getProtection(instId: String, protectionId: String): ProtectionStatus? = null

    override suspend fun balances(): Map<String, Balance> = synchronized(lock) {
        bal.mapValues { (k, v) -> Balance(k, v, v) }
    }

    override suspend fun openOrders(instIds: List<String>): List<OrderStatus> = synchronized(lock) {
        resting.keys.mapNotNull { orders[it] }.filter { it.instId in instIds }
    }

    fun snapshotBalances(): Map<String, Double> = synchronized(lock) { HashMap(bal) }

    fun reset(capital: Double, quote: String = "USDT") = synchronized(lock) {
        bal.clear(); orders.clear(); byClient.clear(); resting.clear()
        bal[quote] = capital
    }

    companion object {
        fun baseOf(instId: String) = instId.substringBefore('-')
        fun quoteOf(instId: String) = instId.substringAfter('-', "USDT")
    }
}
