package app.calwidget

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDateTime
import java.util.Locale

/** One Strava activity, reduced to what the widget shows. */
class Act(
    val id: Long, val name: String, val type: String, val distance: Double, val moving: Int,
    val elevation: Double, val date: LocalDateTime, val avgHr: Double, val effort: Double,
)

class Unauthorized : IOException("Strava token refused")

/** Strava API access with the user's own API application (client id + secret typed in StravaActivity). */
object Strava {
    const val REDIRECT = "calwidget://localhost"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("strava", Context.MODE_PRIVATE)

    fun clientId(ctx: Context) = prefs(ctx).getString("client_id", "")!!
    fun connected(ctx: Context) = prefs(ctx).getString("refresh_token", null) != null
    fun athlete(ctx: Context) = prefs(ctx).getString("athlete", "")!!

    fun saveClient(ctx: Context, id: String, secret: String) =
        prefs(ctx).edit().putString("client_id", id.trim()).putString("client_secret", secret.trim()).apply()

    fun disconnect(ctx: Context) = prefs(ctx).edit()
        .remove("access_token").remove("refresh_token").remove("expires_at").remove("activities").remove("zones").apply()

    fun authUrl(ctx: Context): Uri = Uri.parse("https://www.strava.com/oauth/mobile/authorize").buildUpon()
        .appendQueryParameter("client_id", clientId(ctx))
        .appendQueryParameter("redirect_uri", REDIRECT)
        .appendQueryParameter("response_type", "code")
        .appendQueryParameter("approval_prompt", "auto")
        .appendQueryParameter("scope", "activity:read_all,profile:read_all")
        .build()

    /** Exchanges the code from the OAuth redirect for tokens. Network: call off the main thread. */
    fun exchange(ctx: Context, code: String) = saveTokens(ctx, token(ctx, "grant_type" to "authorization_code", "code" to code))

    /** Fills the cache with made-up activities so the widget can be tried without a Strava account. */
    fun demo(ctx: Context) {
        val today = java.time.LocalDate.now()
        // days ago, hour, name, type, km, minutes, D+, avg HR, Relative Effort
        val rows = listOf(
            listOf(0, 7, "Footing matinal", "Run", 8.4, 44, 62, 148, 58),
            listOf(1, 18, "Séance muscu", "WeightTraining", 0.0, 50, 0, 118, 21),
            listOf(2, 12, "Sortie vélo", "Ride", 42.7, 98, 410, 139, 96),
            listOf(4, 19, "Fractionné 10×400 m", "Run", 7.1, 38, 25, 172, 112),
            listOf(6, 9, "Sortie longue", "Run", 18.2, 101, 180, 151, 165),
            listOf(8, 18, "Footing récup", "Run", 6.0, 35, 30, 135, 28),
            listOf(10, 7, "Tempo 3×10 min", "Run", 11.3, 55, 70, 163, 121),
            listOf(13, 10, "Rando", "Hike", 12.5, 210, 640, 112, 54),
            listOf(15, 18, "Footing", "Run", 9.0, 48, 55, 146, 60),
            listOf(18, 8, "Vélo", "Ride", 55.0, 120, 520, 144, 130),
            listOf(21, 19, "VMA 6×1000 m", "Run", 9.6, 46, 40, 175, 140),
            listOf(24, 9, "Sortie longue", "Run", 20.1, 112, 210, 149, 170),
        )
        val a = JSONArray()
        rows.forEachIndexed { i, r ->
            val date = today.minusDays((r[0] as Int).toLong()).atTime(r[1] as Int, 0)
            a.put(JSONObject().put("id", 1000L + i).put("name", r[2]).put("sport_type", r[3])
                .put("distance", (r[4] as Double) * 1000).put("moving_time", (r[5] as Int) * 60)
                .put("total_elevation_gain", r[6]).put("start_date_local", "${date}:00Z")
                .put("average_heartrate", r[7]).put("suffer_score", r[8]))
        }
        val zones = """{"heart_rate":{"zones":[{"min":0,"max":125},{"min":125,"max":150},{"min":150,"max":168},{"min":168,"max":182},{"min":182,"max":-1}]}}"""
        prefs(ctx).edit().putString("activities", a.toString()).putString("zones", zones)
            .putString("refresh_token", DEMO).putLong("expires_at", Long.MAX_VALUE).putString("athlete", "données fictives").apply()
    }

    fun isDemo(ctx: Context) = prefs(ctx).getString("refresh_token", null) == DEMO

    private const val DEMO = "demo"

