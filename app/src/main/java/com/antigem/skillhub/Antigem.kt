package com.antigem.skillhub

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject

/**
 * Cài skill vào AntiGem (ai.antigem): AntiGem nạp skill toàn cục từ ~/.gemini/config/skills
 * và skill theo dự án từ ~/projects/.agent/skills. SkillHub không ghi được vào thư mục của app khác,
 * nên gửi cho agent AntiGem một yêu cầu kèm lệnh shell cài đặt (qua Intent chia sẻ chuẩn của Android).
 */
object Antigem {
    const val PKG = "ai.antigem"
    const val GLOBAL_DIR = "~/.gemini/config/skills"
    const val PROJECT_DIR = "~/projects/.agent/skills"

    fun dir(global: Boolean) = if (global) GLOBAL_DIR else PROJECT_DIR
    private fun cmdDir(global: Boolean) = dir(global).replace("~", "\$HOME")

    private fun safe(n: String) = n.replace(Regex("[^A-Za-z0-9._-]"), "-")

    /** Lệnh liệt kê skill đã cài (tên:mtime của SKILL.md) rồi mở deep link skillhub://installed để SkillHub cập nhật. */
    val syncCmd: String = """
        |ls_sk() { [ -d "${'$'}1" ] && (cd "${'$'}1" && for d in */; do d="${'$'}{d%/}"; [ -f "${'$'}d/SKILL.md" ] && \
        |case "${'$'}d" in *[!A-Za-z0-9._-]*) ;; *) printf '%s:%s,' "${'$'}d" "${'$'}(stat -c %Y "${'$'}d/SKILL.md")";; esac; done); }; \
        |termux-open "skillhub://installed?g=${'$'}(ls_sk "${'$'}HOME/.gemini/config/skills")&p=${'$'}(ls_sk "${'$'}HOME/projects/.agent/skills")&t=${'$'}(date +%s)"
    """.trimMargin()

    fun syncPrompt() = "Hãy đồng bộ danh sách Agent Skills đã cài trong AntiGem sang app SkillHub: chạy lệnh sau (nó mở lại SkillHub bằng deep link). " +
        "Nếu lệnh termux-open không mở được app, hãy in ra đường link skillhub://… để tôi bấm.\n\n```bash\n$syncCmd\n```"

    fun uninstallCmd(name: String, global: Boolean) = "rm -rf \"${cmdDir(global)}/${safe(name)}\" && echo \"Đã gỡ ${safe(name)}\" && \\\n$syncCmd"

    fun uninstallPrompt(name: String, global: Boolean) = "Hãy gỡ Agent Skill \"$name\" khỏi AntiGem (${dir(global)}) bằng lệnh sau, rồi xác nhận:\n\n```bash\n" +
        uninstallCmd(name, global) + "\n```"

    fun skillCmd(s: Skill, global: Boolean): String = skillCmdOnly(s, global) + " && \\\n" + syncCmd

    fun repoCmd(full: String, global: Boolean): String = repoCmdOnly(full, global) + "; \\\n" + syncCmd

    private fun skillCmdOnly(s: Skill, global: Boolean): String {
        val d = cmdDir(global); val name = safe(s.skillId)
        val url = "https://github.com/${s.source}.git"
        return if (s.folder.isBlank()) """
            |d="${'$'}TMPDIR/sk_${'$'}${'$'}" && git clone -q --depth 1 $url "${'$'}d" && rm -rf "${'$'}d/.git" && \
            |mkdir -p $d && rm -rf $d/$name && mv "${'$'}d" $d/$name && echo "Đã cài $name vào $d"
        """.trimMargin()
        else """
            |d="${'$'}TMPDIR/sk_${'$'}${'$'}" && git clone -q --depth 1 --filter=blob:none --sparse $url "${'$'}d" && \
            |git -C "${'$'}d" sparse-checkout set "${s.folder}" && mkdir -p $d && rm -rf $d/$name && \
            |cp -r "${'$'}d/${s.folder}" $d/$name && rm -rf "${'$'}d" && echo "Đã cài $name vào $d"
        """.trimMargin()
    }

    private fun repoCmdOnly(full: String, global: Boolean): String {
        val d = cmdDir(global)
        return """
            |d="${'$'}TMPDIR/sk_${'$'}${'$'}" && git clone -q --depth 1 https://github.com/$full.git "${'$'}d" && mkdir -p $d && \
            |find "${'$'}d" -name SKILL.md -not -path '*/.git/*' | while read -r f; do s="${'$'}(dirname "${'$'}f")"; \
            |n="${'$'}(basename "${'$'}s")"; rm -rf "$d/${'$'}n"; cp -r "${'$'}s" "$d/${'$'}n"; echo "+ ${'$'}n"; done; rm -rf "${'$'}d"
        """.trimMargin()
    }

