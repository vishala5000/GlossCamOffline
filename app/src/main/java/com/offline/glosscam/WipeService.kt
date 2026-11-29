package com.offline.glosscam

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.Process

/** Kills the whole process (and therefore every pixel in RAM) when the task is swiped away. */
class WipeService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY
    override fun onTaskRemoved(rootIntent: Intent?) {
        Vault.wipe()
        stopSelf()
        Process.killProcess(Process.myPid())
    }
}
