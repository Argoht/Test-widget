package app.calwidget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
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

    private fun syncAndRender(ctx: Context) {
        render(ctx) // cached data right away
        if (!Health.connected(ctx)) return
        val pending = goAsync()
        thread {
            try {
                Health.sync(ctx)
            } catch (e: Exception) {
                // no background-read permission, or access revoked: keep the cache; the Sport screen refreshes in the foreground
            } finally {
                render(ctx)
                pending.finish()
            }
        }
    }

    companion object {
        private val DOW = arrayOf("L", "M", "M", "J", "V", "S", "D")

        fun render(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, SportWidget::class.java))
            if (ids.isEmpty()) return
            val pkg = ctx.packageName
            val rv = RemoteViews(pkg, R.layout.widget_sport)
            val serif = CalWidget.nothingSerif ?: Typeface.SERIF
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

            rv.setImageViewBitmap(R.id.title, CalWidget.dotText(ctx, "SPORT", 15f))
            rv.setTextViewText(R.id.week_total, if (week.isEmpty()) "" else
                "${SportMath.km(week.sumOf { it.distance })} km · ${SportMath.duration(week.sumOf { it.moving })} · ${week.size} séance" +
                    if (week.size > 1) "s" else "")
            rv.setOnClickPendingIntent(R.id.header, if (connected) sync else settings)

            // Week: red disc on days with an activity, red ring on today
            rv.removeAllViews(R.id.days)
            val activeDays = week.map { it.date.toLocalDate() }.toSet()
            for (i in 0..6) {
                val d = weekStart.plusDays(i.toLong())
                val cell = RemoteViews(pkg, R.layout.sport_day)
                cell.setTextViewText(R.id.dow, DOW[i])
                cell.setTextViewText(R.id.num, d.dayOfMonth.toString())
                when {
                    d in activeDays -> {
                        cell.setInt(R.id.num, "setBackgroundResource", R.drawable.circle_red)
                        cell.setTextColor(R.id.num, Color.WHITE)
                    }
                    d == today -> cell.setInt(R.id.num, "setBackgroundResource", R.drawable.ring_red)
                    d.isAfter(today) -> cell.setColorStateList(R.id.num, "setTextColor", R.color.fg3)
                }
                rv.addView(R.id.days, cell)
            }
            rv.setOnClickPendingIntent(R.id.days, if (connected) sync else settings)

            // Day summary: today's latest activity, else the most recent one
            rv.removeAllViews(R.id.stats)
            val act = acts.firstOrNull()
            if (act == null) {
                rv.setTextViewText(R.id.act_when, if (connected) "4 DERNIÈRES SEMAINES" else "GARMIN · HEALTH CONNECT")
                rv.setTextViewText(R.id.act_name, if (connected) "Aucune activité" else "Appuie pour connecter")
                rv.setOnClickPendingIntent(R.id.act_card, if (connected) sync else settings)
            } else {
                val day = act.date.toLocalDate()
                val whenText = when (day) {
                    today -> "AUJOURD'HUI"
                    today.minusDays(1) -> "HIER"
                    else -> day.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.FRENCH)).uppercase(Locale.FRENCH)
                }
                rv.setTextViewText(R.id.act_when, "$whenText · ${SportMath.typeLabel(act.type).uppercase(Locale.FRENCH)}")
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
                for ((value, label) in stats.take(4)) {
                    val cell = RemoteViews(pkg, R.layout.stat_cell)
                    cell.setImageViewBitmap(R.id.value, CalWidget.textBitmap(ctx, value, 18f, serif, Color.WHITE, tight = true))
                    cell.setTextViewText(R.id.label, label)
                    rv.addView(R.id.stats, cell)
                }
                // opens the app that recorded it (Garmin Connect), or refreshes if it isn't installed
                val app = ctx.packageManager.getLaunchIntentForPackage(act.origin)
                rv.setOnClickPendingIntent(R.id.act_card, if (app == null) sync else
                    PendingIntent.getActivity(ctx, 2, app.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE))
            }

            // Training intensity over the 4 weeks, from each workout's heart-rate samples
            val load = DoubleArray(3)
            for (a in acts) for (k in 0..2) load[k] += a.load[k]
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
