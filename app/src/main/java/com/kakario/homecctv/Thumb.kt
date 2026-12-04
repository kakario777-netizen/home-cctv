package com.kakario.homecctv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.util.Base64
import org.webrtc.VideoFrame
import java.io.ByteArrayOutputStream

/** 카메라 한 장면을 목록용 작은 사진(가로 320 안팎 JPEG)으로 만든다. */
object Thumb {
    fun toBase64Jpeg(frame: VideoFrame, maxW: Int = 320): String {
        val i420 = frame.buffer.toI420()
        val jpeg: ByteArray
        try {
            val w = i420.width
            val h = i420.height
            val step = maxOf(1, w / maxW)
            val ow = (w / step) and 1.inv()
            val oh = (h / step) and 1.inv()
            val nv21 = ByteArray(ow * oh * 3 / 2)
            val y = i420.dataY; val u = i420.dataU; val v = i420.dataV
            val sy = i420.strideY; val su = i420.strideU; val sv = i420.strideV
            for (r in 0 until oh) {
                val row = r * step * sy
                for (c in 0 until ow) nv21[r * ow + c] = y.get(row + c * step)
            }
            var idx = ow * oh
            for (r in 0 until oh / 2) {
                val sr = r * step
                for (c in 0 until ow / 2) {
                    val sc = c * step
                    nv21[idx++] = v.get(sr * sv + sc)
                    nv21[idx++] = u.get(sr * su + sc)
                }
            }
            val out = ByteArrayOutputStream()
            YuvImage(nv21, ImageFormat.NV21, ow, oh, null).compressToJpeg(Rect(0, 0, ow, oh), 70, out)
            jpeg = out.toByteArray()
        } finally {
            i420.release()
        }
        val rot = frame.rotation
        val bytes = if (rot % 360 == 0) jpeg else {
            val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
            val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot.toFloat()) }, true)
            val out = ByteArrayOutputStream()
            rotated.compress(Bitmap.CompressFormat.JPEG, 70, out)
            out.toByteArray()
        }
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    fun decode(b64: String): Bitmap? = try {
        val b = Base64.decode(b64, Base64.NO_WRAP)
        BitmapFactory.decodeByteArray(b, 0, b.size)
    } catch (_: Exception) { null }
}
