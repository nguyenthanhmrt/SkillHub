package com.antigem.skillhub

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Skill(
    val id: String,
    val name: String,
    val skillId: String,
    val description: String,
    val source: String,
    val vendor: String,
    val path: String = "",
    val branch: String = "HEAD",
    val stars: Int = 0,
    val license: String = "",
    val installs: Long = 0,
    val category: String = "",
    val functions: List<String> = emptyList(),
    val created: String = "",
    val updated: String = "",
    val files: Int = 0,
    val scripts: Int = 0,
    val risks: List<String> = emptyList(),
    val alsoIn: List<String> = emptyList(),
) {
    val isGithub get() = source.matches(Regex("^[\\w-]+/[\\w.-]+$"))
    val folder get() = path.substringBeforeLast("/SKILL.md", "").let { if (path == "SKILL.md") "" else it }

    fun toJson() = JSONObject().apply {
        put("id", id); put("name", name); put("skillId", skillId); put("description", description)
        put("source", source); put("vendor", vendor); put("path", path); put("branch", branch)
        put("stars", stars); put("license", license); put("installs", installs)
        put("category", category); put("functions", JSONArray(functions)); put("created", created); put("updated", updated)
        put("files", files); put("scripts", scripts); put("risks", JSONArray(risks)); put("alsoIn", JSONArray(alsoIn))
    }

    companion object {
        fun from(o: JSONObject) = Skill(
            id = o.optString("id"), name = o.optString("name"), skillId = o.optString("skillId"),
            description = o.optString("description"), source = o.optString("source"),
            vendor = o.optString("vendor"), path = o.optString("path"),
            branch = o.optString("branch", "HEAD").ifBlank { "HEAD" }, stars = o.optInt("stars"),
            license = o.optString("license"), installs = o.optLong("installs"),
            category = o.optString("category"),
            functions = o.optJSONArray("functions")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            created = o.optString("created"), updated = o.optString("updated"),
            files = o.optInt("files"), scripts = o.optInt("scripts"),
            risks = o.optJSONArray("risks")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            alsoIn = o.optJSONArray("alsoIn")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
        )
    }
}

data class RepoInfo(
    val full: String, val vendor: String, val description: String = "", val stars: Int = 0, val forks: Int = 0,
    val license: String = "", val pushed: String = "", val created: String = "", val topics: List<String> = emptyList(),
    val homepage: String = "",
) {
    fun toJson() = JSONObject().put("full", full).put("vendor", vendor).put("description", description).put("stars", stars)
        .put("forks", forks).put("license", license).put("pushed", pushed).put("created", created)
        .put("topics", JSONArray(topics)).put("homepage", homepage)

    companion object {
        fun from(o: JSONObject) = RepoInfo(
            o.optString("full"), o.optString("vendor"), o.optString("description"), o.optInt("stars"), o.optInt("forks"),
            o.optString("license"), o.optString("pushed"), o.optString("created"),
            o.optJSONArray("topics")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(), o.optString("homepage"),
        )

        /** Từ 1 item của GitHub Search API. */
        fun fromGithub(i: JSONObject, vendor: String) = RepoInfo(
            i.optString("full_name"), vendor, i.optString("description").takeIf { it != "null" }.orEmpty().take(300),
            i.optInt("stargazers_count"), i.optInt("forks_count"),
            i.optJSONObject("license")?.optString("spdx_id")?.takeIf { it != "null" && it != "NOASSERTION" }.orEmpty(),
            i.optString("pushed_at").take(10), i.optString("created_at").take(10),
            i.optJSONArray("topics")?.let { a -> (0 until a.length()).map { a.getString(it) } }?.take(8) ?: emptyList(),
            i.optString("homepage").takeIf { it != "null" }.orEmpty(),
        )
    }
}

/** Số sao repo theo nguồn, để hiện sao cho cả skill tìm từ skills.sh (vốn không có số sao). */
object RepoStars {
    @Volatile var map: Map<String, Int> = emptyMap()
    fun of(source: String) = map[source.lowercase()] ?: 0
}

data class Rule(val id: String, val name: String, val icon: String, val kw: List<Regex>)

class Classifier(val categories: List<Rule>, val functions: List<Rule>) {
    private fun hits(r: Rule, t: String) = r.kw.count { it.containsMatchIn(t) }

