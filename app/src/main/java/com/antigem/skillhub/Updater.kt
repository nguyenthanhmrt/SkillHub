package com.antigem.skillhub

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class ReleaseInfo(
    val tag: String,
    val version: String,
    val name: String,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long,
    val htmlUrl: String,
)

/**
 * Kiểm tra & tải bản APK mới từ GitHub Releases.
 * Mặc định kiểm tra repo nguyenthanhmrt/SkillHub (đổi được trong Cài đặt).
 */
object Updater {
    const val DEFAULT_REPO = "nguyenthanhmrt/SkillHub"
    private const val CHECK_INTERVAL_MS = 6L * 3600L * 1000L

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE)

    fun repo(ctx: Context): String = prefs(ctx).getString("updateRepo", DEFAULT_REPO)!!.trim().ifEmpty { DEFAULT_REPO }
    fun setRepo(ctx: Context, r: String) = prefs(ctx).edit().putString("updateRepo", r.trim().removePrefix("https://github.com/").trim('/')).apply()

    fun autoCheck(ctx: Context): Boolean = prefs(ctx).getBoolean("autoUpdate", true)
    fun setAutoCheck(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("autoUpdate", on).apply()

    fun currentVersion(ctx: Context): String =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "1.0.0" }.getOrDefault("1.0.0")

    /** So sánh phiên bản dạng semver (vd. "1.10.0" > "1.9.1"). */
    fun isNewer(remote: String, local: String): Boolean {
        fun parts(s: String) = s.trim().removePrefix("v").removePrefix("V")
            .substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val r = parts(remote); val l = parts(local)
        val n = maxOf(r.size, l.size)
        for (i in 0 until n) {
            val rv = r.getOrElse(i) { 0 }; val lv = l.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return false
    }

    sealed class CheckResult {
        data class UpdateAvailable(val info: ReleaseInfo) : CheckResult()
        data class UpToDate(val current: String, val latest: String) : CheckResult()
        data class Error(val message: String) : CheckResult()
    }

    /**
     * Kiểm tra bản phát hành mới nhất trên GitHub Releases.
     * Nếu [force] = false (tự kiểm tra lúc mở app) thì bỏ qua nếu mới kiểm tra trong vòng 6 giờ.
     */
    suspend fun check(ctx: Context, force: Boolean = false): CheckResult? = withContext(Dispatchers.IO) {
        val p = prefs(ctx)
        val now = System.currentTimeMillis()
        if (!force && now - p.getLong("lastUpdateCheck", 0L) < CHECK_INTERVAL_MS) return@withContext null

        val r = repo(ctx)
        val tok = p.getString("ghToken", "")!!.trim()
        val url = "https://api.github.com/repos/$r/releases/latest"
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 20000
        c.setRequestProperty("User-Agent", "SkillHub-Android")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        if (tok.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $tok")
        try {
            val code = c.responseCode
            if (code == 404) return@withContext CheckResult.Error(trf("Chưa có bản phát hành nào trên {0}", r))
            if (code == 403 || code == 429) return@withContext CheckResult.Error(tr("Hết hạn mức GitHub API. Thử lại sau."))
            if (code !in 200..299) return@withContext CheckResult.Error("HTTP $code")

            p.edit().putLong("lastUpdateCheck", now).apply()
            val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val tag = o.optString("tag_name")
            val ver = tag.removePrefix("v").removePrefix("V")
            val cur = currentVersion(ctx)
            if (!isNewer(ver, cur)) return@withContext CheckResult.UpToDate(cur, ver.ifEmpty { cur })

            val assets = o.optJSONArray("assets")
            var apkUrl = ""; var apkSize = 0L
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    val n = a.optString("name").lowercase()
                    if (n.endsWith(".apk")) {
                        apkUrl = a.optString("browser_download_url")
                        apkSize = a.optLong("size")
                        if ("arm64" in n) break
                    }
                }
            }
            val info = ReleaseInfo(
                tag = tag, version = ver,
                name = o.optString("name").ifBlank { tag },
                notes = o.optString("body").trim(),
                apkUrl = apkUrl, apkSize = apkSize,
                htmlUrl = o.optString("html_url").ifBlank { "https://github.com/$r/releases" },
            )
            CheckResult.UpdateAvailable(info)
        } catch (e: Exception) {
            CheckResult.Error(e.message ?: tr("Không kiểm tra được cập nhật"))
        } finally {
            c.disconnect()
        }
    }

    /** Tải file APK (tự xử lý redirect HTTPS của GitHub) vào cacheDir/SkillHub-update.apk. */
    suspend fun download(ctx: Context, url: String, onProgress: (Long, Long) -> Unit): File = withContext(Dispatchers.IO) {
        var cur = url
        var conn: HttpURLConnection? = null
        repeat(6) {
            val c = URL(cur).openConnection() as HttpURLConnection
            c.connectTimeout = 20000; c.readTimeout = 60000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "SkillHub-Android")
            val code = c.responseCode
            if (code in 301..308) {
                val loc = c.getHeaderField("Location") ?: error("Redirect missing Location")
                c.disconnect()
                cur = URL(URL(cur), loc).toString()
            } else {
                conn = c
                return@repeat
            }
        }
        val c = conn ?: error("Quá nhiều chuyển hướng")
        try {
            if (c.responseCode !in 200..299) error("HTTP ${c.responseCode}")
            val total = c.contentLengthLong
            val out = File(ctx.cacheDir, "SkillHub-update.apk")
            val tmp = File(ctx.cacheDir, "SkillHub-update.apk.part")
            c.inputStream.use { inp ->
                FileOutputStream(tmp).use { fos ->
                    val buf = ByteArray(16384)
                    var got = 0L; var lastEmit = 0L
                    while (true) {
                        val n = inp.read(buf); if (n <= 0) break
                        fos.write(buf, 0, n); got += n
                        val now = System.currentTimeMillis()
                        if (now - lastEmit > 120 || got == total) {
                            lastEmit = now
                            withContext(Dispatchers.Main) { onProgress(got, total) }
                        }
                    }
                }
            }
            if (out.exists()) out.delete()
            tmp.renameTo(out)
            out
        } finally {
            c.disconnect()
        }
    }

    /** Mở trình cài đặt hệ thống cho file APK đã tải; trả về false nếu cần người dùng cấp quyền cài ứng dụng. */
    fun install(ctx: Context, apk: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ctx.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(ctx, tr("Hãy bật cho phép cài ứng dụng từ SkillHub rồi quay lại bấm Cài đặt"), Toast.LENGTH_LONG).show()
            val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
            return false
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", apk)
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(i)
        return true
    }
}
