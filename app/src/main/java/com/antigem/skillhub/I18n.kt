package com.antigem.skillhub

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Ngôn ngữ hỗ trợ: mã ML Kit + tên bản địa. */
data class Lang(val code: String, val name: String)

val LANGS = listOf(
    Lang(TranslateLanguage.VIETNAMESE, "Tiếng Việt"), Lang(TranslateLanguage.ENGLISH, "English"),
    Lang(TranslateLanguage.CHINESE, "中文"), Lang(TranslateLanguage.JAPANESE, "日本語"), Lang(TranslateLanguage.KOREAN, "한국어"),
    Lang(TranslateLanguage.THAI, "ไทย"), Lang(TranslateLanguage.INDONESIAN, "Bahasa Indonesia"), Lang(TranslateLanguage.FRENCH, "Français"),
    Lang(TranslateLanguage.SPANISH, "Español"), Lang(TranslateLanguage.GERMAN, "Deutsch"), Lang(TranslateLanguage.PORTUGUESE, "Português"),
    Lang(TranslateLanguage.RUSSIAN, "Русский"), Lang(TranslateLanguage.HINDI, "हिन्दी"), Lang(TranslateLanguage.ARABIC, "العربية"),
)

fun langName(code: String) = LANGS.firstOrNull { it.code == code }?.name ?: code

private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { c ->
    addOnSuccessListener { c.resume(it) }
    addOnFailureListener { c.resumeWithException(it) }
}

object I18n {
    /** Ngôn ngữ giao diện ("vi" gốc, "en" có sẵn, còn lại dịch máy từ tiếng Anh). */
    var ui by mutableStateOf("vi")
    /** Dịch nội dung skill sang ("off" = giữ nguyên bản gốc). */
    var content by mutableStateOf(TranslateLanguage.VIETNAMESE)
    var wifiOnly by mutableStateOf(false)
    /** Trạng thái tải model hiển thị cho người dùng. */
    var status by mutableStateOf("")

