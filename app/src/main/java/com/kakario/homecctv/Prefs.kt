package com.kakario.homecctv

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 앱 설정 저장. 로그인 토큰은 안드로이드 Keystore 키로 암호화해 둔다(안드로이드 6.0+).
 * 앱 전용 저장소라 다른 앱은 못 읽고, 구글 자동 백업에서도 빠져 있다(allowBackup=false).
 */
object Prefs {
    private var sp: SharedPreferences? = null
    private const val KEY_ALIAS = "homecctv_prefs_key"

    fun init(ctx: Context) {
        if (sp == null) sp = ctx.applicationContext.getSharedPreferences("prefs", Context.MODE_PRIVATE)
    }

    private fun p() = sp!!

    var uid: String?
        get() = p().getString("uid", null)
        set(v) = p().edit().putString("uid", v).apply()
    var email: String?
        get() = p().getString("email", null)
        set(v) = p().edit().putString("email", v).apply()
    var refreshToken: String?
        get() = p().getString("rt", null)?.let { decrypt(it) }
        set(v) = p().edit().putString("rt", v?.let { encrypt(it) }).apply()
    var cameraName: String?
        get() = p().getString("cam_name", null)
        set(v) = p().edit().putString("cam_name", v).apply()
    var viewerMuted: Boolean
        get() = p().getBoolean("viewer_muted", false)
        set(v) = p().edit().putBoolean("viewer_muted", v).apply()
    var nameDirty: Boolean
        get() = p().getBoolean("name_dirty", false)
        set(v) = p().edit().putBoolean("name_dirty", v).apply()
    var frontCamera: Boolean
        get() = p().getBoolean("front", false)
        set(v) = p().edit().putBoolean("front", v).apply()
    var resolution: Int
        get() = p().getInt("res", 720)
        set(v) = p().edit().putInt("res", v).apply()
    var alerts: Boolean
        get() = p().getBoolean("alerts", false)
        set(v) = p().edit().putBoolean("alerts", v).apply()
    var lastAlert: Long
        get() = p().getLong("last_alert", 0)
        set(v) = p().edit().putLong("last_alert", v).apply()
    var cameraRunning: Boolean
        get() = p().getBoolean("cam_running", false)
        set(v) = p().edit().putBoolean("cam_running", v).apply()

    /** 여러 작업이 동시에 처음 부르면 번호가 두 개 생겨 한 폰이 두 대로 보이므로 잠근다 */
    val cameraId: String
        @Synchronized get() {
            var id = p().getString("cam_id", null)
            if (id == null) {
                id = UUID.randomUUID().toString().replace("-", "").take(16)
                p().edit().putString("cam_id", id).apply()
            }
            return id
        }

    fun clearLogin() {
        p().edit().remove("uid").remove("rt").apply()
    }

    private fun key(): SecretKey? {
        if (Build.VERSION.SDK_INT < 23) return null
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (ks.getKey(KEY_ALIAS, null) as? SecretKey) ?: KeyGenerator
                .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                    init(
                        KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                            .build()
                    )
                    generateKey()
                }
        } catch (_: Throwable) { null }
    }

    private fun encrypt(plain: String): String {
        val k = key() ?: return "p:$plain"
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, k)
            val ct = c.doFinal(plain.toByteArray(Charsets.UTF_8))
            "k:" + Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP)
        } catch (_: Throwable) { "p:$plain" }
    }

    private fun decrypt(stored: String): String? {
        if (stored.startsWith("p:")) return stored.substring(2)
        if (!stored.startsWith("k:")) return null
        val parts = stored.split(":")
        if (parts.size != 3) return null
        val k = key() ?: return null
        return try {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, Base64.decode(parts[1], Base64.NO_WRAP)))
            String(c.doFinal(Base64.decode(parts[2], Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (_: Throwable) { null }
    }
}