    /** Fetches the last 4 weeks of activities and the heart-rate zones into the cache. Network: call off the main thread. */
    fun sync(ctx: Context) {
        if (isDemo(ctx)) return
        val token = validToken(ctx)
        val after = System.currentTimeMillis() / 1000 - 28 * 86_400
        val acts = get("https://www.strava.com/api/v3/athlete/activities?after=$after&per_page=100", token)
        val edit = prefs(ctx).edit().putString("activities", acts)
        // zones rarely change: fetched once per connection
        if (prefs(ctx).getString("zones", null) == null) edit.putString("zones", get("https://www.strava.com/api/v3/athlete/zones", token))
        edit.apply()
    }

    fun activities(ctx: Context): List<Act> {
        val a = JSONArray(prefs(ctx).getString("activities", "[]"))
        return List(a.length()) { i ->
            val o = a.getJSONObject(i)
            Act(
                o.getLong("id"), o.optString("name"), o.optString("sport_type", o.optString("type")),
                o.optDouble("distance", 0.0), o.optInt("moving_time"), o.optDouble("total_elevation_gain", 0.0),
                // start_date_local is local wall time written with a misleading "Z"
                LocalDateTime.parse(o.getString("start_date_local").take(19)),
                o.optDouble("average_heartrate", 0.0), o.optDouble("suffer_score", 0.0),
            )
        }.sortedByDescending { it.date }
    }

    /** Lower bounds (bpm) of the athlete's zones 3 and 4, or null before the first sync. */
    fun zoneBounds(ctx: Context): Pair<Double, Double>? {
        val z = prefs(ctx).getString("zones", null) ?: return null
        val zones = JSONObject(z).optJSONObject("heart_rate")?.optJSONArray("zones") ?: return null
        if (zones.length() < 4) return null
        return zones.getJSONObject(2).getDouble("min") to zones.getJSONObject(3).getDouble("min")
    }

    private fun validToken(ctx: Context): String {
        val p = prefs(ctx)
        if (p.getLong("expires_at", 0) > System.currentTimeMillis() / 1000 + 60) return p.getString("access_token", null)!!
        val refresh = p.getString("refresh_token", null) ?: throw Unauthorized()
        return saveTokens(ctx, token(ctx, "grant_type" to "refresh_token", "refresh_token" to refresh))
    }

    private fun saveTokens(ctx: Context, json: String): String {
        val o = JSONObject(json)
        val edit = prefs(ctx).edit()
            .putString("access_token", o.getString("access_token"))
            .putString("refresh_token", o.getString("refresh_token"))
            .putLong("expires_at", o.getLong("expires_at"))
        o.optJSONObject("athlete")?.let { edit.putString("athlete", it.optString("firstname")) }
        edit.apply()
        return o.getString("access_token")
    }

    private fun token(ctx: Context, vararg extra: Pair<String, String>): String {
        val p = prefs(ctx)
        val form = (listOf("client_id" to clientId(ctx), "client_secret" to p.getString("client_secret", "")!!) + extra)
            .joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8") }
        return request("https://www.strava.com/oauth/token", null, form)
    }

    private fun get(url: String, token: String) = request(url, token, null)

    private fun request(url: String, token: String?, form: String?): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        token?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        if (form != null) {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.outputStream.use { it.write(form.toByteArray()) }
        }
        try {
            val code = c.responseCode
            // 400 on the token endpoint = revoked/invalid refresh token or wrong secret
            if (code == 401 || (form != null && code == 400)) throw Unauthorized()
            if (code !in 200..299) throw IOException("Strava HTTP $code")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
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

    fun isFootSport(type: String) = type in setOf("Run", "TrailRun", "VirtualRun", "Walk", "Hike")

    /** 0 = low aerobic, 1 = high aerobic, 2 = anaerobic, from average HR against the zone 3 / zone 4 bounds. */
    fun bucket(avgHr: Double, zone3: Double, zone4: Double) = when {
        avgHr >= zone4 -> 2
        avgHr >= zone3 -> 1
        else -> 0
    }

    /**
     * shortcut: Garmin's training-load focus comes from per-second EPOC data Strava doesn't expose; this approximates it with
     * each activity's average HR zone and Relative Effort, and fixed share thresholds. Upgrade with per-activity HR streams.
     */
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

    fun typeLabel(type: String) = mapOf(
        "Run" to "Course", "TrailRun" to "Trail", "VirtualRun" to "Course virtuelle", "Ride" to "Vélo",
        "VirtualRide" to "Vélo virtuel", "MountainBikeRide" to "VTT", "GravelRide" to "Gravel", "EBikeRide" to "VAE",
        "Walk" to "Marche", "Hike" to "Randonnée", "Swim" to "Natation", "WeightTraining" to "Musculation",
        "Workout" to "Entraînement", "Yoga" to "Yoga", "Rowing" to "Aviron", "Elliptical" to "Elliptique",
    )[type] ?: type
}
