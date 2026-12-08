package com.buct.course.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.RemoteViews
import com.buct.course.R
import com.buct.course.manager.UserManager
import java.util.Calendar
import kotlin.math.roundToInt

/**
 * 桌面「今日课表」小组件：可左右切换查看任意一天（含考试），一键回到今天。
 * 静态卡片布局（weight 均分占满），根治 ListView 行渲染导致的顶部裁剪/底部留白/圆角切角。
 * 样式与周次小组件（ScheduleWidget）保持一致，自动跟随系统日期与深浅色主题。
 */
open class ScheduleDayWidget : AppWidgetProvider() {

    companion object {
        const val ACTION_DAY_PREV = "com.buct.course.widget.DAY_PREV"
        const val ACTION_DAY_NEXT = "com.buct.course.widget.DAY_NEXT"
        const val ACTION_DAY_TODAY = "com.buct.course.widget.DAY_TODAY"
        /** 内部定时刷新：下一节课结束/次日 00:05 唤醒，让已结束课程及时消失。 */
        const val ACTION_DAY_TICK = "com.buct.course.widget.DAY_TICK"

        // 1.0.9.15 之前已绑在 launcher 里的旧 PendingIntent 兼容。
        private const val LEGACY_ACTION_DAY_PREV = "com.tyust.course.widget.DAY_PREV"
        private const val LEGACY_ACTION_DAY_NEXT = "com.tyust.course.widget.DAY_NEXT"
        private const val LEGACY_ACTION_DAY_TODAY = "com.tyust.course.widget.DAY_TODAY"
        private const val PREFS = "day_widget_prefs"
        private const val KEY_OFFSET = "day_offset"
        private const val semesterStartDate = 1788192000000L

        // 桌面实际注册的仍是旧包名兼容壳；内部闹钟必须发给已注册的 receiver。
        private const val TICK_COMPONENT = "com.tyust.course.widget.ScheduleDayWidget"
        private const val TICK_REQUEST_CODE = 7013

        private val idCache = HashMap<String, Int>()

        private fun rid(context: Context, name: String): Int =
            idCache.getOrPut(name) { context.resources.getIdentifier(name, "id", context.packageName) }

        private fun dp(context: Context, value: Int): Int =
            (value * context.resources.displayMetrics.density).roundToInt()

        /**
         * 2×2 的判定不能只看 110dp 的 provider 最小值：
         * launcher 回传的是当前单元格实际尺寸，2 列通常约 140–170dp 宽，
         * 3 列约 220dp+；2 行高度约 270–300dp，3 行约 420dp+。
         */
        private fun isCompact(context: Context, appWidgetId: Int): Boolean {
            val options = runCatching {
                AppWidgetManager.getInstance(context).getAppWidgetOptions(appWidgetId)
            }.getOrNull() ?: return false
            val minWidth = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
            val minHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
            if (minWidth <= 0 && minHeight <= 0) return false
            return (minWidth in 1..199) || (minHeight in 1..299)
        }

        private fun tickPendingIntent(context: Context): PendingIntent {
            val intent = Intent()
                .setComponent(ComponentName(context.packageName, TICK_COMPONENT))
                .setAction(ACTION_DAY_TICK)
                .setData(Uri.parse("buctkb://widget/day/tick"))
            return PendingIntent.getBroadcast(
                context, TICK_REQUEST_CODE, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        /**
         * 计算并安排下一次重绘：优先取「今天下一件事结束 + 1 分钟」，
         * 没有则次日 00:05。使用 setAndAllowWhileIdle，避免 Android 14 精确闹钟权限。
         */
        fun scheduleNextRefresh(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            val pending = tickPendingIntent(context)
            val ids = WidgetProviders.dayIds(context, manager)
            if (ids.isEmpty()) {
                alarmManager.cancel(pending)
                return
            }
            var next = Long.MAX_VALUE
            for (id in ids) {
                val factory = ScheduleDayRemoteViewsFactory(
                    context,
                    Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                )
                factory.onDataSetChanged()
                next = minOf(next, factory.nextRefreshAt)
            }
            if (next != Long.MAX_VALUE) {
                runCatching {
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pending)
                }
            }
        }

        private fun cancelRefresh(context: Context) {
            context.getSystemService(AlarmManager::class.java)
                .cancel(tickPendingIntent(context))
        }

        /** 今天所在周（与周次小组件默认计算一致） */
        private fun getDefaultWeek(): Int {
            val now = System.currentTimeMillis()
            val diffMillis = now - semesterStartDate
            val diffDays = java.util.concurrent.TimeUnit.MILLISECONDS.toDays(diffMillis)
            return com.buct.course.schedule.ScheduleDates.weekNumber(diffDays, semesterStartDate)
        }

        fun getDayOffset(context: Context): Int {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return p.getInt(KEY_OFFSET, 0)
        }

        /** 构建完整静态卡片视图（主题 + 日期 + 卡组） */
        private fun buildViews(context: Context, appWidgetId: Int): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_schedule_day)

            // 主题跟随：与周次小组件同一套规则
            val themePrefs = context.getSharedPreferences("appearance_settings", Context.MODE_PRIVATE)
            val themeMode = themePrefs.getString("theme_mode", "system")
            val nightModeFlags = context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
            val systemDark = nightModeFlags == android.content.res.Configuration.UI_MODE_NIGHT_YES
            val isDarkMode = when (themeMode) {
                "light" -> false
                "dark" -> true
                else -> systemDark
            }

            UserManager.getInstance().init(context)
            val compact = isCompact(context, appWidgetId)
            val showTitle = WidgetConfigStore.showTitle(context, appWidgetId)
            val scale = WidgetTextSizes.scale(context)
            views.setTextViewText(
                R.id.widget_title,
                WidgetConfigStore.resolveTitle(context, appWidgetId, isDay = true)
            )
            views.setViewVisibility(R.id.widget_title, if (showTitle) View.VISIBLE else View.GONE)
            if (compact) {
                views.setViewPadding(R.id.widget_root, dp(context, 4), dp(context, 4), dp(context, 4), dp(context, 4))
            }

            val textColor = if (isDarkMode) android.graphics.Color.WHITE else android.graphics.Color.BLACK
            val bgColor = if (isDarkMode) android.graphics.Color.argb(180, 30, 30, 46) else android.graphics.Color.argb(180, 255, 255, 255)
            views.setInt(R.id.widget_root, "setBackgroundColor", bgColor)
            views.setTextColor(R.id.widget_title, textColor)
            views.setTextColor(R.id.widget_day_info, textColor)
            views.setTextColor(R.id.widget_prev_day, textColor)
            views.setTextColor(R.id.widget_next_day, textColor)

            // 所选日期：今天 + offset（无限前后切换）
            val offset = getDayOffset(context)
            val cal = Calendar.getInstance()
            cal.add(Calendar.DAY_OF_YEAR, offset)
            val month = cal.get(Calendar.MONTH) + 1
            val day = cal.get(Calendar.DAY_OF_MONTH)
            val weekdayIndex = ((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7) + 1 // 周一=1..周日=7
            val weekdayText = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")[weekdayIndex - 1]
            val diffDays = java.util.concurrent.TimeUnit.MILLISECONDS.toDays(cal.timeInMillis - semesterStartDate)
            val week = com.buct.course.schedule.ScheduleDates.weekNumber(diffDays, semesterStartDate)
            val dayInfo = if (compact) "${month}月${day}日 $weekdayText"
                else "${month}月${day}日 · $weekdayText · 第${week}周"
            views.setTextViewText(R.id.widget_day_info, dayInfo)

            // 导航按钮：必须发到当前实例真正绑定的 provider。
            // 老实例绑在 com.tyust.course.widget 兼容壳上；直接写 ScheduleDayWidget::class.java
            // 会指向未注册的新类，广播被系统丢弃，表现为左右箭头/回到今天完全没反应。
            val widgetProvider = WidgetProviders.providerFor(
                context, AppWidgetManager.getInstance(context), appWidgetId, isDay = true
            )
            fun pending(action: String, requestCode: Int): PendingIntent {
                val intent = Intent().setComponent(widgetProvider).setAction(action)
                return PendingIntent.getBroadcast(
                    context, requestCode, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            }
            views.setOnClickPendingIntent(R.id.widget_prev_day, pending(ACTION_DAY_PREV, 11))
            views.setOnClickPendingIntent(R.id.widget_next_day, pending(ACTION_DAY_NEXT, 12))
            // 中间日期本身就是「回到今天」入口；非今天时仍可点。
            views.setOnClickPendingIntent(R.id.widget_day_info, pending(ACTION_DAY_TODAY, 13))

            // 静态卡片：按当天课程/考试数量切换卡组（weight 均分占满）
            // 把实例 id 传进去：工厂要按这个 id 读实例配置的账号
            val factory = ScheduleDayRemoteViewsFactory(
                context,
                Intent().putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            )
            factory.onDataSetChanged()
            val cards = factory.buildDayCards()
            val n = cards.size
            if (n == 0) {
                // 空态：单卡组，提示文本
                for (g in 1..6) {
                    views.setViewVisibility(rid(context, "day_cards_$g"), if (g == 1) View.VISIBLE else View.GONE)
                }
                views.setInt(rid(context, "dc1_card1_root"), "setBackgroundResource", R.drawable.widget_exam_bg)
                views.setTextViewText(rid(context, "dc1_card1_name"), factory.emptyMessage)
                views.setTextViewText(rid(context, "dc1_card1_time"), "")
                views.setTextViewText(rid(context, "dc1_card1_loc"), "")
                views.setTextViewTextSize(rid(context, "dc1_card1_name"), android.util.TypedValue.COMPLEX_UNIT_SP, 14f * scale)
                views.setTextViewTextSize(rid(context, "dc1_card1_time"), android.util.TypedValue.COMPLEX_UNIT_SP, 12f * scale)
                views.setViewVisibility(rid(context, "dc1_card1_loc"), View.GONE)
            } else {
                val shown = n.coerceAtMost(6)
                for (g in 1..6) {
                    views.setViewVisibility(rid(context, "day_cards_$g"), if (g == shown) View.VISIBLE else View.GONE)
                }
                // 按当天卡片数量动态缩放字号/内边距，避免内容被卡片高度吞掉。
                // 2×2 再降 2sp、隐藏地点行，否则 110dp 高度装不下三行。
                var nameSize = when { shown <= 2 -> 14f; shown == 3 -> 13f; shown == 4 -> 12f; else -> 11f }
                var timeSize = when { shown <= 2 -> 12f; shown == 3 -> 11f; shown == 4 -> 10f; else -> 9f }
                var locSize = when { shown <= 2 -> 11f; shown == 3 -> 10f; shown == 4 -> 9f; else -> 8f }
                if (compact) {
                    nameSize = (nameSize - 2f).coerceAtLeast(8f)
                    timeSize = (timeSize - 2f).coerceAtLeast(7f)
                    locSize = (locSize - 2f).coerceAtLeast(7f)
                }
                val cardPad = if (compact) dp(context, 4)
                    else if (shown >= 5) 4 else if (shown == 4) 6 else 10
                for (i in 0 until shown) {
                    val card = cards[i]
                    val p = "dc${shown}_card${i + 1}"
                    views.setTextViewText(rid(context, "${p}_name"), card.name)
                    views.setTextViewText(rid(context, "${p}_time"), card.time)
                    views.setTextViewText(rid(context, "${p}_loc"), card.loc)
                    views.setInt(rid(context, "${p}_root"), "setBackgroundResource", card.bgRes)
                    views.setViewVisibility(rid(context, "${p}_loc"), if (compact) View.GONE else View.VISIBLE)
                    if (compact) {
                        views.setInt(rid(context, "${p}_name"), "setMaxLines", 1)
                    }
                    views.setTextViewTextSize(rid(context, "${p}_name"), android.util.TypedValue.COMPLEX_UNIT_SP, nameSize * scale)
                    views.setTextViewTextSize(rid(context, "${p}_time"), android.util.TypedValue.COMPLEX_UNIT_SP, timeSize * scale)
                    views.setTextViewTextSize(rid(context, "${p}_loc"), android.util.TypedValue.COMPLEX_UNIT_SP, locSize * scale)
                    views.setViewPadding(
                        rid(context, "${p}_root"), cardPad, (cardPad * 0.6f).toInt(),
                        cardPad, (cardPad * 0.6f).toInt()
                    )
                }
            }

            // 点击卡片/标题跳转到 app；标题单独进「小组件配置」
            val clickIntent = Intent(context, com.buct.course.MainActivity::class.java)
            val clickPendingIntent = PendingIntent.getActivity(
                context, 0, clickIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val configIntent = Intent(context, com.buct.course.ui.widget.WidgetConfigActivity::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                putExtra(com.buct.course.ui.widget.WidgetConfigActivity.EXTRA_IS_DAY, true)
            }
            val configPendingIntent = PendingIntent.getActivity(
                context, appWidgetId + 2000, configIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_title, configPendingIntent)
            for (g in 1..6) {
                for (k in 1..g) {
                    views.setOnClickPendingIntent(rid(context, "dc${g}_card${k}_root"), clickPendingIntent)
                }
            }

            // DAY_ROOT 只含固定头部；卡片字号已在上面的动态逻辑里乘过 scale，不能再被覆盖。
            WidgetTextSizes.apply(views, WidgetTextSizes.DAY_ROOT, scale)
            if (compact) {
                views.setTextViewTextSize(R.id.widget_title, android.util.TypedValue.COMPLEX_UNIT_SP, 14f * scale)
                views.setTextViewTextSize(R.id.widget_day_info, android.util.TypedValue.COMPLEX_UNIT_SP, 11f * scale)
                views.setTextViewTextSize(R.id.widget_prev_day, android.util.TypedValue.COMPLEX_UNIT_SP, 12f * scale)
                views.setTextViewTextSize(R.id.widget_next_day, android.util.TypedValue.COMPLEX_UNIT_SP, 12f * scale)
            }
            return views
        }

        fun updateAppWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int
        ) {
            val views = buildViews(context, appWidgetId)
            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (appWidgetId in appWidgetIds) {
            updateAppWidget(context, appWidgetManager, appWidgetId)
        }
        scheduleNextRefresh(context)
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        scheduleNextRefresh(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        cancelRefresh(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_DAY_PREV, LEGACY_ACTION_DAY_PREV,
            ACTION_DAY_NEXT, LEGACY_ACTION_DAY_NEXT,
            ACTION_DAY_TODAY, LEGACY_ACTION_DAY_TODAY -> {
                val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val current = prefs.getInt(KEY_OFFSET, 0)
                val next = when (intent.action) {
                    ACTION_DAY_PREV, LEGACY_ACTION_DAY_PREV -> current - 1
                    ACTION_DAY_NEXT, LEGACY_ACTION_DAY_NEXT -> current + 1
                    else -> 0
                }
                prefs.edit().putInt(KEY_OFFSET, next).apply()
                val appWidgetManager = AppWidgetManager.getInstance(context)
                val ids = WidgetProviders.dayIds(context, appWidgetManager)
                // 增量刷新：静态视图整体 partial 更新（日期 + 卡组 + 卡片内容）
                for (id in ids) {
                    val views = buildViews(context, id)
                    appWidgetManager.partiallyUpdateAppWidget(intArrayOf(id), views)
                }
                scheduleNextRefresh(context)
            }
            ACTION_DAY_TICK -> {
                val appWidgetManager = AppWidgetManager.getInstance(context)
                val ids = WidgetProviders.dayIds(context, appWidgetManager)
                onUpdate(context, appWidgetManager, ids)
            }
            ScheduleWidget.ACTION_REFRESH -> {
                val appWidgetManager = AppWidgetManager.getInstance(context)
                val ids = WidgetProviders.dayIds(context, appWidgetManager)
                onUpdate(context, appWidgetManager, ids)
            }
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        for (id in appWidgetIds) {
            WidgetConfigStore.clear(context, id)
        }
    }
}
