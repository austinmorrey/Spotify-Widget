package com.example.musicwidget

import android.app.AppOpsManager
import android.content.Context
import android.os.Process

/** "Usage access" is a special permission you switch on in Settings. It lets us see when the launcher comes to the front. */
object UsageAccess {
    fun granted(c: Context): Boolean {
        val ops = c.getSystemService(AppOpsManager::class.java)
        val mode = ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }
}
