package com.pocketguard.app;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/**
 * 1x1 Home-screen Widget that triggers sleep-without-lock directly via background broadcast
 * without launching any Activity or flash transition.
 */
public class PocketGuardWidgetProvider extends AppWidgetProvider {

    public static final String ACTION_WIDGET_SLEEP_NOW = "com.pocketguard.app.WIDGET_SLEEP_NOW";

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        for (int widgetId : appWidgetIds) {
            updateWidget(context, appWidgetManager, widgetId);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent != null && ACTION_WIDGET_SLEEP_NOW.equals(intent.getAction())) {
            GuardPrefs.appendLogRes(context, R.string.log_widget_sleep);
            PocketGuardService.startAction(context, PocketGuardService.ACTION_SLEEP_NOW);
        }
    }

    public static void updateAllWidgets(Context context) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(context);
        if (mgr == null) return;
        int[] ids = mgr.getAppWidgetIds(new ComponentName(context, PocketGuardWidgetProvider.class));
        if (ids == null || ids.length == 0) return;
        for (int id : ids) {
            updateWidget(context, mgr, id);
        }
    }

    private static void updateWidget(Context context, AppWidgetManager mgr, int widgetId) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_sleep_now);

        boolean active = GuardPrefs.isKeepAliveEnabled(context);
        boolean masking = PocketGuardService.isMaskShowing();
        int statusRes;
        int bgRes;
        if (masking) {
            statusRes = R.string.widget_status_mask;
            bgRes = R.drawable.bg_widget_mask;
        } else if (active) {
            statusRes = R.string.widget_status_active;
            bgRes = R.drawable.bg_widget_active;
        } else {
            statusRes = R.string.widget_status_idle;
            bgRes = R.drawable.bg_widget_idle;
        }

        views.setTextViewText(R.id.widget_status, context.getString(statusRes));
        views.setInt(R.id.widget_root, "setBackgroundResource", bgRes);

        Intent clickIntent = new Intent(context, PocketGuardWidgetProvider.class);
        clickIntent.setAction(ACTION_WIDGET_SLEEP_NOW);
        PendingIntent pi = PendingIntent.getBroadcast(
                context,
                0,
                clickIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        views.setOnClickPendingIntent(R.id.widget_root, pi);
        mgr.updateAppWidget(widgetId, views);
    }
}
