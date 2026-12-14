package com.antigem.skillhub

import java.text.Normalizer

/**
 * Nhận diện thông minh khi gõ tìm kiếm (chạy tại máy, tức thì):
 * - hiểu tiếng Việt (có/không dấu) → từ khoá tiếng Anh, thêm bản dịch ML Kit nếu đã có model;
 * - mở rộng từ đồng nghĩa / viết tắt (ppt → pptx, presentation…);
 * - sửa lỗi gõ (khoảng cách chỉnh sửa) và gợi ý “Có phải bạn muốn tìm…”;
 * - đoán nhóm / chức năng người dùng muốn;
 * - xếp hạng theo độ phủ khái niệm (không bắt buộc khớp mọi từ như trước).
 */
object Smart {
    fun strip(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "").replace('đ', 'd').replace('Đ', 'D').lowercase()

    /** Việt → Anh (khoá đã bỏ dấu để hiểu cả khi gõ không dấu). */
    private val VI: Map<String, String> = mapOf(
        "thuyet trinh" to "presentation slide pptx", "trinh chieu" to "presentation slide pptx", "slide" to "slide presentation pptx",
        "tai lieu" to "document docx docs", "van ban" to "document text docx", "bang tinh" to "spreadsheet excel xlsx", "bao cao" to "report",
        "hinh anh" to "image", "anh" to "image photo", "ve" to "draw art canvas", "thiet ke" to "design", "giao dien" to "ui frontend design",
        "trang web" to "website web", "ung dung" to "app", "di dong" to "mobile android ios", "dien thoai" to "mobile android",
        "kiem thu" to "test testing", "thu nghiem" to "test", "go loi" to "debug", "loi" to "bug error debug", "sua loi" to "fix bug debug",
        "bao mat" to "security audit", "lo hong" to "vulnerability security", "trien khai" to "deploy", "may chu" to "server",
        "co so du lieu" to "database sql", "du lieu" to "data", "phan tich" to "analysis analyze", "bieu do" to "chart plot visualization",
        "khoa hoc" to "science research", "nghien cuu" to "research", "tu dong" to "automation automate", "quy trinh" to "workflow",
        "thu dien tu" to "email", "tiep thi" to "marketing", "ban hang" to "sales", "noi dung" to "content writing", "viet" to "write writing",
        "dich" to "translate translation", "am thanh" to "audio", "giong noi" to "voice speech tts", "nhac" to "music audio",
        "lap trinh" to "code programming", "ma nguon" to "code source", "tim kiem" to "search", "hoc may" to "machine learning model",
        "mo hinh" to "model", "tom tat" to "summarize summary", "cuoc hop" to "meeting", "lich" to "calendar", "hoa don" to "invoice",
        "tro choi" to "game gamedev", "phim" to "video film", "chinh sua" to "edit", "chuyen doi" to "convert", "trich xuat" to "extract",
        "tao" to "create generate", "quan ly" to "manage", "huong dan" to "guide", "toi uu" to "optimize performance", "kiem tra" to "check review",
        "danh gia" to "review assess", "ma" to "code", "web" to "web", "may tinh" to "computer", "mang" to "network", "dam may" to "cloud",
    )

    /** Viết tắt / đồng nghĩa. */
    private val SYN: Map<String, String> = mapOf(
        "ppt" to "pptx powerpoint presentation slide", "pptx" to "powerpoint presentation slide", "slides" to "slide presentation pptx",
        "excel" to "xlsx spreadsheet", "xlsx" to "excel spreadsheet", "word" to "docx document", "docx" to "word document",
        "test" to "testing tests qa", "tests" to "test testing", "qa" to "test testing", "ui" to "frontend design interface",
        "ux" to "design usability", "db" to "database sql", "sql" to "database", "postgres" to "postgresql database", "k8s" to "kubernetes",
        "js" to "javascript", "ts" to "typescript", "py" to "python", "ml" to "machine learning model", "llm" to "model ai prompt",
        "ai" to "llm model", "seo" to "search engine optimization", "img" to "image", "image" to "photo picture", "photo" to "image",
        "vid" to "video", "deploy" to "deployment release ship", "bug" to "debug error fix", "debug" to "bug error", "doc" to "documentation docs",
        "docs" to "documentation document", "crawl" to "scrape scraping crawler", "scrape" to "scraping crawl", "chart" to "plot visualization graph",
        "mail" to "email", "auth" to "authentication login oauth", "pay" to "payment stripe", "game" to "gamedev unity godot",
        "3d" to "three blender", "react" to "reactjs nextjs", "next" to "nextjs", "vue" to "vuejs", "android" to "kotlin mobile",
        "ios" to "swift mobile", "git" to "github commit", "pr" to "pull request review", "review" to "code review audit",
        "security" to "vulnerability audit", "pentest" to "security penetration exploit", "tts" to "speech voice", "ocr" to "text recognition image",
        "pdf" to "document", "mcp" to "server tools", "agent" to "agents subagent", "prompt" to "prompting llm", "rag" to "retrieval embedding",
    )

