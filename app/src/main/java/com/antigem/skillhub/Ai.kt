package com.antigem.skillhub

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Tóm tắt skill / repo bằng AI miễn phí (Pollinations.ai, API tương thích OpenAI, không cần key).
 * Kết quả lưu đệm theo (loại, id, ngôn ngữ) để không gọi lại.
 */
object Ai {
    private const val URL_CHAT = "https://text.pollinations.ai/openai"
    private lateinit var file: File
    private val cache = HashMap<String, String>()

    fun init(ctx: Context) {
        apiKey = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).getString("polliKey", "")!!
        file = File(ctx.filesDir, "ai_cache.json")
        if (file.exists()) runCatching { JSONObject(file.readText()).let { o -> o.keys().forEach { cache[it] = o.getString(it) } } }
    }

    /** Ngôn ngữ tóm tắt: theo "Dịch nội dung", nếu tắt thì theo ngôn ngữ giao diện. */
    fun lang(): String = (if (I18n.content == "off") I18n.ui else I18n.content).let { langName(it) }

    fun cached(key: String) = cache["$key|${lang()}"]

    fun clear() { cache.clear(); runCatching { file.delete() } }

    fun cacheSize() = cache.size

    /** Thông báo khi đang chờ lượt miễn phí (hiện trên giao diện). */
    var waitStatus by androidx.compose.runtime.mutableStateOf("")
    var apiKey: String = ""

    private fun call(system: String, user: String): String {
        repeat(3) { attempt ->
            try { return callOnce(system, user) } catch (e: FreeLimit) {
                if (attempt == 2) throw RuntimeException(tr("AI miễn phí giới hạn 1 câu trả lời mỗi 45 giây. Thử lại sau ít giây."))
                for (left in e.seconds downTo 1) { waitStatus = trf("Đang chờ lượt AI miễn phí… {0}s", left); Thread.sleep(1000) }
                waitStatus = ""
            }
        }
        error("unreachable")
    }

    private class FreeLimit(val seconds: Int) : Exception()

    private fun callOnce(system: String, user: String): String {
        val body = JSONObject().put("model", "openai").put("temperature", 0.3)
            .put("messages", JSONArray().put(JSONObject().put("role", "system").put("content", system))
                .put(JSONObject().put("role", "user").put("content", user)))
        val c = URL(URL_CHAT).openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true
        c.connectTimeout = 20000; c.readTimeout = 90000
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("User-Agent", "SkillHub-Android")
        if (apiKey.isNotBlank()) c.setRequestProperty("Authorization", "Bearer $apiKey")
        try {
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = c.responseCode
            if (code == 402 || code == 429) {
                val err = c.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                val sec = Regex("after (\\d+)s").find(err)?.groupValues?.get(1)?.toIntOrNull()
                if (sec != null || err.contains("FREE_LIMIT")) throw FreeLimit(((sec ?: 45) + 1).coerceAtMost(60))
                throw RuntimeException(tr("AI miễn phí đang quá tải, thử lại sau ít phút."))
            }
            if (code !in 200..299) throw RuntimeException("AI HTTP $code")
            val txt = c.inputStream.bufferedReader().use { it.readText() }
            return dedupe(JSONObject(txt).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content").trim())
        } finally { c.disconnect() }
    }

    /** Pollinations đôi khi trả về 2 bản liền nhau: cắt ở lần lặp lại thứ hai của tiêu đề đầu tiên. */
    private fun dedupe(t: String): String {
        val first = t.lineSequence().firstOrNull { it.startsWith("#") }?.trim() ?: return t
        val i = t.indexOf(first, t.indexOf(first) + first.length)
        return if (i > 0) t.substring(0, i).trim() else t
    }

    private suspend fun run(key: String, system: String, user: String, force: Boolean): String = withContext(Dispatchers.IO) {
        val k = "$key|${lang()}"
        if (!force) cache[k]?.let { return@withContext it }
        val out = call(system, user)
        cache[k] = out
        runCatching { file.writeText(JSONObject(cache.toMap()).toString()) }
        out
    }

    private fun sys(l: String) = "You are an expert on AI agent skills (SKILL.md, the open Agent Skills standard used by Claude Code, Codex, " +
        "Gemini CLI, Antigravity, Cursor, Copilot…). Write ONLY in $l. Be concise, concrete and accurate; never invent features " +
        "that are not in the input. Use short Markdown: '## ' headings and '- ' bullets, no tables, no code blocks."

    suspend fun skill(s: Skill, skillMd: String?, force: Boolean = false): String {
        val l = lang()
        val user = buildString {
            append("Summarize this agent skill for someone deciding whether to install it.\n")
            append("Sections (translate the headings into $l): Summary (2-3 sentences) · When to use (3-5 bullets) · ")
            append("Key capabilities (3-6 bullets) · Requirements & caveats (dependencies, tools, risks; omit if none).\n\n")
            append("Name: ${s.name}\nRepo: ${s.source}\nDescription: ${s.description}\n\nSKILL.md:\n")
            append((skillMd ?: "(not available)").take(9000))
        }
        return run("skill:${s.id}", sys(l), user, force)
    }

    suspend fun repo(r: RepoInfo, skills: List<Skill>, cls: Classifier, force: Boolean = false): String {
        val l = lang()
        val cats = skills.groupingBy { it.category }.eachCount().entries.sortedByDescending { it.value }
            .joinToString(", ") { "${cls.categories.firstOrNull { c -> c.id == it.key }?.name ?: it.key}: ${it.value}" }
        val user = buildString {
            append("Summarize this GitHub repository of agent skills.\n")
            append("Sections (translate the headings into $l): Overview (2-3 sentences) · Who it is for · ")
            append("Highlights (4-6 bullets naming the most useful skills) · Notes (license, maintenance, size; short).\n\n")
            append("Repo: ${r.full}\nVendor: ${r.vendor}\nDescription: ${r.description}\nStars: ${r.stars}, forks: ${r.forks}, ")
            append("license: ${r.license.ifEmpty { "unknown" }}, created: ${r.created}, last push: ${r.pushed}\nTopics: ${r.topics.joinToString()}\n")
            append("Skill count: ${skills.size}\nCategories: $cats\n\nSkills:\n")
            skills.sortedByDescending { it.created }.take(80).forEach { append("- ${it.name}: ${it.description.take(160)}\n") }
            if (skills.isEmpty()) append("(not indexed yet — summarize from the repo metadata only)\n")
        }
        return run("repo:${r.full}", sys(l), user.take(14000), force)
    }

    /**
     * Tìm skill bằng câu tự nhiên: (1) AI rút từ khoá tiếng Anh, (2) lọc ứng viên tại máy,
     * (3) AI chọn tối đa 5 skill phù hợp nhất kèm lý do. Trả về (skill, lý do).
     */
    suspend fun pick(query: String, all: List<Skill>): List<Pair<Skill, String>> = withContext(Dispatchers.IO) {
        val l = lang()
        // Chỉ 1 lượt AI (bản miễn phí giới hạn 1 câu trả lời / 45 giây): lọc ứng viên tại máy bằng bộ nhận diện thông minh.
        val en = if (Smart.hasVietnamese(query) && com.google.mlkit.nl.translate.TranslateLanguage.VIETNAMESE in MT.downloaded()) runCatching {
            MT.translate(query, com.google.mlkit.nl.translate.TranslateLanguage.VIETNAMESE, com.google.mlkit.nl.translate.TranslateLanguage.ENGLISH)
        }.getOrDefault("") else ""
        val sq = Smart.parse(query, en)
        val cands = all.asSequence().map { Smart.score(it, sq) to it }.filter { it.first > 0 }
            .sortedWith(compareByDescending<Pair<Int, Skill>> { it.first }.thenByDescending { it.second.stars })
            .take(40).map { it.second }.toList()
        if (cands.isEmpty()) return@withContext emptyList()
        val list = cands.mapIndexed { i, s -> "$i. ${s.name} (${s.source}): ${s.description.take(150)}" }.joinToString("\n")
        val ans = call("You recommend AI agent skills. Reply with ONLY a JSON array, no markdown fences: " +
            "[{\"i\": <index>, \"why\": \"<one short sentence in $l>\"}] with at most 5 items, best first. Only pick items that truly fit.",
            "User need: $query\n\nCandidates:\n$list")
        val json = ans.substringAfter('[', "").substringBeforeLast(']', "")
        val arr = runCatching { JSONArray("[$json]") }.getOrNull() ?: return@withContext emptyList()
        (0 until arr.length()).mapNotNull { k ->
            val o = arr.optJSONObject(k) ?: return@mapNotNull null
            cands.getOrNull(o.optInt("i", -1))?.let { it to o.optString("why") }
        }.distinctBy { it.first.id }.also { pickCache[query] = it }
    }

    /** Kết quả "Hỏi AI" theo câu hỏi, để gõ lại không tốn lượt. */
    val pickCache = HashMap<String, List<Pair<Skill, String>>>()
}
