package com.antigem.skillhub

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Ghi lại lỗi văng vào Download/SkillHub/crash-*.txt (đọc được bằng trình quản lý file hoặc agent AntiGem,
 * không cần adb). Đặt trong attachBaseContext để bắt cả lỗi lúc khởi động ContentProvider.
 */
class App : Application() {
    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { writeCrash(base, t, e) }
            prev?.uncaughtException(t, e)
        }
    }

    companion object {
        fun writeCrash(ctx: Context, t: Thread, e: Throwable) {
            val sw = StringWriter(); e.printStackTrace(PrintWriter(sw))
            val ver = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull()
            val text = buildString {
                append("SkillHub $ver crash\n")
                append("Thời gian: ${Date()}\nThiết bị: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})\n")
                append("Luồng: ${t.name}\n\n").append(sw)
            }
            val name = "crash-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt"
            if (Build.VERSION.SDK_INT >= 29) {
                val v = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/SkillHub")
                }
                ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)?.let { uri ->
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
                }
            } else {
                File(ctx.getExternalFilesDir(null), name).writeText(text)
            }
        }
    }
}