    /** Cùng thuật toán với tools/build_index.py: tên x3 + mô tả + repo. */
    fun apply(s: Skill): Skill {
        if (s.category.isNotEmpty() && s.description.isNotEmpty()) return s
        val name = (s.name + " " + s.skillId).lowercase().replace('-', ' ').replace('_', ' ')
        val desc = s.description.lowercase(); val src = s.source.lowercase()
        var best = "other"; var bs = 0
        for (c in categories) {
            if (c.kw.isEmpty()) continue
            val sc = 3 * hits(c, name) + hits(c, desc) + hits(c, src)
            if (sc > bs) { best = c.id; bs = sc }
        }
        val fs = functions.map { (3 * hits(it, name) + hits(it, desc)) to it.id }.filter { it.first > 0 }
            .sortedByDescending { it.first }.take(3).map { it.second }
        return s.copy(category = best, functions = fs)
    }

    fun cat(id: String) = (categories.firstOrNull { it.id == id } ?: categories.last()).let { it.copy(name = tr(it.name)) }
    fun fn(id: String) = functions.firstOrNull { it.id == id }?.let { it.copy(name = tr(it.name)) }
    fun cats() = categories.map { it.copy(name = tr(it.name)) }
    fun fns() = functions.map { it.copy(name = tr(it.name)) }

    companion object {
        fun parse(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { i ->
            val o = a.getJSONObject(i); val k = o.optJSONArray("kw") ?: JSONArray()
            Rule(o.optString("id"), o.optString("name"), o.optString("icon"), (0 until k.length()).map { Regex(k.getString(it)) })
        }
    }
}

data class Platform(val id: String, val name: String, val user: String, val proj: String)

val PLATFORMS = listOf(
    Platform("claude-code", "Claude Code", "~/.claude/skills/", ".claude/skills/"),
    Platform("codex", "OpenAI Codex", "~/.codex/skills/", ".codex/skills/"),
    Platform("gemini-cli", "Gemini CLI", "~/.gemini/skills/", ".gemini/skills/"),
    Platform("antigravity", "Antigravity", "~/.gemini/antigravity/skills/", ".agent/skills/"),
    Platform("cursor", "Cursor", "~/.cursor/skills/", ".cursor/skills/"),
    Platform("github-copilot", "GitHub Copilot", "~/.copilot/skills/", ".github/skills/"),
    Platform("opencode", "OpenCode", "~/.config/opencode/skill/", ".opencode/skill/"),
    Platform("windsurf", "Windsurf", "~/.codeium/windsurf/skills/", ".windsurf/skills/"),
)

val CURATED = listOf(
    "anthropics/skills" to "Anthropic", "openai/skills" to "OpenAI",
    "vercel-labs/agent-skills" to "Vercel", "vercel-labs/skills" to "Vercel",
    "obra/superpowers" to "Cộng đồng", "huggingface/skills" to "Hugging Face",
    "google-gemini/gemini-skills" to "Google", "cloudflare/skills" to "Cloudflare",
    "supabase/agent-skills" to "Supabase", "expo/skills" to "Expo",
    "K-Dense-AI/claude-scientific-skills" to "Cộng đồng", "ComposioHQ/awesome-claude-skills" to "Cộng đồng",
    "trailofbits/skills" to "Trail of Bits", "getsentry/skills" to "Sentry",
)

class Repo(private val ctx: Context) {
    private val cacheFile = File(ctx.filesDir, "skills.json")
    private val extraFile = File(ctx.filesDir, "extra.json")
    private val extraReposFile = File(ctx.filesDir, "repos_extra.json")
    var repos: List<RepoInfo> = emptyList()
        private set
    private val trees = HashMap<String, Pair<String, List<String>>>()
    var generated = ""
        private set
    var cls = Classifier(emptyList(), emptyList())
        private set
    private var rulesJson = JSONObject()

