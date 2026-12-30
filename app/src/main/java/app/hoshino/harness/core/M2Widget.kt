package app.hoshino.harness.core

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import app.hoshino.harness.MainActivity
import app.hoshino.harness.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

// The launcher is another process: only the two scoped capabilities below may leave the app.
// In particular this type deliberately cannot represent an "allow" action or any request text.
internal data class WidgetReview(val review: PendingIntent, val deny: PendingIntent)
internal data class WidgetSnapshot(
    val connection: ConnectionState?,
    val running: Int,
    val reviews: List<WidgetReview>?,
)

/** Retains the original provider component so pinned widgets upgrade in place. */
class M2Widget : AppWidgetProvider() {
    override fun onEnabled(context: Context) { install(context) }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if (ids.isEmpty()) return
        observe(context.applicationContext)
        update(context, manager, ids)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle,
    ) {
        observe(context.applicationContext)
        synchronized(Companion) {
            manager.updateAppWidget(appWidgetId, views(context, appWidgetId, newOptions, read(context)))
        }
    }

    override fun onDisabled(context: Context) {
        synchronized(Companion) {
            watcher?.cancel()
            watcher = null
        }
    }

    companion object {
        private var watcher: Job? = null

        /** Called after Hoshino.client initialization; no foreground service, polling loop or disk snapshot. */
        fun install(context: Context) {
            val app = context.applicationContext
            val manager = AppWidgetManager.getInstance(app)
            val ids = manager.getAppWidgetIds(ComponentName(app, M2Widget::class.java))
            if (ids.isNotEmpty()) {
                observe(app)
                update(app, manager, ids)
            }
        }

        @Synchronized private fun observe(app: Context) {
            if (watcher?.isActive == true) return
            val client = currentClient() ?: return
            watcher = Hoshino.appScope.launch {
                // Session title/token/streaming changes must not cause launcher updates.
                val running = client.sessions.map { rows -> rows.count { it.running && !it.archived } }.distinctUntilChanged()
                combine(running, client.connection, M2Notifications.approvalChanges) { _, _, _ -> Unit }
                    .conflate()
                    .collect { withContext(Dispatchers.Main.immediate) { refresh(app) } }
            }
        }

        /** Public entry for explicit refreshes; nothing is read from the broker if nobody pinned a widget. */
        fun refresh(context: Context) {
            val app = context.applicationContext
            val manager = AppWidgetManager.getInstance(app)
            val ids = manager.getAppWidgetIds(ComponentName(app, M2Widget::class.java))
            if (ids.isNotEmpty()) update(app, manager, ids)
        }

        @Synchronized private fun update(context: Context, manager: AppWidgetManager, ids: IntArray) {
            val snapshot = read(context)
            for (id in ids) manager.updateAppWidget(id, views(context, id, manager.getAppWidgetOptions(id), snapshot))
        }

        private fun currentClient(): HarnessClient? = try {
            Hoshino.client
        } catch (_: UninitializedPropertyAccessException) { null }

        private fun read(context: Context): WidgetSnapshot {
            val client = currentClient()
            val reviews = try {
                M2Notifications.pendingApprovalActions(context).map { WidgetReview(it.review, it.deny) }
            } catch (_: RuntimeException) {
                null // A temporarily unavailable broker must not appear to have no approvals.
            }
            return WidgetSnapshot(client?.connection?.value, client?.sessions?.value?.count { it.running && !it.archived } ?: 0, reviews)
        }

        internal fun views(context: Context, id: Int, options: Bundle, state: WidgetSnapshot): RemoteViews {
            val rv = RemoteViews(context.packageName, R.layout.m2_widget)
            val home = options.getInt(AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY, AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN) ==
                AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN
            val smallHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT) in 1..109
            val smallWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) in 1..167
            val largeText = context.resources.configuration.fontScale > 1.3f
            // Starts blank and explicitly resets every mutable property: hosts can reapply on an old tree.
            rv.setViewVisibility(R.id.m2_widget_brand, if (smallHeight || largeText) View.GONE else View.VISIBLE)
            val items = state.reviews
            val first = if (home && state.connection != null) items?.firstOrNull() else null
            val actionable = first != null
            val guarded = !home || items == null || state.connection == null
            val status = when {
                !home -> context.getString(R.string.m2_widget_private)
                items == null || state.connection == null -> context.getString(R.string.m2_widget_unknown)
                items.isNotEmpty() && state.connection == ConnectionState.Connected ->
                    context.getString(R.string.m2_widget_counts, items.size, state.running)
                items.isNotEmpty() -> context.getString(R.string.m2_widget_pending, items.size)
                state.connection == ConnectionState.Connected && state.running > 0 ->
                    context.getString(R.string.m2_widget_running, state.running)
                state.connection == ConnectionState.Connected -> context.getString(R.string.m2_widget_idle)
                state.connection == ConnectionState.Connecting -> context.getString(R.string.m2_widget_connecting)
                state.connection == ConnectionState.Disconnected -> context.getString(R.string.m2_widget_offline)
                else -> context.getString(R.string.m2_widget_unknown)
            }
            val primaryLabel = when {
                actionable && items!!.size > 1 -> R.string.m2_widget_first
                actionable -> R.string.m2_widget_review
                guarded -> R.string.m2_widget_open
                else -> R.string.m2_widget_new
            }
            // Never grant even a single approval here. Multiple pending requests look identical on a
            // redacted surface, so don't even offer a one-tap denial in that state.
            val deny = if (!guarded && !smallWidth && !largeText) items?.singleOrNull()?.deny else null
            rv.setViewVisibility(R.id.m2_widget_deny, if (deny == null) View.GONE else View.VISIBLE)
            rv.setOnClickPendingIntent(R.id.m2_widget_deny, deny)
            // Replace capabilities before publishing the new state to a re-used launcher view.
            rv.setOnClickPendingIntent(R.id.m2_widget_new, first?.review ?: open(context, id, newTask = !guarded))
            rv.setTextViewText(R.id.m2_widget_new, context.getString(primaryLabel))
            rv.setTextViewText(R.id.m2_widget_status, status)
            return rv
        }

        private fun open(context: Context, id: Int, newTask: Boolean): PendingIntent {
            val action = if (newTask) "dev.hoshino.app.widget.NEW_TASK" else "dev.hoshino.app.widget.OPEN_APP"
            val intent = Intent(context, MainActivity::class.java).setAction(action)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (newTask) intent.putExtra("hoshino.new", true)
            return PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
    }
}
