package com.kakario.homecctv

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

/** 찍은 사진과 녹화 영상을 폰 갤러리의 HomeCCTV 폴더에 저장 */
object Gallery {
    fun save(ctx: Context, src: File, name: String, video: Boolean) {
        val mime = if (video) "video/mp4" else "image/jpeg"
        val dir = if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
        if (Build.VERSION.SDK_INT >= 29) {
            val v = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/HomeCCTV")
            }
            val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val uri = ctx.contentResolver.insert(base, v) ?: throw Exception("insert")
            ctx.contentResolver.openOutputStream(uri)!!.use { o -> src.inputStream().use { it.copyTo(o) } }
        } else {
            @Suppress("DEPRECATION")
            val folder = File(Environment.getExternalStoragePublicDirectory(dir), "HomeCCTV").apply { mkdirs() }
            val out = File(folder, name)
            src.copyTo(out, true)
            MediaScannerConnection.scanFile(ctx, arrayOf(out.path), arrayOf(mime), null)
        }
        src.delete()
    }
}