    data class Query(val raw: String, val groups: List<Set<String>>, val corrections: Map<String, String>, val expanded: Set<String>, val ghRef: String = "")

    /** Chuẩn hoá link GitHub / @username / owner/repo về dạng gọn để tìm theo tên GitHub. */
    fun cleanGithub(raw: String): String {
        var s = raw.trim()
        val isUrl = s.contains("github.com/", ignoreCase = true)
        if (isUrl) {
            s = s.substringAfter("github.com/", "").substringBefore('?').substringBefore('#').trim('/')
            val parts = s.split('/').filter { it.isNotEmpty() }
            return when {
                parts.size >= 2 -> "${parts[0]}/${parts[1]}"
                parts.size == 1 -> "@${parts[0]}"
                else -> ""
            }
        }
        if (s.startsWith("@") && !s.contains(' ') && s.length >= 2) return "@" + s.removePrefix("@").trim('/')
        if (s.matches(Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$"))) return s
        return ""
    }

    private var vocab: Set<String> = emptySet()
    private var vocabOf: Int = -1

    /** Từ vựng từ tên skill (để sửa lỗi gõ). */
    fun buildVocab(all: List<Skill>) {
        if (vocabOf == all.size) return
        vocab = all.flatMap { (it.name + " " + it.skillId).lowercase().split(Regex("[^a-z0-9]+")) }.filter { it.length >= 3 }.toHashSet()
        vocabOf = all.size
    }

    private fun edit(a: String, b: String, max: Int): Int {
        if (kotlin.math.abs(a.length - b.length) > max) return max + 1
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1); cur[0] = i; var best = cur[0]
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                if (cur[j] < best) best = cur[j]
            }
            if (best > max) return max + 1
            prev = cur
        }
        return prev[b.length]
    }

    private val STOP = setOf("the", "and", "for", "with", "from", "that", "this", "want", "need", "how", "use", "can", "into", "using",
        "toi", "muon", "can", "lam", "cho", "mot", "cac", "nhung", "voi", "tu", "de", "va", "la", "co", "file", "the", "nao", "gi", "giup")

    /** Phân tích câu tìm kiếm; [english] = bản dịch ML Kit (nếu có). */
    fun parse(raw: String, english: String = ""): Query {
        val gh = cleanGithub(raw).lowercase()
        if (gh.isNotEmpty()) return Query(raw, emptyList(), emptyMap(), setOf(gh.removePrefix("@")), gh)
        val q = strip(raw.trim())
        if (q.isEmpty()) return Query(raw, emptyList(), emptyMap(), emptySet())
        val groups = ArrayList<MutableSet<String>>()
        var rest = " $q "
        // Cụm tiếng Việt dài trước (vd. "co so du lieu" trước "du lieu").
        for (k in VI.keys.sortedByDescending { it.length }) {
            if (rest.contains(" $k ")) {
                groups += (VI[k]!!.split(' ').toMutableSet())
                rest = rest.replace(" $k ", " ")
            }
        }
        val corrections = LinkedHashMap<String, String>()
        for (t in rest.split(Regex("[^a-z0-9+#.]+")).map { it.trim('.') }.filter { it.length >= 2 && it !in STOP }) {
            val g = mutableSetOf(t)
            SYN[t]?.split(' ')?.let { g += it }
            val synFix = if (t.length >= 4 && t !in SYN) SYN.keys.firstOrNull { it.length >= 3 && edit(t, it, 1) <= 1 } else null
            if (synFix != null) {
                corrections[t] = synFix; g += synFix; SYN[synFix]?.split(' ')?.let { g += it }
            } else if (t.length >= 4 && vocab.isNotEmpty() && t !in vocab && vocab.none { it.startsWith(t) }) {
                val max = if (t.length >= 7) 2 else 1
                vocab.asSequence().filter { kotlin.math.abs(it.length - t.length) <= max }
                    .map { it to edit(t, it, max) }.filter { it.second <= max }.minByOrNull { it.second }
                    ?.let { (fix, _) -> corrections[t] = fix; g += fix; SYN[fix]?.split(' ')?.let { g += it } }
            }
            groups += g
        }
        if (english.isNotBlank()) {
            val en = english.lowercase().split(Regex("[^a-z0-9+#.]+")).filter { it.length > 2 && it !in STOP }.toSet()
            if (en.isNotEmpty()) groups += en.toMutableSet()
        }
        val merged = groups.filter { it.isNotEmpty() }
        return Query(raw, merged, corrections, merged.flatten().toSet())
    }

    /** Điểm liên quan: khớp tên GitHub/repo, tên skill, mô tả. Cần phủ ≥ một nửa số nhóm. */
    fun score(s: Skill, q: Query): Int {
        val src = s.source.lowercase()
        val owner = src.substringBefore('/')
        if (q.ghRef.isNotEmpty()) {
            return if (q.ghRef.startsWith("@")) {
                val u = q.ghRef.removePrefix("@")
                when { owner == u -> 40; owner.startsWith(u) -> 24; owner.contains(u) -> 12; else -> 0 }
            } else {
                when { src == q.ghRef -> 50; src.startsWith(q.ghRef) -> 30; src.contains(q.ghRef) -> 15; else -> 0 }
            }
        }
        if (q.groups.isEmpty()) return 1
        val n = (s.name + " " + s.skillId).lowercase()
        val nTok = n.split(Regex("[^a-z0-9]+")).toSet()
        val d = s.description.lowercase()
        var sc = 0; var hit = 0
        for (g in q.groups) {
            var best = 0
            for (w in g) {
                val v = when {
                    owner == w -> 15
                    w in nTok -> 12
                    owner.startsWith(w) && w.length >= 3 -> 9
                    n.contains(w) -> 8
                    src.contains(w) -> 4
                    w.length > 2 && d.contains(w) -> 2
                    else -> 0
                }
                if (v > best) best = v
            }
            if (best > 0) { hit++; sc += best }
        }
        val need = if (q.groups.size <= 2) 1 else (q.groups.size + 1) / 2
        return if (hit >= need) sc + hit * 5 else 0
    }

    /** Đoán nhóm/chức năng từ câu tìm kiếm (dùng luật từ khoá của chỉ mục). */
    fun intents(q: Query, cls: Classifier): Pair<List<Rule>, List<Rule>> {
        if (q.expanded.isEmpty()) return emptyList<Rule>() to emptyList()
        val text = q.expanded.joinToString(" ")
        fun rank(rules: List<Rule>) = rules.filter { it.kw.isNotEmpty() }
            .map { r -> r to r.kw.count { it.containsMatchIn(text) } }.filter { it.second > 0 }
            .sortedByDescending { it.second }.map { it.first }
        return rank(cls.cats()).take(2) to rank(cls.fns()).take(1)
    }

    /** Gợi ý tự hoàn thành: tên skill / repo / @tên-github bắt đầu bằng từ đang gõ. */
    fun suggest(raw: String, all: List<Skill>, repos: List<RepoInfo>): List<String> {
        val q = strip(raw.trim()); if (q.length < 2) return emptyList()
        val last = q.split(' ').last().removePrefix("@"); if (last.length < 2) return emptyList()
        val out = LinkedHashSet<String>()
        if (raw.trim().startsWith("@")) {
            repos.asSequence().map { it.full.substringBefore('/') }.distinct()
                .filter { it.lowercase().startsWith(last) || it.lowercase().contains(last) }.take(6).forEach { out += "@$it" }
            return out.filter { !it.equals(raw.trim(), true) }.take(6)
        }
        repos.asSequence().map { it.full.substringBefore('/') }.distinct()
            .filter { it.lowercase().startsWith(last) }.take(2).forEach { out += "@$it" }
        all.asSequence().filter { it.name.lowercase().startsWith(last) }.sortedByDescending { it.stars }.take(5).forEach { out += it.name }
        repos.asSequence().filter { it.full.substringAfter('/').lowercase().startsWith(last) || it.full.lowercase().startsWith(last) }.take(2).forEach { out += it.full }
        if (out.size < 6) all.asSequence().filter { it.name.lowercase().contains(last) && it.name !in out }.sortedByDescending { it.stars }
            .take(6 - out.size).forEach { out += it.name }
        return out.filter { !it.equals(raw.trim(), true) }.take(6)
    }

    fun hasVietnamese(s: String) = Regex("[À-ỹĐđ]").containsMatchIn(s) || VI.keys.any { " ${strip(s)} ".contains(" $it ") && it.contains(' ') }
}
