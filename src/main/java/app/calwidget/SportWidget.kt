package app.calwidget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.RemoteViews
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.concurrent.thread

/** Week of workouts (from Health Connect), the day's (or latest) activity, and a 4-week training-intensity breakdown. */
class SportWidget : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) = syncAndRender(ctx)

    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, opts: Bundle) = render(ctx)

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        if (intent.action == SYNC) syncAndRender(ctx)
    }

    private fun syncAndRender(ctx: Context) {
        render(ctx) // cached data right away
        if (!Health.connected(ctx) || Health.isDemo(ctx)) return
        // plain thread, not goAsync: a slow Health Connect read must not count as the receiver freezing
        thread {
            try {
                Health.sync(ctx)
                Health.setBgError(ctx, null)
            } catch (e: Throwable) {
                // usually the background-read permission is missing: keep the cache, and say so on the Sport screen
                Health.setBgError(ctx, e.message ?: e.javaClass.simpleName)
            } finally {
                render(ctx)
                scheduleSync(ctx)
            }
        }
    }

    companion object {
        private const val SYNC = "app.calwidget.SPORT_SYNC"

        /** Health Connect can't notify other apps of new data, so poll it.
         *  shortcut: Android has no manifest-registered unlock broadcast; a non-wakeup alarm is held while the phone sleeps
         *  and delivered when it wakes, so a short period gives "sync on unlock" without a foreground service. */
        fun scheduleSync(ctx: Context) {
            val pi = PendingIntent.getBroadcast(ctx, 0, Intent(ctx, SportWidget::class.java).setAction(SYNC),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            // non-wakeup: while the phone sleeps it waits, then runs as soon as the screen turns on
            ctx.getSystemService(android.app.AlarmManager::class.java).set(android.app.AlarmManager.RTC, System.currentTimeMillis() + 5 * 60_000, pi)
        }

        private val DOW = arrayOf("L", "M", "M", "J", "V", "S", "D")

        /** Emoji fonts are coloured and RemoteViews can't tint text, so draw it as a bitmap and drop the colour. */
        private fun grayEmoji(ctx: Context, emoji: String): android.graphics.Bitmap {
            val src = CalWidget.textBitmap(ctx, emoji, 12f, android.graphics.Typeface.DEFAULT, Color.BLACK)
            val out = android.graphics.Bitmap.createBitmap(src.width, src.height, android.graphics.Bitmap.Config.ARGB_8888)
            val gray = android.graphics.ColorMatrix().apply { setSaturation(0f) }
            android.graphics.Canvas(out).drawBitmap(src, 0f, 0f,
                android.graphics.Paint().apply { colorFilter = android.graphics.ColorMatrixColorFilter(gray) })
            return out
        }

        fun render(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, SportWidget::class.java))
            if (ids.isEmpty()) return
            val pkg = ctx.packageName
            val rv = RemoteViews(pkg, R.layout.widget_sport)
            // Health Connect reads are reliable only in the foreground, so a tap refreshes through the Sport screen
            val sync = PendingIntent.getActivity(
                ctx, 1, Intent(ctx, SportActivity::class.java).setAction(SportActivity.REFRESH).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE
            )
            val settings = PendingIntent.getActivity(
                ctx, 0, Intent(ctx, SportActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE
            )
            val connected = Health.connected(ctx)
            val acts = if (connected) Health.activities(ctx) else emptyList()
            val today = LocalDate.now()
            val weekStart = today.with(DayOfWeek.MONDAY)
            val week = acts.filter { !it.date.toLocalDate().isBefore(weekStart) }

            rv.setTextViewText(R.id.week_total, if (week.isEmpty()) "" else
                "${SportMath.km(week.sumOf { it.distance })} km · ${SportMath.duration(week.sumOf { it.moving })} · ${week.size} séance" +
                    if (week.size > 1) "s" else "")
            rv.setOnClickPendingIntent(R.id.header, if (connected) sync else settings)

            // Last week then this week: accent disc + sport emoji on days with an activity, ring on today
            rv.removeAllViews(R.id.days_prev)
            rv.removeAllViews(R.id.days)
            // acts is newest first, so the day's first activity wins its emoji
            val dayType = acts.reversed().associate { it.date.toLocalDate() to it.type }
            for (i in 0..13) {
                val d = weekStart.minusDays(7).plusDays(i.toLong())
                val cell = RemoteViews(pkg, R.layout.sport_day)
                if (i < 7) cell.setTextViewText(R.id.dow, DOW[i]) else cell.setViewVisibility(R.id.dow, android.view.View.GONE)
                cell.setTextViewText(R.id.num, d.dayOfMonth.toString())
                dayType[d]?.let { cell.setImageViewBitmap(R.id.emoji, grayEmoji(ctx, SportMath.emoji(it))) }
                when {
                    d in dayType -> {
                        cell.setInt(R.id.num, "setBackgroundResource", R.drawable.circle_accent)
                        cell.setColorStateList(R.id.num, "setTextColor", R.color.s_on_accent)
                    }
                    d == today -> cell.setInt(R.id.num, "setBackgroundResource", R.drawable.ring_accent)
                    d.isAfter(today) -> cell.setColorStateList(R.id.num, "setTextColor", R.color.s_text3)
                }
                rv.addView(if (i < 7) R.id.days_prev else R.id.days, cell)
            }
            rv.setOnClickPendingIntent(R.id.days_box, if (connected) sync else settings)

            // Day summary: today's latest activity, else the most recent one
            rv.removeAllViews(R.id.stats1)
            rv.removeAllViews(R.id.stats2)
            val act = acts.firstOrNull()
            if (act == null) {
                rv.setTextViewText(R.id.act_when, if (connected) "4 dernières semaines" else "Garmin · Health Connect")
                rv.setTextViewText(R.id.act_name, if (connected) "Aucune activité" else "Appuie ici")
                rv.setOnClickPendingIntent(R.id.act_card, if (connected) sync else settings)
            } else {
                val day = act.date.toLocalDate()
                val whenText = when (day) {
                    today -> "Aujourd'hui"
                    today.minusDays(1) -> "Hier"
                    else -> day.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.FRENCH)).replaceFirstChar { it.titlecase() }
                }
                rv.setTextViewText(R.id.act_when, "$whenText · ${SportMath.typeLabel(act.type)}")
                rv.setTextViewText(R.id.act_name, act.name)
                val stats = buildList {
                    if (act.distance > 0) add(SportMath.km(act.distance) to "km")
                    add(SportMath.duration(act.moving) to "durée")
                    if (act.distance > 0 && act.moving > 0) add(
                        if (SportMath.isFootSport(act.type)) SportMath.pace(act.distance, act.moving) to "/km"
                        else SportMath.speed(act.distance, act.moving) to "km/h"
                    )
                    if (act.elevation >= 1) add("${act.elevation.toInt()}" to "m D+")
                    else if (act.avgHr > 0) add("${act.avgHr.toInt()}" to "bpm moy.")
                }
                for ((i, stat) in stats.take(4).withIndex()) {
                    val (value, label) = stat
                    val cell = RemoteViews(pkg, R.layout.stat_cell)
                    cell.setTextViewText(R.id.value, value)
                    cell.setTextViewText(R.id.label, label)
                    rv.addView(if (i < 2) R.id.stats1 else R.id.stats2, cell) // 2×2 grid
                }
                // opens the app that recorded it (Garmin Connect), or refreshes if it isn't installed
                val app = ctx.packageManager.getLaunchIntentForPackage(act.origin)
                rv.setOnClickPendingIntent(R.id.act_card, if (app == null) sync else
                    PendingIntent.getActivity(ctx, 2, app.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE))
            }

            // Training intensity over the 4 weeks, from each workout's heart-rate samples
            val load = DoubleArray(3)
            val last7 = acts.filter { !it.date.toLocalDate().isBefore(today.minusDays(6)) }
            for (a in last7) for (k in 0..2) load[k] += a.load[k] // rolling 7 days, today included
            val max = load.maxOrNull()!!.coerceAtLeast(1.0)
            rv.setTextViewText(R.id.focus, if (connected) SportMath.focus(load) else "—")
            for ((i, bar) in listOf(R.id.bar_lo to R.id.val_lo, R.id.bar_hi to R.id.val_hi, R.id.bar_an to R.id.val_an).withIndex()) {
                rv.setProgressBar(bar.first, 100, (load[i] / max * 100).toInt(), false)
                rv.setTextViewText(bar.second, String.format(Locale.FRENCH, "%,d", load[i].toInt()))
            }
            rv.setOnClickPendingIntent(R.id.load_card, if (connected) sync else settings)

            mgr.updateAppWidget(ids, rv)
        }
    }
}
