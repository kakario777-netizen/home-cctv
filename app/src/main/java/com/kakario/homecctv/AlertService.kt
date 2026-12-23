package com.kakario.homecctv

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import org.json.JSONObject

/** 보는 폰: 앱을 닫아도 움직임 기록을 지켜보다가 새 기록이 생기면 알림을 띄운다. */
class AlertService : Service() {
    companion object {
        fun start(ctx: Context) {
            val i = Intent(ctx, AlertService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, AlertService::class.java)) }
    }

    private var listener: Rtdb.Listener? = null

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onCreate() {
        super.onCreate()
        Auth.init(this)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("alert_on", "알림 대기", NotificationManager.IMPORTANCE_MIN))
            nm.createNotificationChannel(NotificationChannel("motion", "움직임 감지", NotificationManager.IMPORTANCE_HIGH))
        }
        val n = NotificationCompat.Builder(this, "alert_on")
            .setSmallIcon(R.drawable.ic_bell).setContentTitle("움직임 알림 켜짐")
            .setPriority(NotificationCompat.PRIORITY_MIN).setOngoing(true).setContentIntent(open(0)).build()
        ServiceCompat.startForeground(this, 2, n, if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
        if (!Auth.loggedIn) { stopSelf(); return }
        listener = Rtdb.Listener("events") { check(nm) }.start()
    }

    private fun check(nm: NotificationManager) {
        val all = Rtdb.get("events") as? JSONObject
        var newest: JSONObject? = null
        for (k in all?.keys()?.asSequence()?.toList() ?: emptyList()) {
            val e = all!!.optJSONObject(k) ?: continue
            if (e.optLong("t") > (newest?.optLong("t") ?: 0L)) newest = e
        }
        val last = Prefs.lastAlert
        val e = newest
        if (last == 0L) { Prefs.lastAlert = e?.optLong("t") ?: 1L; return }
        if (e == null || e.optLong("t") <= last) return
        Prefs.lastAlert = e.optLong("t")
        if (e.optString("cam") == Prefs.cameraId) return
        nm.notify(3, NotificationCompat.Builder(this, "motion")
            .setSmallIcon(R.drawable.ic_cctv)
            .setContentTitle(e.optString("name"))
            .setContentText("움직임이 감지됐어요")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true).setContentIntent(open(1)).build())
    }

    private fun open(code: Int): PendingIntent {
        val f = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        val to = if (code == 0) MainActivity::class.java else EventsActivity::class.java
        return PendingIntent.getActivity(this, code, Intent(this, to), f)
    }

    override fun onDestroy() { listener?.stop(); super.onDestroy() }
}