    suspend fun load(): List<Skill> = withContext(Dispatchers.IO) {
        val txt = if (cacheFile.exists()) cacheFile.readText()
        else ctx.assets.open("skills.json").bufferedReader().use { it.readText() }
        val root = JSONObject(txt)
        generated = root.optString("generated")
        // Luật phân loại luôn lấy từ assets (bản mới nhất đi kèm app).
        val asset = if (cacheFile.exists()) JSONObject(ctx.assets.open("skills.json").bufferedReader().use { it.readText() }) else root
        rulesJson = JSONObject().put("categories", asset.optJSONArray("categories")).put("functions", asset.optJSONArray("functions"))
        cls = Classifier(Classifier.parse(asset.optJSONArray("categories")), Classifier.parse(asset.optJSONArray("functions")))
        val list = parse(root.getJSONArray("skills")).map { if (it.category.isEmpty()) cls.apply(it) else it }.toMutableList()
        val ids = list.map { it.id }.toHashSet()
        if (extraFile.exists()) parse(JSONArray(extraFile.readText())).forEach { if (ids.add(it.id)) list += cls.apply(it) }
        val rs = (root.optJSONArray("repos") ?: asset.optJSONArray("repos") ?: JSONArray()).let { a -> (0 until a.length()).map { RepoInfo.from(a.getJSONObject(it)) } }.toMutableList()
        val known = rs.map { it.full.lowercase() }.toHashSet()
        if (extraReposFile.exists()) JSONArray(extraReposFile.readText()).let { a ->
            (0 until a.length()).map { RepoInfo.from(a.getJSONObject(it)) }.forEach { if (known.add(it.full.lowercase())) rs += it }
        }
        // Repo có skill nhưng thiếu metadata (vd. skill thêm tay) vẫn hiện trong Tổng hợp.
        list.map { it.source }.distinct().filter { it.lowercase() !in known && Regex("^[\\w-]+/[\\w.-]+$").matches(it) }
            .forEach { src -> known.add(src.lowercase()); rs += RepoInfo(src, list.first { it.source == src }.vendor) }
        repos = rs
        RepoStars.map = HashMap<String, Int>().apply {
            list.forEach { if (it.stars > 0) put(it.source.lowercase(), it.stars) }
            rs.forEach { if (it.stars > 0) put(it.full.lowercase(), it.stars) }
        }
        list
    }

    private fun parse(a: JSONArray) = (0 until a.length()).map { Skill.from(a.getJSONObject(it)) }

    fun token(): String = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).getString("ghToken", "")!!.trim()

    /** Hạn mức còn lại (core, search); gọi /rate_limit không bị tính lượt. */
    suspend fun rateLimit(): Pair<String, String> = withContext(Dispatchers.IO) {
        val r = JSONObject(http("https://api.github.com/rate_limit", true)).getJSONObject("resources")
        val c = r.getJSONObject("core"); val s = r.getJSONObject("search")
        "${c.optInt("remaining")}/${c.optInt("limit")}" to "${s.optInt("remaining")}/${s.optInt("limit")}"
    }