    fun skillPrompt(s: Skill, global: Boolean) = buildString {
        append("Hãy cài Agent Skill \"${s.name}\" (repo ${s.source}")
        if (s.folder.isNotBlank()) append(", thư mục ${s.folder}")
        append(") vào AntiGem, ").append(if (global) "phạm vi toàn cục ($GLOBAL_DIR)" else "phạm vi dự án ($PROJECT_DIR)")
        append(". Chạy lệnh sau, rồi kiểm tra file SKILL.md đã có và báo lại cho tôi:\n\n```bash\n")
        append(skillCmd(s, global)).append("\n```\n\nNguồn: https://github.com/${s.source}")
    }

    fun repoPrompt(full: String, count: Int, global: Boolean) = buildString {
        append("Hãy cài toàn bộ Agent Skills trong repo $full")
        if (count > 0) append(" (khoảng $count skill)")
        append(" vào AntiGem, ").append(if (global) "phạm vi toàn cục ($GLOBAL_DIR)" else "phạm vi dự án ($PROJECT_DIR)")
        append(". Chạy lệnh sau rồi liệt kê các skill đã cài:\n\n```bash\n").append(repoCmd(full, global)).append("\n```")
    }

    fun installed(ctx: Context) = ctx.packageManager.getLaunchIntentForPackage(PKG) != null

    /** Gửi yêu cầu sang AntiGem; nếu AntiGem không nhận chia sẻ thì chép vào bộ nhớ tạm và mở AntiGem. */
    fun send(ctx: Context, prompt: String) {
        val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, prompt)
            .setPackage(PKG).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ctx.startActivity(share)
            return
        } catch (_: ActivityNotFoundException) {
        } catch (_: SecurityException) {
        }
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("AntiGem", prompt))
        val launch = ctx.packageManager.getLaunchIntentForPackage(PKG)
        if (launch != null) {
            Toast.makeText(ctx, tr("Đã chép yêu cầu — dán vào khung chat AntiGem"), Toast.LENGTH_LONG).show()
            ctx.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } else {
            Toast.makeText(ctx, tr("Không thấy AntiGem trên máy. Đã chép yêu cầu vào bộ nhớ tạm."), Toast.LENGTH_LONG).show()
        }
    }
}


/** Danh sách skill đã cài trong AntiGem, nhận qua deep link skillhub://installed?g=ten:mtime,…&p=…&t=… */
object Installed {
    var global by mutableStateOf<Map<String, Long>>(emptyMap())
    var project by mutableStateOf<Map<String, Long>>(emptyMap())
    var syncedAt by mutableStateOf(0L)
    private lateinit var ctx: Context

    fun init(c: Context) {
        ctx = c.applicationContext
        runCatching {
            val o = JSONObject(ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).getString("installed", "{}")!!)
            global = o.optJSONObject("g")?.let { j -> j.keys().asSequence().associateWith { j.getLong(it) } } ?: emptyMap()
            project = o.optJSONObject("p")?.let { j -> j.keys().asSequence().associateWith { j.getLong(it) } } ?: emptyMap()
            syncedAt = o.optLong("t")
        }
    }

    private fun parse(v: String?): Map<String, Long> = v.orEmpty().split(',').mapNotNull {
        val i = it.lastIndexOf(':'); if (i <= 0) null else it.substring(0, i).trim() to (it.substring(i + 1).toLongOrNull() ?: 0L)
    }.filter { it.first.isNotEmpty() }.toMap()

    /** Trả về số skill nhận được, hoặc -1 nếu không phải link đồng bộ. */
    fun ingest(uri: Uri?): Int {
        if (uri == null || uri.scheme != "skillhub" || uri.host != "installed") return -1
        global = parse(uri.getQueryParameter("g")); project = parse(uri.getQueryParameter("p"))
        syncedAt = uri.getQueryParameter("t")?.toLongOrNull() ?: (System.currentTimeMillis() / 1000)
        val o = JSONObject().put("g", JSONObject(global as Map<*, *>)).put("p", JSONObject(project as Map<*, *>)).put("t", syncedAt)
        ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).edit().putString("installed", o.toString()).apply()
        return global.size + project.size
    }

    val count get() = global.size + project.size

    /** null nếu chưa cài; true = toàn cục. */
    fun scope(skillId: String): Boolean? = when (skillId) { in global -> true; in project -> false; else -> null }

    fun installedAt(skillId: String): Long = global[skillId] ?: project[skillId] ?: 0L

    /** Ngày cập nhật trên GitHub mới hơn ngày cài => có bản mới. */
    fun outdated(s: Skill): Boolean {
        val at = installedAt(s.skillId); if (at == 0L || s.updated.length != 10) return false
        val d = java.time.Instant.ofEpochSecond(at).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
        return s.updated > d
    }

    fun date(skillId: String): String {
        val at = installedAt(skillId); if (at == 0L) return ""
        return java.time.Instant.ofEpochSecond(at).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
    }
}
