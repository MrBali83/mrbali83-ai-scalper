package eu.mrbali83.aiscalper.core.execution

import eu.mrbali83.aiscalper.core.model.Side
import eu.mrbali83.aiscalper.core.model.TradingMode
import java.util.concurrent.atomic.AtomicLong

enum class OrderType { MARKET, LIMIT }

enum class OrderState { LIVE, PARTIALLY_FILLED, FILLED, CANCELED, REJECTED, UNKNOWN }

data class OrderRequest(
    val instId: String,
    val side: Side,
    val type: OrderType,
    /** Base-currency quantity. */
    val qty: Double,
    val price: Double? = null,
    val clientOrderId: String,
)

data class OrderAck(
    val accepted: Boolean,
    val orderId: String?,
    val clientOrderId: String,
    val error: String? = null,
)

data class OrderStatus(
    val orderId: String,
    val clientOrderId: String?,
    val instId: String,
    val side: Side,
    val state: OrderState,
    val filledQty: Double,
    val avgPrice: Double,
    /** Fee as a positive cost (negative = rebate) in feeCcy. */
    val fee: Double,
    val feeCcy: String,
    val updatedAt: Long,
)

data class ProtectionAck(val accepted: Boolean, val protectionId: String?, val error: String? = null)

enum class ProtectionState { ACTIVE, TRIGGERED_TP, TRIGGERED_SL, TRIGGERED, CANCELED, FAILED, UNKNOWN }

data class ProtectionStatus(val state: ProtectionState, val triggeredOrderId: String?)

data class Balance(val ccy: String, val available: Double, val total: Double)

/**
 * Exchange abstraction. Implemented by PaperBroker (simulation on live prices) and the Android
 * OkxBroker (OKX demo / live). An accepted placeOrder() is only an acknowledgement — fills must be
 * verified through getOrder(); see OrderExecutor.
 */
interface Broker {
    val mode: TradingMode
    /** True if stop-loss / take-profit live on the exchange (OKX OCO), false if engine-managed. */
    val supportsExchangeProtection: Boolean

    suspend fun placeOrder(req: OrderRequest): OrderAck
    suspend fun getOrder(instId: String, orderId: String?, clientOrderId: String?): OrderStatus?
    suspend fun cancelOrder(instId: String, orderId: String): Boolean
    suspend fun placeProtection(instId: String, qty: Double, stop: Double, takeProfit: Double, clientId: String): ProtectionAck
    suspend fun amendProtectionStop(instId: String, protectionId: String, newStop: Double): Boolean
    suspend fun cancelProtection(instId: String, protectionId: String): Boolean
    suspend fun getProtection(instId: String, protectionId: String): ProtectionStatus?
    suspend fun balances(): Map<String, Balance>
    suspend fun openOrders(instIds: List<String>): List<OrderStatus>
}

/** Per-instrument execution state machine preventing duplicate or conflicting orders. */
enum class ExecState { IDLE, ENTRY_PENDING, OPEN, EXIT_PENDING, RECONCILE }

enum class ExecEvent {
    REQUEST_ENTRY, ENTRY_FILLED, ENTRY_FAILED,
    REQUEST_EXIT, EXIT_FILLED, EXIT_PARTIAL, EXIT_FAILED,
    UNKNOWN_STATE, RECONCILED_FLAT, RECONCILED_OPEN,
}

class ExecutionStateMachine {
    private val states = HashMap<String, ExecState>()

    @Synchronized
    fun state(instId: String): ExecState = states[instId] ?: ExecState.IDLE

    /** Applies the event; returns false (and changes nothing) if the transition is not allowed. */
    @Synchronized
    fun transition(instId: String, event: ExecEvent): Boolean {
        val cur = state(instId)
        val next: ExecState? = when (cur) {
            ExecState.IDLE -> when (event) {
                ExecEvent.REQUEST_ENTRY -> ExecState.ENTRY_PENDING
                ExecEvent.RECONCILED_OPEN -> ExecState.OPEN
                ExecEvent.RECONCILED_FLAT -> ExecState.IDLE
                else -> null
            }
            ExecState.ENTRY_PENDING -> when (event) {
                ExecEvent.ENTRY_FILLED -> ExecState.OPEN
                ExecEvent.ENTRY_FAILED -> ExecState.IDLE
                ExecEvent.UNKNOWN_STATE -> ExecState.RECONCILE
                else -> null
            }
            ExecState.OPEN -> when (event) {
                ExecEvent.REQUEST_EXIT -> ExecState.EXIT_PENDING
                ExecEvent.RECONCILED_FLAT -> ExecState.IDLE
                ExecEvent.RECONCILED_OPEN -> ExecState.OPEN
                ExecEvent.UNKNOWN_STATE -> ExecState.RECONCILE
                else -> null
            }
            ExecState.EXIT_PENDING -> when (event) {
                ExecEvent.EXIT_FILLED -> ExecState.IDLE
                ExecEvent.EXIT_PARTIAL, ExecEvent.EXIT_FAILED -> ExecState.OPEN
                ExecEvent.UNKNOWN_STATE -> ExecState.RECONCILE
                ExecEvent.RECONCILED_FLAT -> ExecState.IDLE
                else -> null
            }
            ExecState.RECONCILE -> when (event) {
                ExecEvent.RECONCILED_FLAT -> ExecState.IDLE
                ExecEvent.RECONCILED_OPEN -> ExecState.OPEN
                else -> null
            }
        }
        if (next == null) return false
        states[instId] = next
        return true
    }

    @Synchronized
    fun force(instId: String, state: ExecState) { states[instId] = state }

    @Synchronized
    fun snapshot(): Map<String, ExecState> = HashMap(states)
}

/**
 * Generates unique client order ids (OKX clOrdId: letters/digits, starts with a letter, <= 32 chars).
 * Prefix "mrb" lets the app recognise its own orders and never touch the user's manual orders.
 */
class ClientOrderIdGenerator(private val clock: () -> Long = System::currentTimeMillis) {
    private val counter = AtomicLong(0)

    fun next(instId: String, purpose: Char): String {
        val base = instId.substringBefore('-').filter { it.isLetterOrDigit() }.take(5).lowercase()
        val n = counter.incrementAndGet() % 10_000
        return ("mrb" + purpose + base + clock().toString(36) + n.toString(36)).take(32)
    }

    companion object {
        const val PREFIX = "mrb"
        fun isOurs(clientOrderId: String?): Boolean = clientOrderId?.startsWith(PREFIX) == true
    }
}

data class FeeModel(val makerPct: Double = 0.08, val takerPct: Double = 0.10) {
    fun fee(notional: Double, maker: Boolean): Double = notional * (if (maker) makerPct else takerPct) / 100.0
}
