package eu.mrbali83.aiscalper.core

import eu.mrbali83.aiscalper.core.execution.Balance
import eu.mrbali83.aiscalper.core.execution.Broker
import eu.mrbali83.aiscalper.core.execution.ClientOrderIdGenerator
import eu.mrbali83.aiscalper.core.execution.ExecEvent
import eu.mrbali83.aiscalper.core.execution.ExecState
import eu.mrbali83.aiscalper.core.execution.ExecutionStateMachine
import eu.mrbali83.aiscalper.core.execution.FeeModel
import eu.mrbali83.aiscalper.core.execution.FillOutcome
import eu.mrbali83.aiscalper.core.execution.OrderAck
import eu.mrbali83.aiscalper.core.execution.OrderExecutor
import eu.mrbali83.aiscalper.core.execution.OrderRequest
import eu.mrbali83.aiscalper.core.execution.OrderState
import eu.mrbali83.aiscalper.core.execution.OrderStatus
import eu.mrbali83.aiscalper.core.execution.OrderType
import eu.mrbali83.aiscalper.core.execution.PaperBroker
import eu.mrbali83.aiscalper.core.execution.ProtectionAck
import eu.mrbali83.aiscalper.core.execution.ProtectionStatus
import eu.mrbali83.aiscalper.core.model.OrderBookTop
import eu.mrbali83.aiscalper.core.model.Side
import eu.mrbali83.aiscalper.core.model.TradingMode
import kotlinx.coroutines.runBlocking
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ExecutionTest {

    /** Scripted exchange: returns a sequence of statuses for getOrder; records cancels. */
    private class FakeBroker(
        val ack: () -> OrderAck,
        val statuses: MutableList<OrderStatus?>,
        val afterCancel: OrderStatus? = null,
    ) : Broker {
        override val mode = TradingMode.DEMO
        override val supportsExchangeProtection = true
        var cancels = 0
        var placed = 0
        override suspend fun placeOrder(req: OrderRequest): OrderAck { placed++; return ack() }
        override suspend fun getOrder(instId: String, orderId: String?, clientOrderId: String?): OrderStatus? =
            if (cancels > 0 && afterCancel != null) afterCancel else if (statuses.size > 1) statuses.removeAt(0) else statuses.firstOrNull()
        override suspend fun cancelOrder(instId: String, orderId: String): Boolean { cancels++; return true }
        override suspend fun placeProtection(instId: String, qty: Double, stop: Double, takeProfit: Double, clientId: String) = ProtectionAck(true, "algo1")
        override suspend fun amendProtectionStop(instId: String, protectionId: String, newStop: Double) = true
        override suspend fun cancelProtection(instId: String, protectionId: String) = true
        override suspend fun getProtection(instId: String, protectionId: String): ProtectionStatus? = null
        override suspend fun balances(): Map<String, Balance> = emptyMap()
        override suspend fun openOrders(instIds: List<String>): List<OrderStatus> = emptyList()
    }

    private fun st(state: OrderState, filled: Double, fee: Double = 0.0, feeCcy: String = "BTC") =
        OrderStatus("o1", "c1", "BTC-USDT", Side.BUY, state, filled, 50_000.0, fee, feeCcy, 0)

    private var now = 0L
    private fun executor(b: Broker) = OrderExecutor(b, pollMs = 100, marketTimeoutMs = 1_000, limitTimeoutMs = 1_000, clock = { now }, sleeper = { now += it })
    private val req = OrderRequest("BTC-USDT", Side.BUY, OrderType.MARKET, 0.01, null, "c1")

    @Test
    fun filledOrderIsVerifiedAndFeeHandled() = runBlocking {
        val b = FakeBroker({ OrderAck(true, "o1", "c1") }, mutableListOf(st(OrderState.LIVE, 0.0), st(OrderState.FILLED, 0.01, 0.00001)))
        val f = executor(b).execute(req, "BTC")
        assertEquals(FillOutcome.FILLED, f.outcome)
        assertEquals(0.00999, f.netBaseQty, 1e-12) // base fee deducted
        assertEquals(0.5, f.feeQuote, 1e-9) // 0.00001 BTC x 50 000
    }

    @Test
    fun acceptedRequestIsNotAssumedExecuted() = runBlocking {
        val b = FakeBroker({ OrderAck(true, "o1", "c1") }, mutableListOf(st(OrderState.LIVE, 0.0)), afterCancel = st(OrderState.CANCELED, 0.0))
        val f = executor(b).execute(req, "BTC")
        assertEquals(FillOutcome.NOT_FILLED, f.outcome)
        assertEquals(1, b.cancels, "stale order must be cancelled")
        assertFalse(f.hasFill)
    }

    @Test
    fun partialFillCancelsRemainder() = runBlocking {
        val b = FakeBroker({ OrderAck(true, "o1", "c1") }, mutableListOf(st(OrderState.PARTIALLY_FILLED, 0.004)), afterCancel = st(OrderState.CANCELED, 0.004))
        val f = executor(b).execute(req, "BTC")
        assertEquals(FillOutcome.PARTIAL, f.outcome)
        assertEquals(0.004, f.filledQty, 1e-12)
        assertEquals(1, b.cancels)
    }

    @Test
    fun rejectedOrder() = runBlocking {
        val b = FakeBroker({ OrderAck(false, null, "c1", "51008 insufficient balance") }, mutableListOf(null))
        val f = executor(b).execute(req, "BTC")
        assertEquals(FillOutcome.REJECTED, f.outcome)
        assertTrue(f.message.contains("insufficient"))
    }

    @Test
    fun networkErrorLooksUpOrderInsteadOfDuplicating() = runBlocking {
        val b = FakeBroker({ throw java.io.IOException("timeout") }, mutableListOf(st(OrderState.FILLED, 0.01, 0.00001)))
        val f = executor(b).execute(req, "BTC")
        assertEquals(FillOutcome.FILLED, f.outcome)
        assertEquals(1, b.placed, "order is never re-sent")
    }

    @Test
    fun networkErrorWithNoOrderIsUnknown() = runBlocking {
        val b = FakeBroker({ throw java.io.IOException("timeout") }, mutableListOf(null))
        val f = executor(b).execute(req, "BTC")
        assertEquals(FillOutcome.UNKNOWN, f.outcome)
    }

    @Test
    fun stateMachinePreventsDuplicateAndConflictingOrders() {
        val sm = ExecutionStateMachine()
        assertTrue(sm.transition("BTC-USDT", ExecEvent.REQUEST_ENTRY))
        assertFalse(sm.transition("BTC-USDT", ExecEvent.REQUEST_ENTRY), "duplicate entry")
        assertFalse(sm.transition("BTC-USDT", ExecEvent.REQUEST_EXIT), "exit before fill")
        assertTrue(sm.transition("BTC-USDT", ExecEvent.ENTRY_FILLED))
        assertTrue(sm.transition("BTC-USDT", ExecEvent.REQUEST_EXIT))
        assertFalse(sm.transition("BTC-USDT", ExecEvent.REQUEST_EXIT), "duplicate exit")
        assertTrue(sm.transition("BTC-USDT", ExecEvent.EXIT_FILLED))
        assertEquals(ExecState.IDLE, sm.state("BTC-USDT"))
        assertTrue(sm.transition("ETH-USDT", ExecEvent.REQUEST_ENTRY))
        assertTrue(sm.transition("ETH-USDT", ExecEvent.UNKNOWN_STATE))
        assertFalse(sm.transition("ETH-USDT", ExecEvent.REQUEST_ENTRY), "no new orders while reconciling")
        assertTrue(sm.transition("ETH-USDT", ExecEvent.RECONCILED_FLAT))
    }

    @Test
    fun clientOrderIdsAreUniqueAndValid() {
        val g = ClientOrderIdGenerator { 1_700_000_000_000L }
        val a = g.next("BTC-USDT", 'e')
        val b = g.next("BTC-USDT", 'e')
        assertNotEquals(a, b)
        assertTrue(a.length <= 32 && a.first().isLetter() && a.all { it.isLetterOrDigit() })
        assertTrue(ClientOrderIdGenerator.isOurs(a))
        assertFalse(ClientOrderIdGenerator.isOurs("manual123"))
    }

    @Test
    fun paperBrokerFillsWithSpreadSlippageAndFees() = runBlocking {
        val book = OrderBookTop(99.9, 100.1, 1e6, 1e6, 0)
        val pb = PaperBroker(mapOf("USDT" to 1000.0), FeeModel(0.08, 0.10), 0.02, { book })
        val ack = pb.placeOrder(OrderRequest("SOL-USDT", Side.BUY, OrderType.MARKET, 2.0, null, "b1"))
        assertTrue(ack.accepted)
        val st = pb.getOrder("SOL-USDT", ack.orderId, null)!!
        assertEquals(100.1 * 1.0002, st.avgPrice, 1e-9)
        val bal = pb.snapshotBalances()
        assertEquals(1000.0 - 2.0 * 100.1 * 1.0002, bal["USDT"]!!, 1e-9)
        assertEquals(2.0 - 0.002, bal["SOL"]!!, 1e-12) // 0.1 % fee taken in SOL
        assertFalse(pb.placeOrder(OrderRequest("SOL-USDT", Side.BUY, OrderType.MARKET, 2.0, null, "b1")).accepted, "duplicate id")
        assertFalse(pb.placeOrder(OrderRequest("SOL-USDT", Side.BUY, OrderType.MARKET, 100.0, null, "b2")).accepted, "insufficient USDT")
        val sell = pb.placeOrder(OrderRequest("SOL-USDT", Side.SELL, OrderType.MARKET, 1.998, null, "s1"))
        assertTrue(sell.accepted)
        val sst = pb.getOrder("SOL-USDT", sell.orderId, null)!!
        assertEquals("USDT", sst.feeCcy)
        assertEquals(1.998 * 99.9 * 0.9998 * 0.001, sst.fee, 1e-9)
    }

    @Test
    fun paperLimitOrderRestsThenFillsAsMaker() = runBlocking {
        var book = OrderBookTop(99.9, 100.1, 1e6, 1e6, 0)
        val pb = PaperBroker(mapOf("USDT" to 1000.0), FeeModel(0.08, 0.10), 0.02, { book })
        val ack = pb.placeOrder(OrderRequest("SOL-USDT", Side.BUY, OrderType.LIMIT, 1.0, 99.5, "l1"))
        assertEquals(OrderState.LIVE, pb.getOrder("SOL-USDT", ack.orderId, null)!!.state)
        book = OrderBookTop(99.3, 99.4, 1e6, 1e6, 1)
        pb.onBook("SOL-USDT", book)
        val st = pb.getOrder("SOL-USDT", ack.orderId, null)!!
        assertEquals(OrderState.FILLED, st.state)
        assertEquals(99.5, st.avgPrice, 1e-12)
        assertEquals(0.0008, st.fee, 1e-12)
    }
}
