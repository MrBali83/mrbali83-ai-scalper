package eu.mrbali83.aiscalper.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import eu.mrbali83.aiscalper.core.model.ClosedTrade
import eu.mrbali83.aiscalper.core.model.ExitReason
import eu.mrbali83.aiscalper.core.model.Position
import eu.mrbali83.aiscalper.core.model.TradingMode
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "trades")
data class TradeEntity(
    @PrimaryKey val id: String,
    val instId: String,
    val mode: String,
    val entryPrice: Double,
    val exitPrice: Double,
    val qty: Double,
    val entryTime: Long,
    val exitTime: Long,
    val grossPnl: Double,
    val fees: Double,
    val netPnl: Double,
    val exitReason: String,
    val strategy: String,
    val rMultiple: Double,
) {
    fun toModel() = ClosedTrade(
        id, instId, TradingMode.valueOf(mode), entryPrice, exitPrice, qty, entryTime, exitTime,
        grossPnl, fees, netPnl, runCatching { ExitReason.valueOf(exitReason) }.getOrDefault(ExitReason.MANUAL), strategy, rMultiple,
    )

    companion object {
        fun from(t: ClosedTrade) = TradeEntity(
            t.id, t.instId, t.mode.name, t.entryPrice, t.exitPrice, t.qty, t.entryTime, t.exitTime,
            t.grossPnl, t.fees, t.netPnl, t.exitReason.name, t.strategy, t.rMultiple,
        )
    }
}

@Entity(tableName = "positions")
data class PositionEntity(
    @PrimaryKey val id: String,
    val instId: String,
    val mode: String,
    val qty: Double,
    val entryPrice: Double,
    val entryTime: Long,
    val entryFeeQuote: Double,
    val initialStop: Double,
    val stop: Double,
    val takeProfit: Double,
    val highestPrice: Double,
    val strategy: String,
    val entryOrderId: String?,
    val protectionId: String?,
    val breakEvenApplied: Boolean,
    val trailingActive: Boolean,
) {
    fun toModel() = Position(
        id, instId, TradingMode.valueOf(mode), qty, entryPrice, entryTime, entryFeeQuote, initialStop, stop,
        takeProfit, highestPrice, strategy, entryOrderId, protectionId, breakEvenApplied, trailingActive,
    )

    companion object {
        fun from(p: Position) = PositionEntity(
            p.id, p.instId, p.mode.name, p.qty, p.entryPrice, p.entryTime, p.entryFeeQuote, p.initialStop, p.stop,
            p.takeProfit, p.highestPrice, p.strategy, p.entryOrderId, p.protectionId, p.breakEvenApplied, p.trailingActive,
        )
    }
}

@Entity(tableName = "orders")
data class OrderEntity(
    @PrimaryKey val clientOrderId: String,
    val orderId: String?,
    val instId: String,
    val mode: String,
    val side: String,
    val purpose: String,
    val qty: Double,
    val filledQty: Double,
    val avgPrice: Double,
    val feeQuote: Double,
    val outcome: String,
    val message: String,
    val createdAt: Long,
)

@Entity(tableName = "signals")
data class SignalEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ts: Long,
    val instId: String,
    val timeframe: String,
    val price: Double,
    val buyScore: Int,
    val sellScore: Int,
    val regime: String,
    val decision: String,
    val reasons: String,
)

@Entity(tableName = "events")
data class EventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ts: Long,
    val category: String,
    val level: String,
    val message: String,
)

@Entity(tableName = "snapshots")
data class SnapshotEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ts: Long,
    val mode: String,
    val equity: Double,
    val available: Double,
    val invested: Double,
    val unrealized: Double,
    val realizedToday: Double,
    val feesToday: Double,
)

@Entity(tableName = "candles", primaryKeys = ["instId", "timeframe", "openTime"])
data class CandleEntity(
    val instId: String,
    val timeframe: String,
    val openTime: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
)

@Entity(tableName = "paper_balances")
data class PaperBalanceEntity(@PrimaryKey val ccy: String, val amount: Double)

@Dao
interface TradeDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(t: TradeEntity)

    @Query("SELECT * FROM trades ORDER BY exitTime DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<TradeEntity>>

    @Query("SELECT * FROM trades WHERE mode = :mode ORDER BY exitTime ASC")
    suspend fun forMode(mode: String): List<TradeEntity>

    @Query("SELECT * FROM trades ORDER BY exitTime ASC")
    suspend fun all(): List<TradeEntity>
}

@Dao
interface PositionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(p: PositionEntity)

    @Query("DELETE FROM positions WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM positions WHERE mode = :mode")
    suspend fun forMode(mode: String): List<PositionEntity>

    @Query("DELETE FROM positions WHERE mode = :mode")
    suspend fun clearMode(mode: String)
}

@Dao
interface OrderDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(o: OrderEntity)

    @Query("SELECT * FROM orders ORDER BY createdAt DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<OrderEntity>
}

@Dao
interface SignalDao {
    @Insert
    suspend fun insert(s: SignalEntity)

    @Query("DELETE FROM signals WHERE ts < :before")
    suspend fun prune(before: Long)

    @Query("SELECT * FROM signals ORDER BY ts DESC LIMIT :limit")
    suspend fun recent(limit: Int): List<SignalEntity>
}

@Dao
interface EventDao {
    @Insert
    suspend fun insert(e: EventEntity)

    @Query("SELECT * FROM events ORDER BY ts DESC LIMIT :limit")
    fun recent(limit: Int): Flow<List<EventEntity>>

    @Query("DELETE FROM events WHERE ts < :before")
    suspend fun prune(before: Long)
}

@Dao
interface SnapshotDao {
    @Insert
    suspend fun insert(s: SnapshotEntity)

    @Query("SELECT * FROM snapshots WHERE mode = :mode ORDER BY ts ASC")
    suspend fun forMode(mode: String): List<SnapshotEntity>
}

@Dao
interface CandleDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(c: CandleEntity)

    @Query("DELETE FROM candles WHERE openTime < :before")
    suspend fun prune(before: Long)
}

@Dao
interface PaperDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(list: List<PaperBalanceEntity>)

    @Query("SELECT * FROM paper_balances")
    suspend fun all(): List<PaperBalanceEntity>

    @Query("DELETE FROM paper_balances")
    suspend fun clear()
}

@Database(
    entities = [
        TradeEntity::class, PositionEntity::class, OrderEntity::class, SignalEntity::class,
        EventEntity::class, SnapshotEntity::class, CandleEntity::class, PaperBalanceEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class AppDb : RoomDatabase() {
    abstract fun trades(): TradeDao
    abstract fun positions(): PositionDao
    abstract fun orders(): OrderDao
    abstract fun signals(): SignalDao
    abstract fun events(): EventDao
    abstract fun snapshots(): SnapshotDao
    abstract fun candles(): CandleDao
    abstract fun paper(): PaperDao

    companion object {
        fun create(context: Context): AppDb =
            Room.databaseBuilder(context, AppDb::class.java, "mrbali83_scalper.db").build()
    }
}
