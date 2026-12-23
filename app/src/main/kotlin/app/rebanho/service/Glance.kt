package app.rebanho.service

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.RemoteViews
import app.rebanho.L10n
import app.rebanho.R
import app.rebanho.data.Herd
import app.rebanho.protocol.needsAttention
import app.rebanho.ui.MainActivity

/**
 * The agents at a glance, outside the app: how many need you, work and are done, and the most
 * urgent one's line. Saved, so the home screen widget and the quick settings tile still show the
 * last known numbers when the app isn't running (with when they're from).
 */
data class Glance(
    val needs: Int = 0,
    val working: Int = 0,
    val done: Int = 0,
    /** The most urgent agent: "name: what it says". */
    val line: String = "",
    /** Its terminal, to open on a tap. */
    val key: String? = null,
    val at: Long = 0,
) {
    companion object {
        fun of(h: Herd): Glance {
            val agents = h.agents
            val urgent = agents.firstOrNull { (_, t) -> t.needsAttention } ?: agents.firstOrNull { (_, t) -> t.statusWord == "done" }
                ?: agents.firstOrNull { (_, t) -> t.statusWord == "working" }
            val line = urgent?.let { (_, t) -> listOfNotNull(t.displayName, t.status?.msg?.takeIf { it.isNotBlank() }).joinToString(": ") }.orEmpty()
            return Glance(
                needs = agents.count { (_, t) -> t.needsAttention },
                working = agents.count { (_, t) -> t.statusWord == "working" },
                done = agents.count { (_, t) -> t.statusWord == "done" },
                line = line,
                key = urgent?.let { (m, t) -> m.key(t) },
                at = System.currentTimeMillis(),
            )
        }

        private fun prefs(c: Context) = c.getSharedPreferences("glance", Context.MODE_PRIVATE)

        fun load(c: Context) = prefs(c).let { p ->
            Glance(p.getInt("needs", 0), p.getInt("working", 0), p.getInt("done", 0), p.getString("line", "") ?: "", p.getString("key", null), p.getLong("at", 0))
        }

        private var last: Glance? = null

        /** Saves it and refreshes the widget and tile, when the numbers or the line changed. */
        fun publish(c: Context, g: Glance) {
            val prev = last ?: load(c)
            if (prev.copy(at = 0) == g.copy(at = 0)) return
            last = g
            prefs(c).edit().putInt("needs", g.needs).putInt("working", g.working).putInt("done", g.done)
                .putString("line", g.line).putString("key", g.key).putLong("at", g.at).apply()
            AgentsWidget.updateAll(c, g)
            runCatching { TileService.requestListeningState(c, ComponentName(c, AgentsTile::class.java)) }
        }

        fun openIntent(c: Context, key: String?): PendingIntent = Notifier.openApp(c, key)
    }
}

class AgentsWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val g = Glance.load(context)
        ids.forEach { manager.updateAppWidget(it, views(context, g)) }
    }

    companion object {
        fun updateAll(c: Context, g: Glance) {
            val m = AppWidgetManager.getInstance(c) ?: return
            val ids = m.getAppWidgetIds(ComponentName(c, AgentsWidget::class.java))
            if (ids.isEmpty()) return
            val v = views(c, g)
            ids.forEach { m.updateAppWidget(it, v) }
        }

        private fun views(c: Context, g: Glance) = RemoteViews(c.packageName, R.layout.widget_agents).apply {
            setTextViewText(R.id.widget_needs, "${g.needs}")
            setTextViewText(R.id.widget_working, "${g.working}")
            setTextViewText(R.id.widget_done, "${g.done}")
            setTextViewText(R.id.widget_line, g.line.ifBlank { L10n.str(R.string.more_widget_quiet) })
            // The time it last changed: a relative "5 minutes ago" would freeze, as widgets only redraw on a change.
            val title = if (g.at == 0L) "Rebanho" else "Rebanho · " + android.text.format.DateFormat.getTimeFormat(c).format(java.util.Date(g.at))
            setTextViewText(R.id.widget_title, title)
            setOnClickPendingIntent(R.id.widget_root, Glance.openIntent(c, g.key.takeIf { g.needs > 0 }))
        }
    }
}

/** A quick settings tile: lit while an agent needs you, with how many; a tap opens the app there. */
class AgentsTile : TileService() {
    override fun onStartListening() {
        val tile = qsTile ?: return
        val g = Glance.load(this)
        tile.label = if (g.needs > 0) L10n.plural(R.plurals.more_tile_needs, g.needs) else "Rebanho"
        val sub = when {
            g.needs > 0 -> g.line
            g.working > 0 -> L10n.plural(R.plurals.more_working_many, g.working)
            else -> L10n.str(R.string.more_widget_quiet)
        }
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = sub
        tile.state = if (g.needs > 0) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.icon = Icon.createWithResource(this, R.drawable.ic_launcher_foreground)
        tile.updateTile()
    }

    override fun onClick() {
        val g = Glance.load(this)
        val pi = Glance.openIntent(this, g.key.takeIf { g.needs > 0 })
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(pi)
        else {
            @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(
                Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .apply { g.key.takeIf { g.needs > 0 }?.let { putExtra(Notifier.EXTRA_TERMINAL, it) } },
            )
        }
    }
}
