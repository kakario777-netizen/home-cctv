package com.kakario.homecctv

import android.os.Build
import androidx.multidex.MultiDexApplication
import org.conscrypt.Conscrypt
import java.security.Security

class App : MultiDexApplication() {
    override fun onCreate() {
        super.onCreate()
        // 안드로이드 4.4~5.0은 기본 보안 연결이 낡아서 서버 접속이 막힐 수 있다 → 최신 TLS 제공자 사용
        if (Build.VERSION.SDK_INT < 22) {
            try { Security.insertProviderAt(Conscrypt.newProvider(), 1) } catch (_: Throwable) {}
        }
        Prefs.init(this)
    }
}
