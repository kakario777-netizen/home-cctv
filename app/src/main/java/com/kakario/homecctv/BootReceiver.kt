package com.kakario.homecctv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 폰을 껐다 켜면 카메라 모드였던 폰은 다시 카메라로 대기한다. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        Prefs.init(ctx)
        try { if (Prefs.alerts && Prefs.refreshToken != null) AlertService.start(ctx) } catch (_: Throwable) {}
        try {
            if (Prefs.cameraRunning && Prefs.refreshToken != null) CameraService.start(ctx)
        } catch (_: Throwable) {
            // 최신 안드로이드는 부팅 직후 카메라 서비스 시작을 막을 수 있음 → 앱을 열면 다시 켜짐
        }
    }
}
