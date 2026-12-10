package com.example.musicwidget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle

class MusicWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        WidgetRenderer.fullUpdate(context)
        if (SpotifyAuth.isSignedIn(context)) PlayerService.start(context.applicationContext)
    }

    // Called when you resize the widget: redo the layout maths.
    override fun onAppWidgetOptionsChanged(
        context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle
    ) {
        WidgetRenderer.fullUpdate(context)
    }
}