    private val uiMt = mutableStateMapOf<String, String>()
    private lateinit var appCtx: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        val p = ctx.getSharedPreferences("hub", Context.MODE_PRIVATE)
        ui = p.getString("uiLang", "vi")!!
        content = p.getString("contentLang", TranslateLanguage.VIETNAMESE)!!
        wifiOnly = p.getBoolean("wifiOnly", false)
        loadUiCache()
    }

    fun save() = appCtx.getSharedPreferences("hub", Context.MODE_PRIVATE).edit()
        .putString("uiLang", ui).putString("contentLang", content).putBoolean("wifiOnly", wifiOnly).apply()

    private fun uiCacheFile(lang: String) = File(appCtx.filesDir, "ui_$lang.json")

    private fun loadUiCache() {
        uiMt.clear()
        if (ui == "vi" || ui == "en") return
        val f = uiCacheFile(ui)
        if (f.exists()) runCatching { JSONObject(f.readText()).let { o -> o.keys().forEach { k -> uiMt[k] = o.getString(k) } } }
        if (uiMt.size < EN.size) scope.launch { translateUi(ui) }
    }

    fun changeUi(lang: String) { ui = lang; save(); loadUiCache() }

    private suspend fun translateUi(lang: String) {
        val missing = EN.values.distinct().filter { it !in uiMt }
        if (missing.isEmpty()) return
        status = "Đang dịch giao diện sang ${langName(lang)}…"
        runCatching {
            missing.forEach { en -> uiMt[en] = MT.translate(en, TranslateLanguage.ENGLISH, lang) }
            withContext(Dispatchers.IO) { uiCacheFile(lang).writeText(JSONObject(uiMt.toMap()).toString()) }
        }.onFailure { status = "Không tải được model dịch: ${it.message}" }.onSuccess { status = "" }
    }

    fun tr(vi: String): String = when (ui) {
        "vi" -> vi
        "en" -> EN[vi] ?: vi
        else -> EN[vi]?.let { en -> uiMt[en] ?: en } ?: vi
    }

    /** Bảng gốc Việt → Anh; ngôn ngữ khác dịch máy từ cột tiếng Anh rồi lưu lại. */
    val EN: Map<String, String> = mapOf(
        " (frontmatter name + description) kèm script, tài liệu. Đây là chuẩn mở dùng chung cho Claude, Codex, Gemini CLI, Antigravity, Cursor, Copilot, OpenCode…: agent đọc mô tả và tự nạp skill khi phù hợp.\n\nCài nhanh bằng CLI chính thức, hoặc chép thư mục skill vào đường dẫn của nền tảng ở trên." to
            " (frontmatter name + description) plus scripts and docs. It is an open standard shared by Claude, Codex, Gemini CLI, Antigravity, Cursor, Copilot, OpenCode…: the agent reads the description and loads the skill when relevant.\n\nInstall quickly with the official CLI, or copy the skill folder into the platform path above.",
        "Agent Skills là gì?" to "What are Agent Skills?", "Bo góc" to "Corner radius", "Bắt đầu…" to "Starting…",
        "Chép" to "Copy", "Chép lệnh" to "Copy command",
        "Chưa lưu skill nào.\nNhấn ★ trên skill để lưu lại tra cứu nhanh." to "No saved skills yet.\nTap ★ on a skill to save it for quick lookup.",
        "Chưa thấy AntiGem, vẫn chép lệnh được" to "AntiGem not found, you can still copy the command",
        "Chưa thấy thứ bạn cần?" to "Can't find what you need?", "Chế độ" to "Mode", "Chỉ mục" to "Index", "Chủ đề" to "Topics",
        "Chức năng" to "Function", "Chức năng chính" to "Main functions", "Cài cho" to "Install for",
        "Cài cả repo cho {0}" to "Install whole repo for {0}", "Cài cả repo vào AntiGem" to "Install whole repo into AntiGem",
        "Cài vào AntiGem" to "Install into AntiGem", "Cài đặt" to "Settings",
        "Cách 1 · CLI skills (cài cho {0})" to "Option 1 · skills CLI (install for {0})",
        "Cách 2 · Chép thủ công vào {0}  (dự án: {1})" to "Option 2 · Copy manually to {0}  (project: {1})",
        "Cập nhật" to "Updated", "Cập nhật chỉ mục từ GitHub" to "Update index from GitHub", "Cập nhật {0}" to "Updated {0}",
        "Cỡ chữ" to "Text size", "G  Tìm trên Google" to "G  Search Google", "Giao diện" to "Appearance", "Giấy phép" to "License",
        "Huỷ" to "Cancel", "Hình nền" to "Wallpaper", "Khám phá" to "Explore", "Khôi phục mặc định" to "Reset to default",
        "Không có skill phù hợp với bộ lọc." to "No skills match the filters.",
        "Không có “{0}” trong thư viện" to "“{0}” is not in the library", "Không kết nối được skills.sh" to "Can't reach skills.sh",
        "Không rõ" to "Unknown", "Không tìm thấy SKILL.md trong repo" to "SKILL.md not found in the repo", "Không tìm được" to "Search failed",
        "Không tải được (cần mạng)" to "Couldn't load (network needed)", "Kiểu kính" to "Glass style", "Lượt cài" to "Installs",
        "Lọc trong Khám phá →" to "Filter in Explore →", "Lỗi" to "Error", "Màu nhấn" to "Accent color",
        "Máy Android 11 trở xuống không hỗ trợ làm mờ thật, kính sẽ hiện dạng trong mờ." to "Android 11 and older can't do real blur; glass is shown as translucent.",
        "Một skill là thư mục chứa file " to "A skill is a folder containing a ", "Mới phát hành" to "Newly released", "Mở web ↗" to "Open web ↗",
        "Nguồn" to "Source", "Nhập owner/repo. App sẽ quét mọi file SKILL.md." to "Enter owner/repo. The app will scan every SKILL.md file.",
        "Nền chuyển động" to "Animated background", "Nền tảng mặc định" to "Default platform",
        "Nổi bật trên GitHub · topic agent-skills" to "Trending on GitHub · topic agent-skills", "Nội dung SKILL.md" to "SKILL.md content",
        "Phát hành" to "Released", "Phát hành {0}" to "Released {0}", "Phân bố theo nhóm" to "Breakdown by category", "Phân loại" to "Categories",
        "Quét" to "Scan", "Quét lại" to "Rescan",
        "Repo chưa có trong chỉ mục. Quét để liệt kê mọi SKILL.md (tốn ~2 lượt GitHub API)." to "This repo isn't indexed yet. Scan to list every SKILL.md (uses ~2 GitHub API calls).",
        "Skill không nằm trên GitHub" to "This skill is not hosted on GitHub", "Skill mới nhất" to "Newest skill", "Skill đầu tiên" to "First skill",
        "Sắp xếp" to "Sort", "Số skill phát hành theo tháng" to "Skills released per month", "Thêm repo GitHub" to "Add GitHub repo",
        "Thông tin" to "Info", "Thư mục: {0}" to "Folder: {0}",
        "Thử tìm trên web, nếu thấy repo phù hợp hãy thêm vào chỉ mục." to "Try the web; if you find a matching repo, add it to the index.",
        "Tra cứu Agent Skills dùng chung mọi nền tảng AI" to "Look up Agent Skills shared across every AI platform",
        "Trên skills.sh" to "On skills.sh", "Tìm repo: claude, seo, design…" to "Search repos: claude, seo, design…",
        "Tìm skill: pdf, react, design, test…" to "Search skills: pdf, react, design, test…", "Tìm thêm ngoài thư viện:" to "Search beyond the library:",
        "Tìm trên GitHub" to "Search GitHub", "Tạo repo" to "Repo created", "Tất cả" to "All",
        "Tổng hợp repo trong chỉ mục ({0})" to "Indexed repos overview ({0})", "Viền sáng" to "Edge highlight", "Xem tất cả →" to "See all →",
        "Xếp" to "Sort", "nguồn" to "sources", "nhóm" to "categories",
        "npx skills add <owner/repo> --skill <tên> -a <nền-tảng>" to "npx skills add <owner/repo> --skill <name> -a <platform>",
        "tổng sao" to "total stars", "{0} kết quả thêm" to "{0} more results", "{0} skill trong chỉ mục · cập nhật {1}" to "{0} skills in index · updated {1}",
        "{0} skill · cập nhật {1}\nNguồn: {2} repo chính thức/cộng đồng trên GitHub + tìm kiếm trực tuyến skills.sh." to
            "{0} skills · updated {1}\nSources: {2} official/community GitHub repos + online search on skills.sh.",
        "Đang quét {0}" to "Scanning {0}", "Đang quét {0}…" to "Scanning {0}…",
        "Đã có trên máy · agent sẽ chạy lệnh cài giúp bạn" to "Installed on this phone · the agent will run the install for you",
        "Đã cập nhật {0} skill" to "Updated {0} skills", "Đã lưu" to "Saved", "Đã sao chép" to "Copied", "Đã thêm {0} skill" to "Added {0} skills",
        "Đẹp hơn nhưng tốn pin hơn" to "Prettier but uses more battery", "Độ mờ kính" to "Glass blur", "Độ đục" to "Opacity",
        "← Quay lại" to "← Back", "⇪ Gửi AntiGem cài" to "⇪ Send to AntiGem", "★ Đã lưu" to "★ Saved", "☆ Lưu" to "☆ Save",
        "✕ Xoá lọc" to "✕ Clear filters", "⤓ {0} lượt cài" to "⤓ {0} installs", "＋ Quét & thêm repo vào chỉ mục" to "＋ Scan & add repo to index",
        "＋ Thêm repo GitHub chứa skill" to "＋ Add a GitHub repo with skills", "🌐 Toàn cục" to "🌐 Global", "📁 Dự án" to "📁 Project",
        // Bộ lọc, sắp xếp
        "Mọi lúc" to "Any time", "7 ngày qua" to "Last 7 days", "30 ngày qua" to "Last 30 days", "90 ngày qua" to "Last 90 days",
        "12 tháng qua" to "Last 12 months", "Liên quan nhất" to "Most relevant", "Mới cập nhật" to "Recently updated",
        "Nhiều sao nhất" to "Most stars", "Tên A→Z" to "Name A→Z", "Nhiều skill" to "Most skills", "Nhiều sao" to "Most stars",
        // Phân loại & chức năng (tools/rules.json)
        "Tích hợp & Tự động hoá" to "Integrations & Automation", "Bảo mật" to "Security", "Khoa học & Dữ liệu" to "Science & Data",
        "AI & Học máy" to "AI & Machine Learning", "DevOps & Cloud" to "DevOps & Cloud", "Thiết kế & Giao diện" to "Design & UI",
        "Văn phòng & Tài liệu" to "Office & Documents", "Kiểm thử & Gỡ lỗi" to "Testing & Debugging", "Lập trình" to "Programming",
        "Nội dung & Kinh doanh" to "Content & Business", "Khác" to "Other",
        "Tạo & sinh nội dung" to "Create & generate", "Phân tích & đánh giá" to "Analyze & assess", "Chuyển đổi & trích xuất" to "Convert & extract",
        "Review & kiểm tra" to "Review & check", "Gỡ lỗi & sửa" to "Debug & fix", "Triển khai & phát hành" to "Deploy & release",
        "Tự động hoá" to "Automate", "Hướng dẫn & tra cứu" to "Guides & reference", "Quản lý & tổ chức" to "Manage & organize",
        "Tìm kiếm & truy vấn" to "Search & query",
        // Nguồn
        "Cộng đồng" to "Community", "Repo của tôi" to "My repos",
        // Giao diện (Theme.kt)
        "💧 Kính lỏng" to "💧 Liquid glass", "🌙 Tối" to "🌙 Dark", "☀️ Sáng" to "☀️ Light", "⚫ AMOLED" to "⚫ AMOLED",
        "Lục" to "Green", "Lam" to "Blue", "Tím" to "Purple", "Hồng" to "Pink", "Cam" to "Orange", "Vàng" to "Yellow",
        "Cực quang" to "Aurora", "Đại dương" to "Ocean", "Hoàng hôn" to "Sunset", "Đêm tím" to "Violet night", "Rừng xanh" to "Forest",
        "Than chì" to "Graphite", "💧 Trong suốt" to "💧 Clear", "❄️ Kính mờ" to "❄️ Frosted", "🌫️ Sương dày" to "🌫️ Thick mist", "🌈 Rực rỡ" to "🌈 Vivid",
        // Ngôn ngữ
        "Ngôn ngữ" to "Language", "Ngôn ngữ giao diện" to "App language", "Dịch nội dung skill sang" to "Translate skill content to",
        "Tắt (giữ bản gốc)" to "Off (keep original)", "Chỉ tải model qua Wi‑Fi" to "Download models on Wi‑Fi only",
        "Model đã tải" to "Downloaded models", "Xoá" to "Delete", "Chưa có model nào" to "No models yet",
        "Dịch offline bằng Google ML Kit. Mỗi ngôn ngữ cần tải model ~30 MB một lần." to "Offline translation by Google ML Kit. Each language needs a one‑time ~30 MB model download.",
        "Tóm tắt bằng AI" to "AI summary", "Miễn phí · Pollinations.ai · {0}" to "Free · Pollinations.ai · {0}", "↻ Tạo lại" to "↻ Regenerate",
        "AI đang đọc và tóm tắt…" to "AI is reading and summarizing…", "AI có thể sai, hãy đối chiếu với SKILL.md gốc." to "AI can be wrong; check against the original SKILL.md.",
        "✨ Tóm tắt ngay" to "✨ Summarize now", "Đang tải SKILL.md…" to "Loading SKILL.md…", "AI tóm tắt" to "AI summaries",
        "Dùng AI miễn phí của Pollinations.ai, không cần tài khoản hay key. Nội dung skill/repo được gửi lên máy chủ AI để tóm tắt." to
            "Uses the free Pollinations.ai service, no account or key needed. Skill/repo content is sent to the AI server for summarizing.",
        "Tự tóm tắt khi mở skill/repo" to "Auto-summarize when opening a skill/repo", "Ngôn ngữ tóm tắt: {0}" to "Summary language: {0}",
        "Đã lưu {0} bản tóm tắt" to "{0} summaries saved", "AI miễn phí đang quá tải, thử lại sau ít phút." to "The free AI is busy, try again in a few minutes.",
        "Tìm repo, @tên-github hoặc owner/repo…" to "Search repos, @github-user or owner/repo…",
        "Tìm skill, @tên-github hoặc owner/repo…" to "Search skills, @github-user or owner/repo…",
        "🔍 Theo từ khoá" to "🔍 By keyword", "👤 Theo tên GitHub" to "👤 By GitHub username",
        "Repo {0} trên GitHub" to "Repo {0} on GitHub", "Repo của @{0} trên GitHub" to "@{0}'s repos on GitHub",
        "Giới thiệu" to "About", "Giới thiệu & Cập nhật" to "About & Updates", "Người tạo: Nguyễn Thanh MRT" to "Created by Nguyễn Thanh MRT",
        "Tự kiểm tra cập nhật khi mở app" to "Auto-check for updates on launch", "Lấy bản APK mới từ GitHub Releases" to "Fetch new APK releases from GitHub Releases",
        "Repo phát hành (owner/repo)" to "Release repo (owner/repo)", "Đang kiểm tra bản mới…" to "Checking for updates…", "Đang kiểm tra…" to "Checking…",
        "⟳ Kiểm tra cập nhật" to "⟳ Check for updates", "✓ Đang dùng bản mới nhất (v{0})" to "✓ Already on the latest version (v{0})",
        "Chưa có bản phát hành nào trên {0}" to "No releases found on {0}", "Không kiểm tra được cập nhật" to "Couldn't check for updates",
        "Có bản mới v{0}" to "Update available: v{0}", "Hiện tại: v{0} → Mới: v{1}" to "Current: v{0} → Latest: v{1}",
        "Dung lượng APK: {0}" to "APK size: {0}", "Tải & cài ngay" to "Download & install", "Mở trình cài đặt" to "Open installer",
        "Mở GitHub ↗" to "Open GitHub ↗", "Để sau" to "Later", "Tải bản cập nhật thất bại" to "Failed to download update",
        "Hãy bật cho phép cài ứng dụng từ SkillHub rồi quay lại bấm Cài đặt" to "Allow installing apps from SkillHub, then come back and tap Install",
        "★ {0} sao trên GitHub" to "★ {0} GitHub stars", "Sao repo" to "Repo stars", "sao" to "stars",
        "Xem bản gốc" to "Show original", "Xem bản dịch" to "Show translation", "Đã dịch" to "Translated", "Đang dịch…" to "Translating…",
        "Đã chép yêu cầu — dán vào khung chat AntiGem" to "Request copied — paste it into the AntiGem chat",
        "Không thấy AntiGem trên máy. Đã chép yêu cầu vào bộ nhớ tạm." to "AntiGem not found. The request was copied to the clipboard.",
    )
}

