package com.kakario.homecctv

import android.annotation.TargetApi
import android.content.Context
import android.graphics.Rect
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Build
import android.os.Handler
import android.view.Surface

/**
 * 플래시, 줌, 야간 밝기. WebRTC에는 이 기능이 없어서 열려 있는 카메라를 찾아 직접 설정한다.
 * 필드는 이름이 아니라 종류로 찾는다. 못 찾으면 false (영상에는 영향 없음).
 */
@Suppress("DEPRECATION")
object CamHw {
    fun apply(ctx: Context, capturer: Any, torch: Boolean, zoom: Int, night: Boolean): Boolean = try {
        val session = field(capturer) { it.type.name == "org.webrtc.CameraSession" }
        when {
            session == null -> false
            session.javaClass.name.endsWith("Camera1Session") -> old(session, torch, zoom, night)
            Build.VERSION.SDK_INT >= 21 -> Cam2.apply(ctx, session, torch, zoom, night)
            else -> false
        }
    } catch (_: Throwable) { false }

    fun field(o: Any, match: (java.lang.reflect.Field) -> Boolean): Any? {
        var k: Class<*>? = o.javaClass
        while (k != null && k != Any::class.java) {
            for (f in k.declaredFields) if (match(f)) { f.isAccessible = true; f.get(o)?.let { return it } }
            k = k.superclass
        }
        return null
    }

    private fun old(session: Any, torch: Boolean, zoom: Int, night: Boolean): Boolean {
        val cam = field(session) { it.type == android.hardware.Camera::class.java } as? android.hardware.Camera ?: return false
        val p = cam.parameters
        var ok = true
        val modes = p.supportedFlashModes ?: emptyList()
        if (modes.contains("torch")) p.flashMode = if (torch) "torch" else "off" else if (torch) ok = false
        if (p.isZoomSupported) p.zoom = p.maxZoom * zoom / 100
        p.exposureCompensation = if (night) p.maxExposureCompensation else 0
        cam.parameters = p
        return ok
    }
}

@TargetApi(21)
private object Cam2 {
    fun apply(ctx: Context, session: Any, torch: Boolean, zoom: Int, night: Boolean): Boolean {
        val dev = CamHw.field(session) { it.type == CameraDevice::class.java } as? CameraDevice ?: return false
        val cap = CamHw.field(session) { it.type == CameraCaptureSession::class.java } as? CameraCaptureSession ?: return false
        val surface = CamHw.field(session) { it.type == Surface::class.java } as? Surface ?: return false
        val handler = CamHw.field(session) { it.type == Handler::class.java } as? Handler
        val ch = (ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager).getCameraCharacteristics(dev.id)
        val hasFlash = ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        val b = dev.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
        b.addTarget(surface)
        b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
        if (hasFlash) b.set(CaptureRequest.FLASH_MODE, if (torch) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
        val ranges = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
        if (ranges != null && ranges.isNotEmpty()) {
            val pick = if (night) ranges.minWith(compareBy({ it.lower }, { it.upper }))
            else ranges.minWith(compareBy({ Math.abs(it.upper - 20) }, { it.lower }))
            b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, pick)
        }
        ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)?.let {
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, if (night) it.upper else 0)
        }
        val full = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val max = minOf(ch.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f, 8f)
        if (full != null && zoom > 0) {
            val z = 1f + (max - 1f) * zoom / 100f
            val w = (full.width() / z).toInt(); val h = (full.height() / z).toInt()
            val x = (full.width() - w) / 2; val y = (full.height() - h) / 2
            b.set(CaptureRequest.SCALER_CROP_REGION, Rect(x, y, x + w, y + h))
        }
        cap.setRepeatingRequest(b.build(), null, handler)
        return !torch || hasFlash
    }
}
