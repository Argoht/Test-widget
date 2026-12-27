package app.calwidget

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ElevationGainedRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale

/** One workout, reduced to what the widget shows. load = training load in low aerobic, high aerobic, anaerobic. */
class Act(
    val name: String, val type: String, val distance: Double, val moving: Int, val elevation: Double,
    val date: LocalDateTime, val avgHr: Double, val load: DoubleArray, val origin: String,
)

/**
 * Workouts read from Health Connect, where Garmin Connect (or Strava) shares them: no account or API key.
 * The result is cached in prefs so the widget can draw without touching Health Connect.
 */
object Health {
    val PERMISSIONS = setOf(
        HealthPermission.getReadPermission(ExerciseSessionRecord::class),
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getReadPermission(DistanceRecord::class),
        HealthPermission.getReadPermission(ElevationGainedRecord::class),
        // lets the widget refresh by itself; without it, data refreshes when the Sport screen is opened
        HealthPermission.PERMISSION_READ_HEALTH_DATA_IN_BACKGROUND,
    )
    private const val DEMO = "demo"
    private const val LIVE = "health"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("sport", Context.MODE_PRIVATE)

    fun available(ctx: Context) = HealthConnectClient.getSdkStatus(ctx) == HealthConnectClient.SDK_AVAILABLE
    fun connected(ctx: Context) = prefs(ctx).getString("mode", null) != null
    fun isDemo(ctx: Context) = prefs(ctx).getString("mode", null) == DEMO
    fun enable(ctx: Context) = prefs(ctx).edit().putString("mode", LIVE).apply()
    fun disconnect(ctx: Context) = prefs(ctx).edit().clear().apply()
    fun bgError(ctx: Context) = prefs(ctx).getString("bg_error", null)
    fun setBgError(ctx: Context, msg: String?) = prefs(ctx).edit().putString("bg_error", msg).apply()

    /** Reads the last 4 weeks of workouts into the cache. Blocking: call off the main thread. */
    fun sync(ctx: Context) {
        if (!connected(ctx) || isDemo(ctx)) return
        val client = HealthConnectClient.getOrCreate(ctx)
        val now = Instant.now()
        val sessions = runBlocking {
            client.readRecords(ReadRecordsRequest(ExerciseSessionRecord::class, TimeRangeFilter.between(now.minus(28, ChronoUnit.DAYS), now))).records
        }
            // Garmin and Strava can both share the same workout: keep one per start time
            .distinctBy { it.startTime.epochSecond / 300 }

        class Raw(val s: ExerciseSessionRecord, val distance: Double, val elevation: Double, val hr: List<Pair<Long, Long>>)
        val raws = sessions.map { s ->
            val range = TimeRangeFilter.between(s.startTime, s.endTime)
            val origin = setOf(s.metadata.dataOrigin)
            runBlocking {
                val agg = client.aggregate(AggregateRequest(
                    setOf(DistanceRecord.DISTANCE_TOTAL, ElevationGainedRecord.ELEVATION_GAINED_TOTAL), range, origin
                ))
                val hr = client.readRecords(ReadRecordsRequest(HeartRateRecord::class, range, dataOriginFilter = origin)).records
                    .flatMap { r -> r.samples.map { it.time.epochSecond to it.beatsPerMinute } }
                    .sortedBy { it.first }
                Raw(s, agg[DistanceRecord.DISTANCE_TOTAL]?.inMeters ?: 0.0,
                    agg[ElevationGainedRecord.ELEVATION_GAINED_TOTAL]?.inMeters ?: 0.0, hr)
            }
        }
        val maxHr = SportMath.maxHr(raws.flatMap { r -> r.hr.map { it.second } })
        val out = JSONArray()
        for (r in raws) {
            val zone = r.s.startZoneOffset ?: ZoneId.systemDefault().rules.getOffset(r.s.startTime)
            val type = typeOf(r.s.exerciseType)
            out.put(json(
                r.s.title?.takeIf { it.isNotBlank() } ?: SportMath.typeLabel(type), type, r.distance,
                (r.s.endTime.epochSecond - r.s.startTime.epochSecond).toInt(), r.elevation,
                LocalDateTime.ofInstant(r.s.startTime, zone), if (r.hr.isEmpty()) 0.0 else r.hr.map { it.second }.average(),
                SportMath.loadSplit(r.hr, maxHr), r.s.metadata.dataOrigin.packageName,
            ))
        }
        prefs(ctx).edit().putString("activities", out.toString()).apply()
    }

