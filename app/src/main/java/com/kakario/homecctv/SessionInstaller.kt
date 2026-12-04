package com.kakario.homecctv

import android.annotation.TargetApi
import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import java.io.File

/** 안드로이드 5.0+ 전용 설치(재설치 확인 화면 최소화). 4.4에서는 불리지 않는다. */
@TargetApi(21)
object SessionInstaller {
    fun install(act: Activity, file: File) {
        val installer = act.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("app", 0, file.length()).use { o ->
                file.inputStream().use { it.copyTo(o) }
                s.fsync(o)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pi = PendingIntent.getBroadcast(act, 7, Intent(act, InstallReceiver::class.java), flags)
            s.commit(pi.intentSender)
        }
    }
}
