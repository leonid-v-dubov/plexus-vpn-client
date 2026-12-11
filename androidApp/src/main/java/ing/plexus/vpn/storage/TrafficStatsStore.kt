package ing.plexus.vpn.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import ing.plexus.vpn.core.control.TrafficBucket
import ing.plexus.vpn.core.control.TrafficBucketTotals
import ing.plexus.vpn.core.control.TrafficBuckets
import ing.plexus.vpn.core.control.TrafficGranularity
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/** Local-only persistence for traffic-consumption accounting. Rows are coarse
 * byte-volume buckets keyed by wall-clock time: quarter-hour rows for the
 * recent month, day rows for the recent quarter, month rows beyond that. The
 * data never leaves the device, is never written to logs or diagnostics, and
 * can be erased by the user at any time. Bucket keys are epoch seconds of the
 * bucket start in local wall time for day/month rows; quarter-hour rows align
 * to the uniform 900-second grid. */
class TrafficStatsStore private constructor(context: Context) :
    SQLiteOpenHelper(context, DatabaseName, null, SchemaVersion) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE buckets (
                granularity TEXT NOT NULL,
                start_epoch_sec INTEGER NOT NULL,
                proxy_up INTEGER NOT NULL,
                proxy_down INTEGER NOT NULL,
                direct_up INTEGER NOT NULL,
                direct_down INTEGER NOT NULL,
                excluded_up INTEGER NOT NULL,
                excluded_down INTEGER NOT NULL,
                PRIMARY KEY (granularity, start_epoch_sec)
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS buckets")
        onCreate(db)
    }

    /** Accumulates a sampled delta into the quarter-hour bucket owning
     *  [nowEpochSec]. Deltas are additive, so a sampler restart mid-bucket
     *  never loses already-persisted bytes. */
    fun addDelta(nowEpochSec: Long, delta: TrafficBucketTotals) {
        if (delta.isZero) return
        val key = TrafficBuckets.alignQuarterHour(nowEpochSec)
        val db = writableDatabase
        db.beginTransaction()
        try {
            val existing = readRow(db, GranularityQuarterHour, key)
            writeRow(db, GranularityQuarterHour, key, existing + delta)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Compacts expired fine rows into coarser tiers. Runs inside one
     *  transaction so a crash can never double-count or lose rows. */
    fun compact(nowEpochSec: Long, zone: ZoneId = ZoneId.systemDefault()) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val quarterCutoff = nowEpochSec - TrafficBuckets.QuarterHourRetentionSec
            val expiredQuarters = readRows(db, GranularityQuarterHour)
                .filter { it.startEpochSec + TrafficBuckets.QuarterHourSec <= quarterCutoff }
            if (expiredQuarters.isNotEmpty()) {
                TrafficBuckets.compact(expiredQuarters, TrafficGranularity.Day) { dayKey(it, zone) }
                    .forEach { day ->
                        writeRow(db, GranularityDay, day.startEpochSec, readRow(db, GranularityDay, day.startEpochSec) + day.totals)
                    }
                expiredQuarters.forEach { deleteRow(db, GranularityQuarterHour, it.startEpochSec) }
            }
            val dayCutoff = nowEpochSec - TrafficBuckets.DayRetentionSec
            val expiredDays = readRows(db, GranularityDay)
                .filter { it.startEpochSec + DaySec <= dayCutoff }
            if (expiredDays.isNotEmpty()) {
                TrafficBuckets.compact(expiredDays, TrafficGranularity.Month) { monthKey(it, zone) }
                    .forEach { month ->
                        writeRow(db, GranularityMonth, month.startEpochSec, readRow(db, GranularityMonth, month.startEpochSec) + month.totals)
                    }
                expiredDays.forEach { deleteRow(db, GranularityDay, it.startEpochSec) }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun quarterHours(): List<TrafficBucket> = readRows(readableDatabase, GranularityQuarterHour)
    fun days(): List<TrafficBucket> = readRows(readableDatabase, GranularityDay)
    fun months(): List<TrafficBucket> = readRows(readableDatabase, GranularityMonth)

    fun clear() {
        writableDatabase.delete("buckets", null, null)
    }

    private fun readRow(db: SQLiteDatabase, granularity: String, startEpochSec: Long): TrafficBucketTotals =
        readRows(db, granularity, startEpochSec).firstOrNull()?.totals ?: TrafficBucketTotals()

    private fun readRows(
        db: SQLiteDatabase,
        granularity: String,
        startEpochSec: Long? = null,
    ): List<TrafficBucket> {
        val selection = if (startEpochSec == null) {
            "granularity = ?"
        } else {
            "granularity = ? AND start_epoch_sec = ?"
        }
        val args = if (startEpochSec == null) {
            arrayOf(granularity)
        } else {
            arrayOf(granularity, startEpochSec.toString())
        }
        val out = mutableListOf<TrafficBucket>()
        db.query(
            "buckets",
            Columns,
            selection,
            args,
            null,
            null,
            "start_epoch_sec ASC",
        ).use { cursor ->
            while (cursor.moveToNext()) {
                out += TrafficBucket(
                    startEpochSec = cursor.getLong(0),
                    granularity = when (granularity) {
                        GranularityDay -> TrafficGranularity.Day
                        GranularityMonth -> TrafficGranularity.Month
                        else -> TrafficGranularity.QuarterHour
                    },
                    totals = TrafficBucketTotals(
                        proxyUp = cursor.getLong(1),
                        proxyDown = cursor.getLong(2),
                        directUp = cursor.getLong(3),
                        directDown = cursor.getLong(4),
                        excludedUp = cursor.getLong(5),
                        excludedDown = cursor.getLong(6),
                    ),
                )
            }
        }
        return out
    }

    private fun writeRow(db: SQLiteDatabase, granularity: String, startEpochSec: Long, totals: TrafficBucketTotals) {
        val values = ContentValues().apply {
            put("granularity", granularity)
            put("start_epoch_sec", startEpochSec)
            put("proxy_up", totals.proxyUp)
            put("proxy_down", totals.proxyDown)
            put("direct_up", totals.directUp)
            put("direct_down", totals.directDown)
            put("excluded_up", totals.excludedUp)
            put("excluded_down", totals.excludedDown)
        }
        db.insertWithOnConflict("buckets", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun deleteRow(db: SQLiteDatabase, granularity: String, startEpochSec: Long) {
        db.delete(
            "buckets",
            "granularity = ? AND start_epoch_sec = ?",
            arrayOf(granularity, startEpochSec.toString()),
        )
    }

    companion object {
        private const val DatabaseName = "traffic-stats.db"
        private const val SchemaVersion = 1
        private const val GranularityQuarterHour = "q"
        private const val GranularityDay = "d"
        private const val GranularityMonth = "m"
        private const val DaySec = 86_400L
        private val Columns = arrayOf(
            "start_epoch_sec",
            "proxy_up",
            "proxy_down",
            "direct_up",
            "direct_down",
            "excluded_up",
            "excluded_down",
        )

        @Volatile
        private var instance: TrafficStatsStore? = null

        /** Process-wide instance shared by the service sampler and the
         *  statistics UI so both sides use one SQLite connection pool. */
        fun getInstance(context: Context): TrafficStatsStore =
            instance ?: synchronized(this) {
                instance ?: TrafficStatsStore(context.applicationContext).also { instance = it }
            }

        /** Epoch second of the local calendar day start owning [epochSec]. */
        fun dayKey(epochSec: Long, zone: ZoneId): Long =
            Instant.ofEpochSecond(epochSec).atZone(zone)
                .toLocalDate()
                .atStartOfDay(zone)
                .toEpochSecond()

        /** Epoch second of the local first-of-month start owning [epochSec]. */
        fun monthKey(epochSec: Long, zone: ZoneId): Long =
            YearMonth.from(Instant.ofEpochSecond(epochSec).atZone(zone))
                .atDay(1)
                .atStartOfDay(zone)
                .toEpochSecond()
    }
}