    fun activities(ctx: Context): List<Act> {
        val a = JSONArray(prefs(ctx).getString("activities", "[]"))
        return List(a.length()) { i ->
            val o = a.getJSONObject(i)
            val l = o.getJSONArray("load")
            Act(o.getString("name"), o.getString("type"), o.getDouble("distance"), o.getInt("moving"), o.getDouble("elevation"),
                LocalDateTime.parse(o.getString("date")), o.getDouble("avgHr"), DoubleArray(3) { l.getDouble(it) }, o.getString("origin"))
        }.sortedByDescending { it.date }
    }

    /** Fills the cache with made-up workouts so the widget can be tried without Health Connect data. */
    fun demo(ctx: Context) {
        val today = java.time.LocalDate.now()
        // days ago, hour, name, type, km, minutes, D+, avg HR, load low / high / anaerobic
        val rows = listOf(
            listOf(0, 7, "Footing matinal", "Run", 8.4, 44, 62, 148, 95.0, 30.0, 0.0),
            listOf(1, 18, "Séance muscu", "WeightTraining", 0.0, 50, 0, 118, 60.0, 0.0, 0.0),
            listOf(2, 12, "Sortie vélo", "Ride", 42.7, 98, 410, 139, 220.0, 45.0, 0.0),
            listOf(4, 19, "Fractionné 10×400 m", "Run", 7.1, 38, 25, 172, 40.0, 60.0, 35.0),
            listOf(6, 9, "Sortie longue", "Run", 18.2, 101, 180, 151, 260.0, 90.0, 5.0),
            listOf(8, 18, "Footing récup", "Run", 6.0, 35, 30, 135, 80.0, 0.0, 0.0),
            listOf(10, 7, "Tempo 3×10 min", "Run", 11.3, 55, 70, 163, 70.0, 120.0, 10.0),
            listOf(13, 10, "Rando", "Hike", 12.5, 210, 640, 112, 300.0, 0.0, 0.0),
            listOf(15, 18, "Footing", "Run", 9.0, 48, 55, 146, 110.0, 25.0, 0.0),
            listOf(18, 8, "Vélo", "Ride", 55.0, 120, 520, 144, 260.0, 80.0, 0.0),
            listOf(21, 19, "VMA 6×1000 m", "Run", 9.6, 46, 40, 175, 45.0, 70.0, 15.0),
            listOf(24, 9, "Sortie longue", "Run", 20.1, 112, 210, 149, 280.0, 110.0, 0.0),
        )
        val a = JSONArray()
        for (r in rows) a.put(json(
            r[2] as String, r[3] as String, (r[4] as Double) * 1000, (r[5] as Int) * 60, (r[6] as Int).toDouble(),
            today.minusDays((r[0] as Int).toLong()).atTime(r[1] as Int, 0), (r[7] as Int).toDouble(),
            doubleArrayOf(r[8] as Double, r[9] as Double, r[10] as Double), "com.garmin.android.apps.connectmobile",
        ))
        prefs(ctx).edit().putString("activities", a.toString()).putString("mode", DEMO).apply()
    }

    private fun json(
        name: String, type: String, distance: Double, moving: Int, elevation: Double,
        date: LocalDateTime, avgHr: Double, load: DoubleArray, origin: String,
    ) = JSONObject().put("name", name).put("type", type).put("distance", distance).put("moving", moving)
        .put("elevation", elevation).put("date", date.toString()).put("avgHr", avgHr)
        .put("load", JSONArray(load.toList())).put("origin", origin)

