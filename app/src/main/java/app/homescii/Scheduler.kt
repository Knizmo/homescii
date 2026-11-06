package app.homescii

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import kotlin.math.max

/**
 * Playlists: one inexact, non-waking alarm for the next widget due to switch pieces. A sleeping
 * phone isn't woken for it; the switch happens the next time the phone is on anyway.
 */
object Scheduler {
    const val ACTION_TICK = "app.homescii.TICK"
    const val ACTION_PINNED = "app.homescii.PINNED"

    private fun tickIntent(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, 1,
        Intent(ctx, TickReceiver::class.java).setAction(ACTION_TICK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    fun reschedule(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val now = System.currentTimeMillis()
        var soonest = Long.MAX_VALUE
        for (id in Store.placedIds(ctx)) {
            val cfg = Store.widget(ctx, id) ?: continue
            if (cfg.clips.size < 2 || cfg.rotate <= 0) continue
            soonest = minOf(soonest, cfg.lastSwitch + cfg.rotate * 60_000L)
        }
        val pi = tickIntent(ctx)
        if (soonest == Long.MAX_VALUE) { am.cancel(pi); return }
        val delay = max(20_000L, soonest - now)
        am.set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + delay, pi)
    }

    /** Moves every widget that is due on to its next piece. Runs on the updater thread. */
    fun tick(ctx: Context) {
        val now = System.currentTimeMillis()
        for (id in Store.placedIds(ctx)) {
            val cfg = Store.widget(ctx, id) ?: continue
            if (cfg.clips.size < 2 || cfg.rotate <= 0) continue
            if (now < cfg.lastSwitch + cfg.rotate * 60_000L - 15_000L) continue
            Store.saveWidget(ctx, cfg.copy(current = (cfg.current + 1) % cfg.clips.size, lastSwitch = now))
            WidgetUpdater.safeUpdate(ctx, id)
        }
        reschedule(ctx)
    }

    /** The PendingIntent the home screen fires after it accepts a pinned widget, with its new id. */
    fun pinnedCallback(ctx: Context, token: String): PendingIntent {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(
            ctx, token.hashCode(),
            Intent(ctx, TickReceiver::class.java).setAction(ACTION_PINNED).putExtra("token", token),
            flags,
        )
    }
}

class TickReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val app = ctx.applicationContext
        when (intent.action) {
            Scheduler.ACTION_TICK -> {
                val pending = goAsync()
                WidgetUpdater.run {
                    try { Scheduler.tick(app) } finally { pending.finish() }
                }
            }
            Scheduler.ACTION_PINNED -> {
                val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
                val token = intent.getStringExtra("token") ?: return
                if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return
                val pending = goAsync()
                WidgetUpdater.run {
                    try {
                        val o = Store.takePending(app, token)
                        if (o != null) {
                            Store.saveWidget(app, WidgetConfig.fromJson(o, id).copy(lastSwitch = System.currentTimeMillis()))
                        }
                        WidgetUpdater.safeUpdate(app, id)
                        Scheduler.reschedule(app)
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = ctx.applicationContext
        val pending = goAsync()
        WidgetUpdater.updateAsync(app, Store.placedIds(app)) {
            Scheduler.reschedule(app)
            pending.finish()
        }
    }
}