    private fun http(url: String, gh: Boolean = false): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 20000
        c.setRequestProperty("User-Agent", "SkillHub-Android")
        if (gh) {
            c.setRequestProperty("Accept", "application/vnd.github+json")
            token().takeIf { it.isNotBlank() }?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        }
        try {
            val code = c.responseCode
            if (code == 401) throw RuntimeException(tr("GitHub token không hợp lệ hoặc đã hết hạn."))
            if (code == 403 || code == 429) throw RuntimeException(
                if (token().isBlank()) tr("Hết hạn mức GitHub API (60 lượt/giờ). Thêm GitHub token trong Cài đặt để lên 5.000 lượt/giờ.")
                else tr("Hết hạn mức GitHub API. Thử lại sau."))
            if (code !in 200..299) throw RuntimeException("HTTP $code")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    /** Tìm trên chỉ mục skills.sh (CLI `npx skills find` dùng cùng endpoint). */
    suspend fun searchOnline(q: String): List<Skill> = withContext(Dispatchers.IO) {
        val o = JSONObject(http("https://skills.sh/api/search?q=" + URLEncoder.encode(q, "UTF-8") + "&limit=40"))
        val a = o.optJSONArray("skills") ?: return@withContext emptyList()
        (0 until a.length()).map {
            val s = a.getJSONObject(it)
            Skill(
                id = s.optString("id"), name = s.optString("name"), skillId = s.optString("skillId"),
                description = "", source = s.optString("source"), vendor = "skills.sh",
                installs = s.optLong("installs"),
            )
        }
    }

    /** Tìm repo trên GitHub: hỗ trợ từ khoá, @tên-github (user/org), hoặc owner/repo / URL GitHub. */
    suspend fun searchRepos(q: String, byUser: Boolean = false): List<RepoInfo> = withContext(Dispatchers.IO) {
        val clean = Smart.cleanGithub(q)
        val query = when {
            q.isBlank() -> "topic:agent-skills"
            clean.contains('/') -> "repo:$clean"
            clean.startsWith("@") -> "user:${clean.removePrefix("@")}"
            byUser -> "user:${q.trim().removePrefix("@").substringBefore(' ')}"
            else -> "$q skills in:name,description,topics"
        }
        val o = JSONObject(http("https://api.github.com/search/repositories?sort=stars&per_page=30&q=" + URLEncoder.encode(query, "UTF-8"), true))
        val a = o.optJSONArray("items") ?: JSONArray()
        (0 until a.length()).map { RepoInfo.fromGithub(a.getJSONObject(it), "GitHub") }
    }

    private fun metaFor(sources: Collection<String>, vendors: Map<String, String>): List<RepoInfo> =
        sources.sorted().chunked(12).flatMap { chunk ->
            val q = chunk.joinToString(" ") { "repo:$it" }
            val a = runCatching {
                JSONObject(http("https://api.github.com/search/repositories?per_page=100&q=" + URLEncoder.encode(q, "UTF-8"), true)).optJSONArray("items")
            }.getOrNull() ?: JSONArray()
            (0 until a.length()).map { val i = a.getJSONObject(it); RepoInfo.fromGithub(i, vendors[i.optString("full_name")] ?: "Cộng đồng") }
        }

    private fun tree(repo: String): Pair<String, List<String>> = trees.getOrPut(repo) {
        val info = JSONObject(http("https://api.github.com/repos/$repo", true))
        val branch = info.optString("default_branch", "main")
        val full = info.optString("full_name", repo)
        val t = JSONObject(http("https://api.github.com/repos/$full/git/trees/$branch?recursive=1", true)).optJSONArray("tree") ?: JSONArray()
        branch to (0 until t.length()).map { t.getJSONObject(it) }
            .filter { it.optString("type") == "blob" && it.optString("path").endsWith("SKILL.md") }
            .map { it.optString("path") }
    }

    /** Bổ sung path/branch/mô tả cho skill lấy từ skills.sh. */
    /** Bổ sung mô tả cho kết quả skills.sh ngay trong danh sách: chỉ đoán đường dẫn raw (không tốn hạn mức API). */
    suspend fun enrich(list: List<Skill>, max: Int = 20): List<Skill> = coroutineScope {
        val sem = Semaphore(6)
        list.mapIndexed { i, s ->
            async(Dispatchers.IO) { if (i >= max) s else sem.withPermit { runCatching { resolve(s, apiFallback = false) }.getOrDefault(s) } }
        }.awaitAll()
    }

    suspend fun resolve(s: Skill, apiFallback: Boolean = true): Skill = withContext(Dispatchers.IO) {
        if (s.path.isNotBlank() || !s.isGithub) return@withContext s
        // Đoán đường dẫn phổ biến qua raw.githubusercontent.com (không tính hạn mức API).
        for (guess in listOf("skills/${s.skillId}/SKILL.md", "${s.skillId}/SKILL.md", ".claude/skills/${s.skillId}/SKILL.md",
            "plugins/${s.skillId}/skills/${s.skillId}/SKILL.md", "SKILL.md")) {
            val md = runCatching { http(raw(s.source, "HEAD", guess)) }.getOrNull() ?: continue
            val fm = frontMatter(md)
            if (guess == "SKILL.md" && fm["name"] != null && fm["name"] != s.skillId && fm["name"] != s.name) continue
            return@withContext cls.apply(s.copy(path = guess, branch = "HEAD", description = fm["description"] ?: s.description,
                license = fm["license"] ?: "", category = ""))
        }
        if (!apiFallback) return@withContext s
        val (branch, paths) = tree(s.source)
        val p = paths.firstOrNull { it.substringBeforeLast("/SKILL.md").substringAfterLast('/') == s.skillId }
            ?: paths.firstOrNull { it.contains(s.skillId) } ?: paths.firstOrNull { it == "SKILL.md" }
            ?: return@withContext s
        val md = runCatching { http(raw(s.source, branch, p)) }.getOrDefault("")
        val fm = frontMatter(md)
        cls.apply(s.copy(path = p, branch = branch, description = fm["description"] ?: s.description, license = fm["license"] ?: "", category = ""))
    }

    fun raw(source: String, branch: String, path: String) = "https://raw.githubusercontent.com/$source/$branch/$path"

    suspend fun skillMd(s: Skill): String = withContext(Dispatchers.IO) { http(raw(s.source, s.branch, s.path)) }

    private suspend fun scan(repo: String, vendor: String): List<Skill> = coroutineScope {
        val info = JSONObject(http("https://api.github.com/repos/$repo", true))
        val full = info.optString("full_name", repo)
        val stars = info.optInt("stargazers_count")
        trees.remove(full)
        val (branch, paths) = tree(full)
        val sem = Semaphore(10)
        paths.filterNot { it.lowercase().contains("/template") || it.startsWith(".") }.take(400).map { p ->
            async(Dispatchers.IO) {
                sem.withPermit {
                    runCatching {
                        val fm = frontMatter(http(raw(full, branch, p)))
                        val folder = p.substringBeforeLast("/SKILL.md", "")
                        val sid = if (p == "SKILL.md") full.substringAfter('/') else folder.substringAfterLast('/')
                        cls.apply(Skill("$full/$sid", fm["name"] ?: sid, sid, (fm["description"] ?: "").take(600), full, vendor, p, branch, stars, fm["license"] ?: ""))
                    }.getOrNull()
                }
            }
        }.awaitAll().filterNotNull()
    }

    suspend fun addRepo(input: String): Int = withContext(Dispatchers.IO) {
        val repo = input.trim().removePrefix("https://").removePrefix("github.com/").trimEnd('/')
        val found = scan(repo, "Repo của tôi")
        val old = if (extraFile.exists()) parse(JSONArray(extraFile.readText())) else emptyList()
        val merged = old.filter { !it.source.equals(found.firstOrNull()?.source ?: repo, true) } + found
        extraFile.writeText(JSONArray().apply { merged.forEach { put(it.toJson()) } }.toString())
        val full = found.firstOrNull()?.source ?: repo
        runCatching { metaFor(listOf(full), mapOf(full to "Repo của tôi")) }.getOrNull()?.firstOrNull()?.let { info ->
            val old2 = if (extraReposFile.exists()) JSONArray(extraReposFile.readText()).let { a -> (0 until a.length()).map { RepoInfo.from(a.getJSONObject(it)) } } else emptyList()
            extraReposFile.writeText(JSONArray().apply { (old2.filter { !it.full.equals(info.full, true) } + info).forEach { put(it.toJson()) } }.toString())
        }
        found.size
    }

    suspend fun refreshAll(old: List<Skill>, progress: (String) -> Unit): Int = withContext(Dispatchers.IO) {
        val all = ArrayList<Skill>(); val seen = HashSet<String>()
        val prev = old.associateBy { it.id }
        val scanned = HashSet<String>()
        for ((r, v) in CURATED) {
            progress(r)
            runCatching { scan(r, v) }.onSuccess { l ->
                scanned += r.lowercase(); l.firstOrNull()?.let { scanned += it.source.lowercase() }
                l.forEach { n ->
                    val o = prev[n.id]
                    if (seen.add(n.id)) all += n.copy(created = o?.created ?: "", updated = o?.updated ?: "", files = o?.files ?: 0,
                        scripts = o?.scripts ?: 0, risks = o?.risks ?: emptyList(), alsoIn = o?.alsoIn ?: emptyList())
                }
            }
                .onFailure { if (it.message?.contains("hạn mức") == true) throw it }
        }
        if (all.size < 50) throw RuntimeException("Quét được quá ít skill, giữ chỉ mục cũ.")
        // Giữ nguyên skill của các repo không quét lại (chỉ mục đóng gói có hơn 100 repo).
        old.filter { it.source.lowercase() !in scanned && it.vendor != "Repo của tôi" && seen.add(it.id) }.forEach { all += it }
        val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        cacheFile.writeText(JSONObject().put("generated", date).put("count", all.size)
            .put("categories", rulesJson.optJSONArray("categories")).put("functions", rulesJson.optJSONArray("functions"))
            .put("repos", JSONArray().apply {
                val vendors = all.associate { it.source to it.vendor }
                (runCatching { metaFor(vendors.keys, vendors) }.getOrNull() ?: repos).forEach { put(it.toJson()) }
            })
            .put("skills", JSONArray().apply { all.forEach { put(it.toJson()) } }).toString())
        all.size
    }

    companion object {
        fun frontMatter(md: String): Map<String, String> {
            val m = Regex("^\\uFEFF?---\\s*\\n(.*?)\\n---", RegexOption.DOT_MATCHES_ALL).find(md) ?: return emptyMap()
            val out = HashMap<String, String>()
            val lines = m.groupValues[1].split("\n")
            var i = 0
            while (i < lines.size) {
                val mm = Regex("^([A-Za-z_-]+):\\s*(.*)$").find(lines[i])
                if (mm != null) {
                    val k = mm.groupValues[1]; var v = mm.groupValues[2].trim()
                    if (v in listOf(">", "|", ">-", "|-", "")) {
                        val buf = ArrayList<String>(); i++
                        while (i < lines.size && (lines[i].startsWith(" ") || lines[i].isEmpty())) { buf += lines[i].trim(); i++ }
                        out[k] = buf.filter { it.isNotEmpty() }.joinToString(" "); continue
                    }
                    out[k] = v.trim('"', '\'')
                }
                i++
            }
            return out
        }
    }
}