    private fun typeOf(t: Int) = when (t) {
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING, ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL -> "Run"
        ExerciseSessionRecord.EXERCISE_TYPE_BIKING, ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY -> "Ride"
        ExerciseSessionRecord.EXERCISE_TYPE_WALKING -> "Walk"
        ExerciseSessionRecord.EXERCISE_TYPE_HIKING -> "Hike"
        ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL, ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER -> "Swim"
        ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING, ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING -> "WeightTraining"
        ExerciseSessionRecord.EXERCISE_TYPE_YOGA -> "Yoga"
        ExerciseSessionRecord.EXERCISE_TYPE_ROWING, ExerciseSessionRecord.EXERCISE_TYPE_ROWING_MACHINE -> "Rowing"
        ExerciseSessionRecord.EXERCISE_TYPE_ELLIPTICAL -> "Elliptical"
        else -> "Workout"
    }
}

/** Pure formatting and training-intensity maths, kept free of Android so it can be unit tested. */
object SportMath {
    fun km(meters: Double): String = String.format(Locale.FRENCH, "%.1f", meters / 1000)

    fun duration(s: Int): String =
        if (s >= 3600) String.format(Locale.ROOT, "%dh%02d", s / 3600, s % 3600 / 60)
        else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)

    /** min:sec per km. */
    fun pace(meters: Double, s: Int): String {
        val perKm = (s / (meters / 1000)).toInt()
        return String.format(Locale.ROOT, "%d:%02d", perKm / 60, perKm % 60)
    }

    fun speed(meters: Double, s: Int): String = String.format(Locale.FRENCH, "%.1f", meters / 1000 / (s / 3600.0))

    fun isFootSport(type: String) = type in setOf("Run", "Walk", "Hike")

    /** shortcut: highest beat seen in 4 weeks of workouts, 190 if too few hard efforts; a field for the real max HR would be exact. */
    fun maxHr(bpm: List<Long>): Double = (bpm.maxOrNull() ?: 0L).toDouble().takeIf { it >= 160 } ?: 190.0

    /**
     * Training load split into low aerobic / high aerobic / anaerobic from heart-rate samples (epoch s, bpm).
     * shortcut: Garmin's own load focus uses EPOC, which it doesn't share; this is a zone-weighted TRIMP instead
     * (minutes × 1..5 by %HRmax zone; below 80 % low, 80–90 % high, above 90 % anaerobic). Same order of magnitude, not equal.
     */
    fun loadSplit(samples: List<Pair<Long, Long>>, maxHr: Double): DoubleArray {
        val load = DoubleArray(3)
        for (i in 0 until samples.size - 1) {
            val minutes = (samples[i + 1].first - samples[i].first).coerceIn(0, 60) / 60.0 // gaps (pauses) count at most 1 min
            val pct = samples[i].second / maxHr
            val weight = when { pct < 0.6 -> 1; pct < 0.7 -> 2; pct < 0.8 -> 3; pct < 0.9 -> 4; else -> 5 }
            load[when { pct < 0.8 -> 0; pct < 0.9 -> 1; else -> 2 }] += minutes * weight
        }
        return load
    }

    fun focus(load: DoubleArray): String {
        val total = load.sum()
        if (total <= 0) return "Pas assez de données"
        val (lo, hi, an) = load.map { it / total }
        return when {
            an < 0.10 -> "Manque d'anaérobie"
            hi < 0.25 -> "Manque d'aérobie haute"
            lo < 0.30 -> "Manque d'aérobie basse"
            else -> "Équilibrée"
        }
    }

    fun emoji(type: String) = mapOf(
        "Run" to "👟", "Ride" to "🚴", "Walk" to "🚶", "Hike" to "🥾", "Swim" to "🏊", "WeightTraining" to "🏋️",
        "Yoga" to "🧘", "Rowing" to "🚣", "Elliptical" to "🏃",
    )[type] ?: "💪"

    fun typeLabel(type: String) = mapOf(
        "Run" to "Course", "Ride" to "Vélo", "Walk" to "Marche", "Hike" to "Randonnée", "Swim" to "Natation",
        "WeightTraining" to "Musculation", "Workout" to "Entraînement", "Yoga" to "Yoga", "Rowing" to "Aviron",
        "Elliptical" to "Elliptique",
    )[type] ?: type
}