fun tr(vi: String) = I18n.tr(vi)
fun trf(vi: String, vararg args: Any?): String {
    var t = I18n.tr(vi)
    args.forEachIndexed { i, a -> t = t.replace("{$i}", a.toString()) }
    return t
}

/** Dịch máy offline (ML Kit), có bộ nhớ đệm. */
object MT {
    private val clients = HashMap<String, Translator>()
    private val ready = HashSet<String>()
    private val cache = HashMap<String, String>()
    private val lock = Mutex()

    private fun client(src: String, dst: String) = clients.getOrPut("$src>$dst") {
        Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(src).setTargetLanguage(dst).build())
    }

    fun cached(text: String, dst: String) = cache["$dst\u0000$text"]

    suspend fun translate(text: String, src: String = TranslateLanguage.ENGLISH, dst: String): String {
        if (text.isBlank() || src == dst) return text
        val key = "$dst\u0000$text"
        cache[key]?.let { return it }
        val c = client(src, dst)
        lock.withLock {
            if ("$src>$dst" !in ready) {
                I18n.status = "Đang tải model ${langName(dst)}…"
                val cond = DownloadConditions.Builder().apply { if (I18n.wifiOnly) requireWifi() }.build()
                try { c.downloadModelIfNeeded(cond).await() } finally { I18n.status = "" }
                ready += "$src>$dst"
            }
        }
        val out = c.translate(text).await()
        cache[key] = out
        return out
    }

    suspend fun downloaded(): List<String> = runCatching {
        RemoteModelManager.getInstance().getDownloadedModels(TranslateRemoteModel::class.java).await().map { it.language }
    }.getOrDefault(emptyList())

    suspend fun delete(lang: String) {
        RemoteModelManager.getInstance().deleteDownloadedModel(TranslateRemoteModel.Builder(lang).build()).await()
        ready.removeAll { it.endsWith(">$lang") || it.startsWith("$lang>") }
    }
}

/** Trả về bản dịch nội dung (mô tả, SKILL.md) theo cài đặt; hiện bản gốc trong lúc dịch. */
@Composable
fun translated(text: String, enabled: Boolean = true): String {
    val dst = I18n.content
    if (!enabled || dst == "off" || dst == TranslateLanguage.ENGLISH || text.isBlank()) return text
    val v by produceState(MT.cached(text, dst) ?: text, text, dst) {
        value = runCatching { MT.translate(text, TranslateLanguage.ENGLISH, dst) }.getOrDefault(text)
    }
    return v
}
