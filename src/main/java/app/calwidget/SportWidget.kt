package app.calwidget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.widget.RemoteViews
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.concurrent.thread

/** Week of Strava activities, the day's (or latest) activity, and a 4-week training-intensity breakdown. */
class SportWidget : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) = syncAndRender(ctx)

    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, opts: Bundle) = render(ctx)

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        if (intent.action == SYNC) syncAndRender(ctx)
    }

    private fun syncAndRender(ctx: Context) {
        render(ctx) // cached data right away
        if (!Strava.connected(ctx)) return
        val pending = goAsync()
        thread {
            try {
                Strava.sync(ctx)
            } catch (e: Unauthorized) {
                Strava.disconnect(ctx)
            } catch (e: Exception) {
                // offline or Strava down: keep showing the cache
            } finally {
                render(ctx)
                pending.finish()
            }
        }
    }

    companion object {
        private const val SYNC = "app.calwidget.SPORT_SYNC"
        private val DOW = arrayOf("L", "M", "M", "J", "V", "S", "D")

        fun render(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, SportWidget::class.java))
            if (ids.isEmpty()) return
            val pkg = ctx.packageName
            val rv = RemoteViews(pkg, R.layout.widget_sport)
            val serif = CalWidget.nothingSerif ?: Typeface.SERIF
            val sync = PendingIntent.getBroadcast(
                ctx, 0, Intent(ctx, SportWidget::class.java).setAction(SYNC),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val settings = PendingIntent.getActivity(
                ctx, 0, Intent(ctx, StravaActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE
            )
            val connected = Strava.connected(ctx)
            val acts = if (connected) Strava.activities(ctx) else emptyList()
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
                rv.setTextViewText(R.id.act_when, if (connected) "4 DERNIÈRES SEMAINES" else "STRAVA")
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
                rv.setOnClickPendingIntent(R.id.act_card, PendingIntent.getActivity(
                    ctx, 0, Intent(Intent.ACTION_VIEW, Uri.parse("https://www.strava.com/activities/${act.id}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE
                ))
            }

            // Training intensity over the 4 weeks: Relative Effort (or minutes) bucketed by average-HR zone
            val load = DoubleArray(3)
            val zones = if (connected) Strava.zoneBounds(ctx) else null
            if (zones != null) for (a in acts) {
                if (a.avgHr <= 0) continue
                load[SportMath.bucket(a.avgHr, zones.first, zones.second)] += if (a.effort > 0) a.effort else a.moving / 60.0
            }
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
