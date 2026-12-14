package com.antigem.skillhub

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.activity.SystemBarStyle
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch


class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val repo = Repo(applicationContext)
        UiTheme.prefs = UiPrefs.load(applicationContext)
        I18n.init(applicationContext)
        Ai.init(applicationContext)
        Installed.init(applicationContext)
        handleLink(intent)
        setContent { App(repo) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLink(intent)
    }

    private fun handleLink(i: Intent?) {
        val n = Installed.ingest(i?.data)
        if (n >= 0) Toast.makeText(this, trf("Đã đồng bộ {0} skill đã cài từ AntiGem", n), Toast.LENGTH_LONG).show()
    }
}

private fun Context.copy(t: String) {
    (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("skill", t))
    Toast.makeText(this, tr("Đã sao chép"), Toast.LENGTH_SHORT).show()
}

private fun Context.openUrl(u: String) = runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }

private fun fmt(n: Long): String = when {
    n >= 1_000_000 -> "%.1fM".format(n / 1e6)
    n >= 1_000 -> "%.1fK".format(n / 1e3)
    else -> n.toString()
}

data class Filters(val cat: String = "", val fn: String = "", val vendor: String = "Tất cả", val time: Int = 0, val sort: Int = 0, val source: String = "",
    val installed: Boolean = false, val safeOnly: Boolean = false)

private val TIME_OPTS = listOf("Mọi lúc", "7 ngày qua", "30 ngày qua", "90 ngày qua", "12 tháng qua")
private val TIME_DAYS = listOf(0L, 7L, 30L, 90L, 365L)
private val SORT_OPTS = listOf("Liên quan nhất", "Mới phát hành", "Mới cập nhật", "Nhiều sao nhất", "Tên A→Z")

private fun viDate(d: String) = if (d.length == 10) "${d.substring(8)}/${d.substring(5, 7)}/${d.substring(0, 4)}" else tr("Không rõ")

private fun applyFilters(all: List<Skill>, sq: Smart.Query, f: Filters): List<Skill> {
    val since = if (f.time == 0) "" else java.time.LocalDate.now().minusDays(TIME_DAYS[f.time]).toString()
    val scored = all.asSequence()
        .filter { f.cat.isEmpty() || it.category == f.cat }
        .filter { f.fn.isEmpty() || f.fn in it.functions }
        .filter { f.vendor == "Tất cả" || it.vendor == f.vendor }
        .filter { f.source.isEmpty() || it.source.equals(f.source, true) }
        .filter { !f.installed || Installed.scope(it.skillId) != null }
        .filter { !f.safeOnly || it.risks.isEmpty() }
        .filter { since.isEmpty() || it.created >= since }
        .map { Smart.score(it, sq) to it }.filter { it.first > 0 }
    return when (f.sort) {
        1 -> scored.sortedByDescending { it.second.created }
        2 -> scored.sortedByDescending { it.second.updated }
        3 -> scored.sortedByDescending { it.second.stars }
        4 -> scored.sortedBy { it.second.name.lowercase() }
        else -> scored.sortedWith(compareByDescending<Pair<Int, Skill>> { it.first }.thenByDescending { it.second.created })
    }.map { it.second }.toList()
}

private fun score(s: Skill, q: String): Int {
    if (q.isBlank()) return 1
    val n = s.name.lowercase(); val d = s.description.lowercase(); val src = s.source.lowercase()
    var sc = 0
    for (w in q.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }) {
        sc += when { n == w -> 10; n.contains(w) -> 6; src.contains(w) -> 3; d.contains(w) -> 2; else -> return 0 }
    }
    return sc
}

@Composable
fun App(repo: Repo) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("hub", Context.MODE_PRIVATE) }
    val scope = rememberCoroutineScope()
    var all by remember { mutableStateOf<List<Skill>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var filters by remember { mutableStateOf(Filters()) }
    var plat by remember { mutableStateOf(prefs.getString("plat", "claude-code")!!) }
    var favs by remember { mutableStateOf(prefs.getStringSet("favs", emptySet())!!.toSet()) }
    var favSkills by remember { mutableStateOf(prefs.getString("favData", "[]")!!) }
    var open by remember { mutableStateOf<Skill?>(null) }
    var openRepo by remember { mutableStateOf<RepoInfo?>(null) }
    var online by remember { mutableStateOf<List<Skill>>(emptyList()) }
    var onlineState by remember { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    var updateInfo by remember { mutableStateOf<ReleaseInfo?>(null) }

    LaunchedEffect(reload) { all = runCatching { repo.load() }.getOrDefault(emptyList()); loading = false }
    LaunchedEffect(Unit) {
        if (Updater.autoCheck(ctx)) {
            delay(2500)
            val res = Updater.check(ctx, force = false)
            if (res is Updater.CheckResult.UpdateAvailable) updateInfo = res.info
        }
    }
    var smartEn by remember { mutableStateOf("") }
    LaunchedEffect(query) {
        smartEn = ""
        if (query.trim().length < 3 || !Smart.hasVietnamese(query)) return@LaunchedEffect
        delay(500)
        // Chỉ dịch khi model tiếng Việt đã có sẵn (không tự tải 30 MB lúc đang gõ).
        if (com.google.mlkit.nl.translate.TranslateLanguage.VIETNAMESE in MT.downloaded())
            smartEn = runCatching { MT.translate(query.trim(), com.google.mlkit.nl.translate.TranslateLanguage.VIETNAMESE, com.google.mlkit.nl.translate.TranslateLanguage.ENGLISH) }.getOrDefault("")
    }
    LaunchedEffect(query) {
        online = emptyList(); onlineState = ""
        if (query.trim().length < 2) return@LaunchedEffect
        delay(450); onlineState = "loading"
        runCatching { repo.searchOnline(query.trim()) }
            .onSuccess { online = it; onlineState = ""; online = repo.enrich(it) }
            .onFailure { onlineState = tr("Không kết nối được skills.sh") }
    }

    fun toggleFav(s: Skill) {
        val arr = org.json.JSONArray(favSkills)
        val list = (0 until arr.length()).map { Skill.from(arr.getJSONObject(it)) }.filter { it.id != s.id }.toMutableList()
        favs = if (s.id in favs) favs - s.id else { list += s; favs + s.id }
        favSkills = org.json.JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()
        prefs.edit().putStringSet("favs", favs).putString("favData", favSkills).apply()
    }

    BackHandler(open != null || openRepo != null) { if (open != null) open = null else openRepo = null }

    val addRepo: (String) -> Unit = { r ->
        scope.launch {
            Toast.makeText(ctx, trf("Đang quét {0}…", r), Toast.LENGTH_SHORT).show()
            runCatching { repo.addRepo(r) }
                .onSuccess { Toast.makeText(ctx, trf("Đã thêm {0} skill", it), Toast.LENGTH_SHORT).show(); reload++ }
                .onFailure { Toast.makeText(ctx, it.message ?: tr("Lỗi"), Toast.LENGTH_LONG).show() }
        }
    }

    val ui = UiTheme.prefs
    val haze = remember { HazeState() }
    val activity = ctx as? ComponentActivity
    LaunchedEffect(ui.light) {
        activity?.enableEdgeToEdge(
            statusBarStyle = if (ui.light) SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
            else SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = if (ui.light) SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
            else SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
    }
    val dens = androidx.compose.ui.platform.LocalDensity.current
    MaterialTheme(colorScheme = schemeFor(ui)) {
    CompositionLocalProvider(LocalHaze provides haze,
        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(dens.density, dens.fontScale * ui.fontScale)) {
    Box(Modifier.fillMaxSize()) {
        Wallpaper(Modifier.hazeSource(haze, zIndex = 0f))
        AnimatedContent<Any?>(open ?: openRepo, transitionSpec = {
            (fadeIn() + slideInVertically { it / 12 }) togetherWith fadeOut()
        }, label = "nav") { cur ->
            if (cur is RepoInfo) {
                RepoDetail(cur, all.filter { it.source.equals(cur.full, true) }, repo.cls, favs, plat,
                    onBack = { openRepo = null }, onOpen = { open = it }, onFav = { toggleFav(it) },
                    onAdd = { addRepo(cur.full) },
                    onExplore = { filters = Filters(source = cur.full); tab = 0; openRepo = null })
            } else if (cur is Skill) {
                Detail(repo, cur, cur.id in favs, plat, onFilter = { filters = it; tab = 0; open = null }, onPlat = { plat = it; prefs.edit().putString("plat", it).apply() },
                    onFav = { toggleFav(it) }, onBack = { open = null })
            } else {
                Scaffold(containerColor = Color.Transparent, bottomBar = {
                    NavigationBar(containerColor = Color.Transparent, modifier = Modifier.glassBar(haze)) {
                        listOf("⌕" to tr("Khám phá"), "▦" to tr("Phân loại"), "⎇" to "Repo", "★" to tr("Đã lưu"), "⚙" to tr("Cài đặt")).forEachIndexed { i, (ic, l) ->
                            NavigationBarItem(selected = tab == i, onClick = { tab = i },
                                icon = { Text(ic, fontSize = 20.sp) }, label = { Text(l) },
                                colors = NavigationBarItemDefaults.colors(indicatorColor = Primary.copy(alpha = .18f),
                                    selectedIconColor = Primary, selectedTextColor = Primary, unselectedIconColor = Muted, unselectedTextColor = Muted))
                        }
                    }
                }) { pad ->
                    CompositionLocalProvider(LocalNavPad provides pad.calculateBottomPadding()) {
                    Column(Modifier.fillMaxSize().hazeSource(haze, zIndex = 1f).padding(top = pad.calculateTopPadding())) {
                        Header(if (tab == 1 || tab == 4) null else query, if (tab == 2) tr("Tìm repo, @tên-github hoặc owner/repo…") else null) { query = it }
                        when (tab) {
                            0 -> Explore(all, repo.cls, loading, query, { query = it }, smartEn, repo.repos, filters, { filters = it }, favs, online, onlineState, repo.generated,
                                onOpen = { open = it }, onFav = { toggleFav(it) },
                                onAddRepo = addRepo)
                            1 -> Categories(all, repo.cls, favs, onPick = { filters = it; tab = 0 }, onOpen = { open = it }, onFav = { toggleFav(it) })
                            2 -> RepoScreen(repo, all, query, onOpenRepo = { openRepo = it })
                            3 -> {
                                var seg by rememberSaveable { mutableIntStateOf(0) }
                                Row(Modifier.padding(16.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Chip(tr("★ Đã lưu"), seg == 0) { seg = 0 }
                                    Chip(trf("✓ Đã cài ({0})", Installed.count), seg == 1) { seg = 1 }
                                }
                                if (seg == 0) {
                                    val arr = org.json.JSONArray(favSkills)
                                    val list = (0 until arr.length()).map { Skill.from(arr.getJSONObject(it)) }
                                        .filter { score(it, query) > 0 }
                                    if (list.isEmpty()) Empty(tr("Chưa lưu skill nào.\nNhấn ★ trên skill để lưu lại tra cứu nhanh."))
                                    else LazyColumn(contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp + LocalNavPad.current)) {
                                        items(list, key = { it.id }) { SkillCard(it, repo.cls, true, { open = it }, { toggleFav(it) }) }
                                    }
                                } else InstalledView(all, repo.cls, favs, query, onOpen = { open = it }, onFav = { toggleFav(it) })
                            }
                            else -> Platforms(repo, plat, repo.generated, all.size,
                                onPlat = { plat = it; prefs.edit().putString("plat", it).apply() },
                                onRefresh = { prog -> repo.refreshAll(all, prog).also { reload++ } },
                                onUpdateFound = { updateInfo = it })
                        }
                    }
                    }
                }
            }
        }
        updateInfo?.let { UpdateDialog(it) { updateInfo = null } }
    }
    }
    }
}

@Composable
private fun Header(query: String?, hint: String? = null, onQuery: (String) -> Unit) {
    Column(Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp)) {
        if (I18n.status.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(bottom = 8.dp).glass(Accent, 10.dp).padding(10.dp, 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(14.dp), color = Accent, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp)); Text(I18n.status, color = TextC, fontSize = 12.5.sp)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(Primary), contentAlignment = Alignment.Center) {
                Text("S", color = OnPrimary, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
            }
            Spacer(Modifier.width(10.dp))
            Column {
                Text("SkillHub", fontWeight = FontWeight.Bold, fontSize = 20.sp, color = TextC)
                Text(tr("Tra cứu Agent Skills dùng chung mọi nền tảng AI"), fontSize = 12.sp, color = Muted)
            }
        }
        if (query != null) {
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(query, onQuery, Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text(hint ?: tr("Tìm skill, @tên-github hoặc owner/repo…"), color = Muted) },
                leadingIcon = { Text("⌕", color = Muted, fontSize = 18.sp) },
                trailingIcon = { if (query.isNotEmpty()) Text("✕", color = Muted, modifier = Modifier.clickable { onQuery("") }.padding(12.dp)) },
                shape = RoundedCornerShape(14.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = Surface, unfocusedContainerColor = Surface,
                    focusedBorderColor = Primary, unfocusedBorderColor = Line, cursorColor = Primary))
        }
    }
}

@Composable
private fun Chip(t: String, on: Boolean, onClick: () -> Unit) {
    Text(t, fontSize = 13.sp, color = if (on) OnPrimary else Muted, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
        modifier = Modifier.clip(RoundedCornerShape(99.dp)).background(if (on) Primary else Surface)
            .border(1.dp, if (on) Primary else Line, RoundedCornerShape(99.dp)).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp))
}

@Composable
private fun FilterMenu(label: String, value: String, active: Boolean, options: List<String>, onSelect: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Text("${tr(label)}: ${tr(value)} ▾", fontSize = 12.5.sp, color = if (active) Primary else TextC, maxLines = 1,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Surface2)
                .border(1.dp, if (active) Primary else Line, RoundedCornerShape(8.dp)).clickable { open = true }
                .padding(horizontal = 10.dp, vertical = 7.dp))
        DropdownMenu(open, { open = false }, containerColor = Solid) {
            options.forEachIndexed { i, o -> DropdownMenuItem({ Text(tr(o), color = TextC) }, { open = false; onSelect(i) }) }
        }
    }
}

@Composable
private fun Explore(
    all: List<Skill>, cls: Classifier, loading: Boolean, query: String, onQuery: (String) -> Unit, smartEn: String, repos: List<RepoInfo>, f: Filters, onFilters: (Filters) -> Unit, favs: Set<String>,
    online: List<Skill>, onlineState: String, generated: String,
    onOpen: (Skill) -> Unit, onFav: (Skill) -> Unit, onAddRepo: (String) -> Unit,
) {
    val vendors = remember(all) { listOf("Tất cả") + all.groupingBy { it.vendor }.eachCount().entries.sortedByDescending { it.value }.map { it.key } }
    val catCount = remember(all) { all.groupingBy { it.category }.eachCount() }
    remember(all) { Smart.buildVocab(all) }
    val sq = remember(all, query, smartEn) { Smart.parse(query, smartEn) }
    val list = remember(all, sq, f) { applyFilters(all, sq, f) }
    val intents = remember(sq) { Smart.intents(sq, cls) }
    val sugg = remember(all, query) { Smart.suggest(query, all, repos) }
    val localIds = remember(all) { all.map { it.id.lowercase() }.toHashSet() }
    val extraOnline = online.filter { it.id.lowercase() !in localIds }
        .filter { f.cat.isEmpty() || it.category.isEmpty() || it.category == f.cat }
    var showAdd by remember { mutableStateOf(false) }

    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.padding(top = 8.dp)) {
        item { Chip(tr("Tất cả"), f.cat.isEmpty()) { onFilters(f.copy(cat = "")) } }
        items(cls.cats().filter { (catCount[it.id] ?: 0) > 0 }) { c ->
            Chip("${c.icon} ${c.name} ${catCount[c.id] ?: 0}", c.id == f.cat) { onFilters(f.copy(cat = if (c.id == f.cat) "" else c.id)) }
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(16.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (f.source.isNotEmpty()) Text("Repo: ${f.source} ✕", fontSize = 12.5.sp, color = OnPrimary, maxLines = 1,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(Primary).clickable { onFilters(f.copy(source = "")) }
                .padding(horizontal = 10.dp, vertical = 7.dp))
        Text(tr("✓ Đã cài"), fontSize = 12.5.sp, color = if (f.installed) OnPrimary else TextC, maxLines = 1,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(if (f.installed) Primary else Surface2)
                .border(1.dp, if (f.installed) Primary else Line, RoundedCornerShape(8.dp)).clickable { onFilters(f.copy(installed = !f.installed)) }
                .padding(horizontal = 10.dp, vertical = 7.dp))
        Text(tr("🛡 An toàn"), fontSize = 12.5.sp, color = if (f.safeOnly) OnPrimary else TextC, maxLines = 1,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(if (f.safeOnly) Primary else Surface2)
                .border(1.dp, if (f.safeOnly) Primary else Line, RoundedCornerShape(8.dp)).clickable { onFilters(f.copy(safeOnly = !f.safeOnly)) }
                .padding(horizontal = 10.dp, vertical = 7.dp))
        val fns = cls.fns()
        FilterMenu(tr("Chức năng"), cls.fn(f.fn)?.name ?: tr("Tất cả"), f.fn.isNotEmpty(), listOf(tr("Tất cả")) + fns.map { it.name }) {
            onFilters(f.copy(fn = if (it == 0) "" else fns[it - 1].id))
        }
        FilterMenu(tr("Phát hành"), TIME_OPTS[f.time], f.time > 0, TIME_OPTS) { onFilters(f.copy(time = it)) }
        FilterMenu(tr("Sắp xếp"), SORT_OPTS[f.sort], f.sort > 0, SORT_OPTS) { onFilters(f.copy(sort = it)) }
        FilterMenu(tr("Nguồn"), f.vendor, f.vendor != "Tất cả", vendors) { onFilters(f.copy(vendor = vendors[it])) }
        if (f != Filters()) Text(tr("✕ Xoá lọc"), fontSize = 12.5.sp, color = Warn,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { onFilters(Filters()) }.padding(horizontal = 8.dp, vertical = 7.dp))
    }
    if (loading) { Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Primary) }; return }
    val scope = rememberCoroutineScope()
    var aiPicks by remember(query) { mutableStateOf(Ai.pickCache[query.trim()]) }
    var aiBusy by remember(query) { mutableStateOf(false) }
    var aiErr by remember(query) { mutableStateOf("") }
    val ctxE = androidx.compose.ui.platform.LocalContext.current
    val autoPick = remember { ctxE.getSharedPreferences("hub", Context.MODE_PRIVATE).getBoolean("aiAutoPick", true) }
    fun runPick() {
        if (aiBusy) return
        aiBusy = true; aiErr = ""
        scope.launch {
            runCatching { Ai.pick(query.trim(), all) }.onSuccess { aiPicks = it }.onFailure { aiErr = it.message ?: tr("Lỗi") }
            aiBusy = false
        }
    }
    // Tự hỏi AI khi người dùng gõ một câu (≥ 4 từ) rồi dừng gõ.
    LaunchedEffect(query) {
        if (!autoPick || aiPicks != null || query.trim().split(Regex("\\s+")).size < 4) return@LaunchedEffect
        delay(1800); runPick()
    }
    LazyColumn(contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 24.dp + LocalNavPad.current)) {
        if (query.isNotBlank() && (sugg.isNotEmpty() || sq.corrections.isNotEmpty() || intents.first.isNotEmpty() || intents.second.isNotEmpty())) item {
            Column(Modifier.padding(bottom = 10.dp).fillMaxWidth()) {
                if (sq.corrections.isNotEmpty()) {
                    val fixed = sq.corrections.entries.fold(Smart.strip(query)) { acc, e -> acc.replace(e.key, e.value) }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
                        Text(tr("Có phải bạn muốn tìm:"), color = Muted, fontSize = 13.sp); Spacer(Modifier.width(6.dp))
                        Text(fixed, color = Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.clickable { onQuery(fixed) })
                    }
                }
                if (intents.first.isNotEmpty() || intents.second.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("✨ AI hiểu là:"), color = Muted, fontSize = 12.5.sp)
                    intents.first.forEach { c -> Chip("${c.icon} ${c.name}", f.cat == c.id) { onFilters(f.copy(cat = if (f.cat == c.id) "" else c.id)) } }
                    intents.second.forEach { fn -> Chip(fn.name, f.fn == fn.id) { onFilters(f.copy(fn = if (f.fn == fn.id) "" else fn.id)) } }
                }
                if (sugg.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Gợi ý:"), color = Muted, fontSize = 12.5.sp)
                    sugg.forEach { g -> Text(g, fontSize = 12.5.sp, color = TextC, modifier = Modifier.clip(RoundedCornerShape(99.dp)).background(Surface2)
                        .border(1.dp, Line, RoundedCornerShape(99.dp)).clickable { onQuery(g) }.padding(horizontal = 10.dp, vertical = 5.dp)) }
                }
            }
        }
        if (query.trim().length >= 3) item {
            Column(Modifier.padding(bottom = 10.dp).fillMaxWidth().glass(Accent.copy(alpha = .7f)).padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("✨", fontSize = 16.sp); Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(tr("Hỏi AI chọn skill"), fontWeight = FontWeight.SemiBold, color = TextC, fontSize = 14.sp)
                        Text(tr("Mô tả việc cần làm bằng câu bình thường, AI chọn 5 skill hợp nhất"), color = Muted, fontSize = 11.5.sp)
                    }
                    if (!aiBusy) TextButton({ aiPicks = null; Ai.pickCache.remove(query.trim()); runPick() }) { Text(if (aiPicks == null) tr("Hỏi") else tr("↻ Hỏi lại"), color = Accent, fontWeight = FontWeight.SemiBold) }
                }
                if (aiBusy) {
                    LinearProgressIndicator(Modifier.padding(top = 8.dp).fillMaxWidth(), color = Accent, trackColor = Surface2)
                    if (Ai.waitStatus.isNotEmpty()) Text(Ai.waitStatus, color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                }
                if (aiErr.isNotEmpty()) Text(aiErr, color = Warn, fontSize = 12.5.sp, modifier = Modifier.padding(top = 6.dp))
                aiPicks?.let { picks ->
                    if (picks.isEmpty()) Text(tr("AI không tìm được skill phù hợp, thử mô tả khác."), color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                    picks.forEachIndexed { i, (sk, why) ->
                        Column(Modifier.padding(top = 8.dp).fillMaxWidth().glass(radius = 12.dp).clickable { onOpen(sk) }.padding(10.dp)) {
                            Text("${i + 1}. ${sk.name}", fontWeight = FontWeight.SemiBold, color = TextC)
                            Text(sk.source, color = Accent, fontSize = 12.sp)
                            if (why.isNotBlank()) Text(why, color = TextC, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }
            }
        }
        item { Text(trf("{0} skill trong chỉ mục · cập nhật {1}", list.size, generated), color = Muted, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp)) }
        items(list.take(400), key = { it.id }) { SkillCard(it, cls, it.id in favs, { onOpen(it) }, { onFav(it) }) }
        if (query.trim().length >= 2 && f.fn.isEmpty() && f.time == 0 && f.vendor == "Tất cả") {
            item {
                Row(Modifier.padding(top = 14.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Trên skills.sh"), fontWeight = FontWeight.SemiBold, color = TextC)
                    Spacer(Modifier.width(8.dp))
                    when {
                        onlineState == "loading" -> CircularProgressIndicator(Modifier.size(14.dp), color = Primary, strokeWidth = 2.dp)
                        onlineState.isNotEmpty() -> Text(onlineState, color = Warn, fontSize = 12.sp)
                        else -> Text(trf("{0} kết quả thêm", extraOnline.size), color = Muted, fontSize = 12.sp)
                    }
                }
            }
            items(extraOnline, key = { "o:" + it.id }) { SkillCard(it, cls, it.id in favs, { onOpen(it) }, { onFav(it) }) }
        }
        if (query.isNotBlank()) item { WebFallback(query, false, list.isEmpty() && extraOnline.isEmpty() && onlineState != "loading") }
        else if (list.isEmpty()) item { Empty(tr("Không có skill phù hợp với bộ lọc.")) }
        item {
            OutlinedButton({ showAdd = true }, Modifier.fillMaxWidth().padding(top = 8.dp), border = BorderStroke(1.dp, Line)) {
                Text(tr("＋ Thêm repo GitHub chứa skill"), color = Accent)
            }
        }
    }
    if (showAdd) {
        var t by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { showAdd = false }, containerColor = Solid,
            title = { Text(tr("Thêm repo GitHub")) },
            text = {
                Column {
                    Text(tr("Nhập owner/repo. App sẽ quét mọi file SKILL.md."), color = Muted, fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(t, { t = it }, singleLine = true, placeholder = { Text("vd: anthropics/skills") },
                        keyboardActions = KeyboardActions(onDone = { if (t.isNotBlank()) { showAdd = false; onAddRepo(t) } }))
                }
            },
            confirmButton = { TextButton({ if (t.isNotBlank()) { showAdd = false; onAddRepo(t) } }) { Text(tr("Quét"), color = Primary) } },
            dismissButton = { TextButton({ showAdd = false }) { Text(tr("Huỷ"), color = Muted) } })
    }
}

@Composable
private fun Empty(t: String) {
    Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
        Text(t, color = Muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
private fun Tag(t: String, color: Color = Muted) {
    Text(t, fontSize = 11.sp, color = color, modifier = Modifier.clip(RoundedCornerShape(99.dp)).background(Surface2)
        .border(1.dp, Line, RoundedCornerShape(99.dp)).padding(horizontal = 8.dp, vertical = 2.dp))
}

@Composable
private fun SkillCard(s: Skill, cls: Classifier, fav: Boolean, onClick: () -> Unit, onFav: () -> Unit) {
    Column(Modifier.padding(bottom = 10.dp).fillMaxWidth().glass().clickable(onClick = onClick).padding(14.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(s.name, fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp, color = TextC)
                Text(s.source, color = Accent, fontSize = 12.5.sp)
            }
            Text("★", fontSize = 22.sp, color = if (fav) Warn else Muted, modifier = Modifier.clickable(onClick = onFav).padding(horizontal = 6.dp))
        }
        if (s.description.isNotBlank()) {
            Text(translated(s.description), color = Muted, fontSize = 13.5.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        }
        Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (s.category.isNotEmpty()) cls.cat(s.category).let { Tag("${it.icon} ${it.name}", Accent) }
            s.functions.take(2).forEach { id -> cls.fn(id)?.let { Tag(it.name) } }
        }
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Tag(tr(s.vendor), if (s.vendor == "skills.sh") Primary else Muted)
            Installed.scope(s.skillId)?.let {
                if (Installed.outdated(s)) Tag(tr("↑ Có bản mới"), Warn) else Tag(tr("✓ Đã cài"), Primary)
            }
            if (s.risks.isNotEmpty()) Tag("⚠ ${s.risks.size}", Warn)
            val stars = s.stars.takeIf { it > 0 } ?: RepoStars.of(s.source)
            if (stars > 0) Tag("★ ${fmt(stars.toLong())}", Warn)
            if (s.installs > 0) Tag(trf("⤓ {0} lượt cài", fmt(s.installs)))
            if (s.created.isNotEmpty()) Text(trf("Phát hành {0}", viDate(s.created)), fontSize = 11.5.sp, color = Muted)
        }
    }
}

@Composable
private fun CodeBox(t: String) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Box(Modifier.padding(vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Code).border(1.dp, Line, RoundedCornerShape(8.dp))) {
        SelectionContainer {
            Text(t, fontFamily = FontFamily.Monospace, fontSize = 12.5.sp, color = TextC, lineHeight = 18.sp,
                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(12.dp, 12.dp, 64.dp, 12.dp))
        }
        Text(tr("Chép"), fontSize = 11.sp, color = TextC, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)
            .clip(RoundedCornerShape(6.dp)).background(Surface2).clickable { ctx.copy(t) }.padding(horizontal = 8.dp, vertical = 4.dp))
    }
}

@Composable
private fun Detail(repo: Repo, base: Skill, fav: Boolean, plat: String, onFilter: (Filters) -> Unit, onPlat: (String) -> Unit, onFav: (Skill) -> Unit, onBack: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var s by remember(base.id) { mutableStateOf(base) }
    var md by remember(base.id) { mutableStateOf<String?>(null) }
    var err by remember(base.id) { mutableStateOf("") }
    LaunchedEffect(base.id) {
        runCatching {
            val r = repo.resolve(base); s = r
            if (r.path.isBlank()) error(if (r.isGithub) tr("Không tìm thấy SKILL.md trong repo") else tr("Skill không nằm trên GitHub"))
            md = repo.skillMd(r)
        }.onFailure { err = it.message ?: tr("Không tải được (cần mạng)") }
    }
    val p = PLATFORMS.firstOrNull { it.id == plat } ?: PLATFORMS[0]
    val npx = "npx skills add ${s.source} --skill ${s.skillId} -a ${p.id}"
    val git = "git clone --depth 1 https://github.com/${s.source}.git /tmp/sk && \\\n  mkdir -p ${p.user} && \\\n  cp -r /tmp/sk/${s.folder.ifBlank { "." }} ${p.user}${s.skillId}"
    val web = if (s.isGithub) "https://github.com/${s.source}/tree/${s.branch}/${s.folder}" else "https://skills.sh/${s.id}"

    Column(Modifier.fillMaxSize().background(Bg).systemBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onBack) { Text(tr("← Quay lại"), color = TextC) }
            Spacer(Modifier.weight(1f))
            TextButton({ onFav(s) }) { Text(if (fav) tr("★ Đã lưu") else tr("☆ Lưu"), color = if (fav) Warn else TextC) }
            TextButton({ ctx.openUrl(web) }) { Text(tr("Mở web ↗"), color = Accent) }
        }
        HorizontalDivider(color = Line)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
            Text(s.name, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = TextC)
            Text(listOf(s.source, s.vendor, s.license).filter { it.isNotBlank() }.joinToString(" · "), color = Accent, fontSize = 13.sp)
            val dStars = s.stars.takeIf { it > 0 } ?: RepoStars.of(s.source)
            if (dStars > 0 || s.installs > 0) Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (dStars > 0) Tag(trf("★ {0} sao trên GitHub", fmt(dStars.toLong())), Warn)
                if (s.installs > 0) Tag(trf("⤓ {0} lượt cài", fmt(s.installs)))
            }
            var showTr by remember(base.id) { mutableStateOf(true) }
            val canTr = I18n.content != "off" && I18n.content != com.google.mlkit.nl.translate.TranslateLanguage.ENGLISH
            if (s.description.isNotBlank()) Text(translated(s.description, showTr), color = Muted, modifier = Modifier.padding(top = 8.dp))
            if (canTr) Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Tag("🌐 " + (if (showTr) tr("Đã dịch") + " · " + langName(I18n.content) else "English"), Accent)
                Spacer(Modifier.width(8.dp))
                Text(if (showTr) tr("Xem bản gốc") else tr("Xem bản dịch"), color = Accent, fontSize = 13.sp,
                    modifier = Modifier.clickable { showTr = !showTr }.padding(4.dp))
            }
            AiBox("skill:${s.id}", md != null || err.isNotEmpty()) { force -> Ai.skill(s, md, force) }
            Section(tr("Thông tin"))
            Column(Modifier.fillMaxWidth().glass().padding(horizontal = 14.dp, vertical = 6.dp)) {
                val c = repo.cls.cat(s.category.ifEmpty { "other" })
                InfoRow(tr("Phân loại")) { Text("${c.icon} ${c.name}", color = Accent, modifier = Modifier.clickable { onFilter(Filters(cat = c.id)) }) }
                InfoRow(tr("Chức năng")) {
                    if (s.functions.isEmpty()) Text("—", color = Muted)
                    else Column(horizontalAlignment = Alignment.End) {
                        s.functions.forEach { id -> repo.cls.fn(id)?.let { fn -> Text(fn.name, color = TextC, modifier = Modifier.clickable { onFilter(Filters(fn = fn.id)) }) } }
                    }
                }
                InfoRow(tr("Phát hành")) { Text(viDate(s.created), color = TextC) }
                InfoRow(tr("Cập nhật")) { Text(viDate(s.updated), color = TextC) }
                InfoRow(tr("Nguồn")) { Text(tr(s.vendor), color = TextC) }
                if (s.installs > 0) InfoRow(tr("Lượt cài")) { Text(fmt(s.installs), color = TextC) }
                if (s.stars > 0) InfoRow(tr("Sao repo")) { Text("★ " + fmt(s.stars.toLong()), color = TextC) }
            }
            SecurityBox(s)
            if (s.alsoIn.isNotEmpty()) {
                Section(tr("Cũng có trong"))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    s.alsoIn.forEach { Tag(it, Accent) }
                }
            }
            if (s.isGithub && s.path.isNotBlank()) AntigemBox({ g -> Antigem.skillPrompt(s, g) }, { g -> Antigem.skillCmd(s, g) }, tr("Cài vào AntiGem"), s)
            Section(tr("Cài cho"))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(PLATFORMS) { x ->
                    val on = x.id == p.id
                    Text(x.name, fontSize = 13.sp, color = if (on) OnPrimary else Muted,
                        modifier = Modifier.clip(RoundedCornerShape(99.dp)).background(if (on) Primary else Surface)
                            .border(1.dp, if (on) Primary else Line, RoundedCornerShape(99.dp)).clickable { onPlat(x.id) }
                            .padding(horizontal = 12.dp, vertical = 6.dp))
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(trf("Cách 1 · CLI skills (cài cho {0})", p.name), color = Muted, fontSize = 13.sp)
            CodeBox(npx)
            if (s.isGithub) {
                Text(trf("Cách 2 · Chép thủ công vào {0}  (dự án: {1})", p.user, p.proj), color = Muted, fontSize = 13.sp)
                CodeBox(git)
            }
            Section(tr("Nội dung SKILL.md"))
            Column(Modifier.fillMaxWidth().glass().padding(14.dp)) {
                when {
                    md != null -> Markdown(md!!, canTr && showTr)
                    err.isNotEmpty() -> Text(err, color = Warn)
                    else -> LinearProgressIndicator(Modifier.fillMaxWidth(), color = Primary, trackColor = Surface2)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun InfoRow(label: String, value: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.Top) {
        Text(label, color = Muted, fontSize = 13.5.sp, modifier = Modifier.width(96.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.TopEnd) { value() }
    }
    HorizontalDivider(color = Line.copy(alpha = .5f))
}

@Composable
private fun Categories(all: List<Skill>, cls: Classifier, favs: Set<String>, onPick: (Filters) -> Unit, onOpen: (Skill) -> Unit, onFav: (Skill) -> Unit) {
    val catCount = remember(all) { all.groupingBy { it.category }.eachCount() }
    val fnCount = remember(all) { all.flatMap { it.functions }.groupingBy { it }.eachCount() }
    val recent = remember(all) { all.filter { it.created.isNotEmpty() }.sortedByDescending { it.created }.take(15) }
    val monthly = remember(all) {
        all.filter { it.created.length >= 7 }.groupingBy { it.created.substring(0, 7) }.eachCount().toSortedMap().entries.toList().takeLast(12)
    }
    LazyColumn(contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp + LocalNavPad.current)) {
        item { Section(tr("Phân loại")) }
        items(cls.cats().filter { (catCount[it.id] ?: 0) > 0 }.chunked(2)) { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                row.forEach { c ->
                    Column(Modifier.weight(1f).glass()
                        .clickable { onPick(Filters(cat = c.id)) }.padding(12.dp)) {
                        Text(c.icon, fontSize = 22.sp)
                        Text(c.name, fontWeight = FontWeight.SemiBold, color = TextC, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${catCount[c.id] ?: 0} skill", color = Muted, fontSize = 12.sp)
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        item { Section(tr("Chức năng")) }
        item {
            val max = (fnCount.values.maxOrNull() ?: 1).toFloat()
            Column(Modifier.fillMaxWidth().glass().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                cls.fns().sortedByDescending { fnCount[it.id] ?: 0 }.forEach { fn ->
                    val n = fnCount[fn.id] ?: 0
                    Column(Modifier.fillMaxWidth().clickable { onPick(Filters(fn = fn.id)) }) {
                        Row { Text(fn.name, color = TextC, fontSize = 13.5.sp, modifier = Modifier.weight(1f)); Text("$n", color = Muted, fontSize = 13.sp) }
                        Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(Surface2)) {
                            Box(Modifier.fillMaxWidth(n / max).fillMaxHeight().clip(RoundedCornerShape(3.dp)).background(Primary))
                        }
                    }
                }
            }
        }
        if (monthly.isNotEmpty()) {
            item { Section(tr("Số skill phát hành theo tháng")) }
            item {
                val max = monthly.maxOf { it.value }.toFloat()
                Row(Modifier.fillMaxWidth().height(130.dp).glass().padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Bottom) {
                    monthly.forEach { (m, n) ->
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("$n", fontSize = 9.sp, color = Muted)
                            Box(Modifier.fillMaxWidth().height((70 * n / max).dp.coerceAtLeast(2.dp)).clip(RoundedCornerShape(3.dp)).background(Accent))
                            Text(m.substring(5) + "/" + m.substring(2, 4), fontSize = 8.5.sp, color = Muted)
                        }
                    }
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Section(tr("Mới phát hành"))
                Spacer(Modifier.weight(1f))
                Text(tr("Xem tất cả →"), color = Accent, fontSize = 13.sp, modifier = Modifier.padding(top = 14.dp).clickable { onPick(Filters(sort = 1)) })
            }
        }
        items(recent, key = { "r:" + it.id }) { SkillCard(it, cls, it.id in favs, { onOpen(it) }, { onFav(it) }) }
    }
}

private val REPO_SORT = listOf("Nhiều skill", "Nhiều sao", "Mới cập nhật", "Skill mới nhất", "Tên A→Z")

private data class RepoAgg(val info: RepoInfo, val count: Int, val cats: List<Pair<String, Int>>, val first: String, val last: String)

private fun aggregate(repos: List<RepoInfo>, all: List<Skill>): List<RepoAgg> {
    val by = all.groupBy { it.source.lowercase() }
    return repos.map { r ->
        val sk = by[r.full.lowercase()].orEmpty()
        val dates = sk.map { it.created }.filter { it.isNotEmpty() }
        RepoAgg(r, sk.size, sk.groupingBy { it.category }.eachCount().entries.sortedByDescending { it.value }.map { it.key to it.value },
            dates.minOrNull() ?: "", dates.maxOrNull() ?: "")
    }
}

@Composable
private fun RepoScreen(repo: Repo, all: List<Skill>, query: String, onOpenRepo: (RepoInfo) -> Unit) {
    var sort by rememberSaveable { mutableIntStateOf(0) }
    var byUser by rememberSaveable { mutableStateOf(false) }
    var online by remember { mutableStateOf<List<RepoInfo>>(emptyList()) }
    var state by remember { mutableStateOf("") }
    val agg = remember(all, repo.repos) { aggregate(repo.repos, all) }
    val q = query.trim().lowercase()
    val ghClean = remember(query) { Smart.cleanGithub(query).lowercase() }
    val userMode = byUser || ghClean.startsWith("@")
    val list = remember(agg, q, ghClean, userMode, sort) {
        agg.filter { a ->
            when {
                q.isEmpty() -> true
                ghClean.contains('/') -> a.info.full.lowercase().contains(ghClean)
                userMode -> a.info.full.substringBefore('/').lowercase().contains(ghClean.removePrefix("@").ifEmpty { q.removePrefix("@") })
                else -> q.split(Regex("\\s+")).all { w ->
                    a.info.full.lowercase().contains(w) || a.info.description.lowercase().contains(w) || a.info.vendor.lowercase().contains(w) ||
                        a.info.topics.any { it.contains(w) }
                }
            }
        }
            .let { l -> when (sort) {
                1 -> l.sortedByDescending { it.info.stars }
                2 -> l.sortedByDescending { it.info.pushed }
                3 -> l.sortedByDescending { it.last }
                4 -> l.sortedBy { it.info.full.lowercase() }
                else -> l.sortedByDescending { it.count }
            } }
    }
    LaunchedEffect(q, byUser) {
        online = emptyList(); state = ""
        if (q.isNotEmpty() && q.length < 2) return@LaunchedEffect
        delay(if (q.isEmpty()) 0 else 600); state = "loading"
        runCatching { repo.searchRepos(query.trim(), byUser) }.onSuccess { online = it; state = "" }.onFailure { state = it.message ?: tr("Không tìm được") }
    }
    val known = remember(agg) { agg.map { it.info.full.lowercase() }.toHashSet() }
    val extra = online.filter { it.full.lowercase() !in known }
    val totalSkills = agg.sumOf { it.count }; val totalStars = agg.sumOf { it.info.stars.toLong() }

    LazyColumn(contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp + LocalNavPad.current)) {
        item {
            Row(Modifier.padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Chip(tr("🔍 Theo từ khoá"), !byUser) { byUser = false }
                Chip(tr("👤 Theo tên GitHub"), byUser) { byUser = true }
            }
            Row(Modifier.fillMaxWidth().glass().padding(vertical = 12.dp)) {
                listOf("${agg.size}" to "repo", fmt(totalSkills.toLong()) to "skill", fmt(totalStars) to tr("tổng sao"),
                    "${agg.map { it.info.vendor }.distinct().size}" to tr("nguồn")).forEach { (v, l) ->
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(v, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = Primary)
                        Text(l, fontSize = 12.sp, color = Muted)
                    }
                }
            }
            Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(trf("Tổng hợp repo trong chỉ mục ({0})", list.size), fontWeight = FontWeight.SemiBold, color = TextC, modifier = Modifier.weight(1f))
                FilterMenu(tr("Xếp"), REPO_SORT[sort], sort > 0, REPO_SORT) { sort = it }
            }
        }
        items(list, key = { it.info.full }) { a -> RepoCard(a.info, a, repo.cls) { onOpenRepo(a.info) } }
        item {
            Row(Modifier.padding(top = 14.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(when {
                    q.isEmpty() -> tr("Nổi bật trên GitHub · topic agent-skills")
                    ghClean.contains('/') -> trf("Repo {0} trên GitHub", ghClean)
                    userMode -> trf("Repo của @{0} trên GitHub", ghClean.removePrefix("@").ifEmpty { q.removePrefix("@").substringBefore(' ') })
                    else -> tr("Tìm trên GitHub")
                }, fontWeight = FontWeight.SemiBold, color = TextC)
                Spacer(Modifier.width(8.dp))
                when {
                    state == "loading" -> CircularProgressIndicator(Modifier.size(14.dp), color = Primary, strokeWidth = 2.dp)
                    state.isNotEmpty() -> Text(state, color = Warn, fontSize = 12.sp, maxLines = 2)
                    else -> Text("${extra.size} repo", color = Muted, fontSize = 12.sp)
                }
            }
        }
        items(extra, key = { "g:" + it.full }) { r -> RepoCard(r, null, repo.cls) { onOpenRepo(r) } }
        if (q.isNotEmpty()) item { WebFallback(q, true, list.isEmpty() && extra.isEmpty() && state != "loading") }
    }
}

@Composable
private fun RepoCard(r: RepoInfo, a: RepoAgg?, cls: Classifier, onClick: () -> Unit) {
    Column(Modifier.padding(bottom = 10.dp).fillMaxWidth().glass().clickable(onClick = onClick).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(r.full.substringAfter('/'), fontWeight = FontWeight.SemiBold, fontSize = 15.5.sp, color = TextC)
                Text(r.full.substringBefore('/') + " · " + tr(r.vendor), color = Accent, fontSize = 12.5.sp)
            }
            if (a != null) Column(horizontalAlignment = Alignment.End) {
                Text("${a.count}", fontWeight = FontWeight.Bold, color = Primary, fontSize = 18.sp)
                Text("skill", color = Muted, fontSize = 11.sp)
            }
        }
        if (r.description.isNotBlank()) Text(r.description, color = Muted, fontSize = 13.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
        if (a != null && a.cats.isNotEmpty()) {
            Row(Modifier.padding(top = 8.dp).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))) {
                val palette = listOf(Primary, Accent, Warn, Color(0xFFF472B6), Color(0xFFA78BFA), Muted)
                a.cats.take(6).forEachIndexed { i, (_, n) -> Box(Modifier.weight(n.toFloat()).fillMaxHeight().background(palette[i])) }
            }
            Text(a.cats.take(3).joinToString("  ") { (c, n) -> cls.cat(c).let { "${it.icon} ${it.name} $n" } }, color = Muted, fontSize = 11.5.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (r.stars > 0) Tag("★ ${fmt(r.stars.toLong())}", Warn)
            if (r.license.isNotEmpty()) Tag(r.license)
            if (r.pushed.isNotEmpty()) Text(trf("Cập nhật {0}", viDate(r.pushed)), fontSize = 11.5.sp, color = Muted)
        }
    }
}

@Composable
private fun RepoDetail(
    r: RepoInfo, skills: List<Skill>, cls: Classifier, favs: Set<String>, plat: String,
    onBack: () -> Unit, onOpen: (Skill) -> Unit, onFav: (Skill) -> Unit, onAdd: () -> Unit, onExplore: () -> Unit,
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val a = remember(r, skills) { aggregate(listOf(r), skills).first() }
    val fnCount = remember(skills) { skills.flatMap { it.functions }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value } }
    val p = PLATFORMS.firstOrNull { it.id == plat } ?: PLATFORMS[0]
    LazyColumn(Modifier.fillMaxSize().background(Bg).systemBarsPadding()) {
        item {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onBack) { Text(tr("← Quay lại"), color = TextC) }
                Spacer(Modifier.weight(1f))
                TextButton({ ctx.openUrl("https://github.com/${r.full}") }) { Text("GitHub ↗", color = Accent) }
            }
            HorizontalDivider(color = Line)
        }
        item {
            Column(Modifier.padding(16.dp)) {
                Text(r.full, fontSize = 21.sp, fontWeight = FontWeight.Bold, color = TextC)
                Text(tr(r.vendor), color = Accent, fontSize = 13.sp)
                if (r.description.isNotBlank()) Text(r.description, color = Muted, modifier = Modifier.padding(top = 8.dp))
                Row(Modifier.padding(top = 14.dp).fillMaxWidth().glass().padding(vertical = 12.dp)) {
                    listOf("${a.count}" to "skill", fmt(r.stars.toLong()) to tr("sao"), fmt(r.forks.toLong()) to "fork", "${a.cats.size}" to tr("nhóm")).forEach { (v, l) ->
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(v, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = Primary); Text(l, fontSize = 12.sp, color = Muted)
                        }
                    }
                }
                AiBox("repo:${r.full}", true) { force -> Ai.repo(r, skills, cls, force) }
                Section(tr("Thông tin"))
                Column(Modifier.fillMaxWidth().glass().padding(horizontal = 14.dp, vertical = 6.dp)) {
                    InfoRow(tr("Tạo repo")) { Text(viDate(r.created), color = TextC) }
                    InfoRow(tr("Cập nhật")) { Text(viDate(r.pushed), color = TextC) }
                    InfoRow(tr("Skill đầu tiên")) { Text(viDate(a.first), color = TextC) }
                    InfoRow(tr("Skill mới nhất")) { Text(viDate(a.last), color = TextC) }
                    InfoRow(tr("Giấy phép")) { Text(r.license.ifEmpty { "—" }, color = TextC) }
                }
                if (r.topics.isNotEmpty()) {
                    Section(tr("Chủ đề"))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) { r.topics.forEach { Tag("#$it", Accent) } }
                }
                AntigemBox({ g -> Antigem.repoPrompt(r.full, a.count, g) }, { g -> Antigem.repoCmd(r.full, g) }, tr("Cài cả repo vào AntiGem"))
                Section(trf("Cài cả repo cho {0}", p.name))
                CodeBox("npx skills add ${r.full} -a ${p.id}")
                if (skills.isEmpty()) {
                    Button(onAdd, Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Primary, contentColor = OnPrimary)) {
                        Text(tr("＋ Quét & thêm repo vào chỉ mục"))
                    }
                    Text(tr("Repo chưa có trong chỉ mục. Quét để liệt kê mọi SKILL.md (tốn ~2 lượt GitHub API)."), color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                } else {
                    Section(tr("Phân bố theo nhóm"))
                    Column(Modifier.fillMaxWidth().glass().padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val max = a.cats.maxOf { it.second }.toFloat()
                        a.cats.forEach { (c, n) ->
                            Column {
                                Row { Text(cls.cat(c).let { "${it.icon} ${it.name}" }, color = TextC, fontSize = 13.5.sp, modifier = Modifier.weight(1f)); Text("$n", color = Muted, fontSize = 13.sp) }
                                Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(Surface2)) {
                                    Box(Modifier.fillMaxWidth(n / max).fillMaxHeight().background(Accent))
                                }
                            }
                        }
                    }
                    if (fnCount.isNotEmpty()) {
                        Section(tr("Chức năng chính"))
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            fnCount.take(6).forEach { (id, n) -> cls.fn(id)?.let { Tag("${it.name} · $n") } }
                        }
                    }
                    Row(Modifier.padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${skills.size} SKILL", color = Muted, fontSize = 12.sp, letterSpacing = 1.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        TextButton(onExplore) { Text(tr("Lọc trong Khám phá →"), color = Accent, fontSize = 13.sp) }
                        if (r.vendor == "Repo của tôi") TextButton(onAdd) { Text(tr("Quét lại"), color = Muted, fontSize = 13.sp) }
                    }
                }
            }
        }
        items(skills.sortedByDescending { it.created }, key = { it.id }) { s ->
            Box(Modifier.padding(horizontal = 16.dp)) { SkillCard(s, cls, s.id in favs, { onOpen(s) }, { onFav(s) }) }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun Section(t: String) {
    Text(t.uppercase(), color = Muted, fontSize = 12.sp, letterSpacing = 1.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 22.dp, bottom = 8.dp))
}

/** Markdown tối giản: tiêu đề, khối code, gạch đầu dòng, **đậm**, `code`. */
@Composable
private fun Markdown(src: String, translate: Boolean = false) {
    val body = src.replaceFirst(Regex("^\\uFEFF?---\\n[\\s\\S]*?\\n---\\n?"), "")
    val blocks = remember(src) {
        val out = ArrayList<Pair<String, String>>()
        val lines = body.lines(); var i = 0
        val para = StringBuilder()
        fun flush() { if (para.isNotBlank()) out += "p" to para.toString().trim(); para.clear() }
        while (i < lines.size) {
            val l = lines[i]
            when {
                l.trimStart().startsWith("```") -> {
                    flush(); val buf = StringBuilder(); i++
                    while (i < lines.size && !lines[i].trimStart().startsWith("```")) { buf.appendLine(lines[i]); i++ }
                    out += "code" to buf.toString().trimEnd()
                }
                l.startsWith("#") -> { flush(); val lvl = l.takeWhile { it == '#' }.length; out += "h$lvl" to l.drop(lvl).trim() }
                Regex("^\\s*([-*]|\\d+\\.) ").containsMatchIn(l) -> { flush(); out += "li" to l.trim().replaceFirst(Regex("^([-*]|\\d+\\.) "), "") }
                l.isBlank() -> flush()
                else -> para.append(l).append(' ')
            }
            i++
        }
        flush(); out
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEach { (k, v) ->
            when {
                k == "code" -> Text(v, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TextC,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Code)
                        .horizontalScroll(rememberScrollState()).padding(10.dp))
                k.startsWith("h") -> Text(inline(translated(v, translate)), fontWeight = FontWeight.Bold, color = TextC,
                    fontSize = when (k) { "h1" -> 20.sp; "h2" -> 17.sp; else -> 15.sp }, modifier = Modifier.padding(top = 6.dp))
                k == "li" -> Row { Text("•  ", color = Primary); Text(inline(translated(v, translate)), color = TextC, fontSize = 14.sp) }
                else -> Text(inline(translated(v, translate)), color = TextC, fontSize = 14.sp, lineHeight = 20.sp)
            }
        }
    }
}

private fun inline(t: String) = buildAnnotatedString {
    val re = Regex("\\*\\*(.+?)\\*\\*|`([^`]+)`|\\[([^\\]]+)\\]\\([^)]+\\)")
    var last = 0
    re.findAll(t).forEach { m ->
        append(t.substring(last, m.range.first))
        when {
            m.groupValues[1].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(m.groupValues[1]) }
            m.groupValues[2].isNotEmpty() -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = Code, color = Primary)) { append(m.groupValues[2]) }
            else -> withStyle(SpanStyle(color = Accent)) { append(m.groupValues[3]) }
        }
        last = m.range.last + 1
    }
    append(t.substring(last))
}

@Composable
private fun Platforms(repo: Repo, plat: String, generated: String, count: Int, onPlat: (String) -> Unit, onRefresh: suspend ((String) -> Unit) -> Int, onUpdateFound: (ReleaseInfo) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf("") }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
        LanguageSettings()
        AiSettings()
        Appearance()
        Section(tr("Nền tảng mặc định"))
        PLATFORMS.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                row.forEach { p ->
                    val on = p.id == plat
                    Column(Modifier.weight(1f).glass(if (on) Primary else Line).clickable { onPlat(p.id) }.padding(12.dp)) {
                        Text(p.name, fontWeight = FontWeight.SemiBold, color = if (on) Primary else TextC)
                        Text(p.proj, color = Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
        Section(tr("Chỉ mục"))
        Text(trf("{0} skill · cập nhật {1}\nNguồn: {2} repo chính thức/cộng đồng trên GitHub + tìm kiếm trực tuyến skills.sh.", count, generated, repo.repos.size),
            color = Muted, fontSize = 13.sp)
        Spacer(Modifier.height(10.dp))
        Button({
            if (busy.isEmpty()) scope.launch {
                busy = tr("Bắt đầu…")
                runCatching { onRefresh { r -> busy = trf("Đang quét {0}", r) } }
                    .onSuccess { Toast.makeText(ctx, trf("Đã cập nhật {0} skill", it), Toast.LENGTH_SHORT).show() }
                    .onFailure { Toast.makeText(ctx, it.message ?: tr("Lỗi"), Toast.LENGTH_LONG).show() }
                busy = ""
            }
        }, colors = ButtonDefaults.buttonColors(containerColor = Primary, contentColor = OnPrimary), modifier = Modifier.fillMaxWidth()) {
            Text(if (busy.isEmpty()) tr("Cập nhật chỉ mục từ GitHub") else busy, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        GithubTokenBox(repo)
        Section(tr("Agent Skills là gì?"))
        Text(buildAnnotatedString {
            append(tr("Một skill là thư mục chứa file "))
            withStyle(SpanStyle(fontFamily = FontFamily.Monospace, color = Primary)) { append("SKILL.md") }
            append(tr(" (frontmatter name + description) kèm script, tài liệu. Đây là chuẩn mở dùng chung cho Claude, Codex, Gemini CLI, Antigravity, Cursor, Copilot, OpenCode…: agent đọc mô tả và tự nạp skill khi phù hợp.\n\nCài nhanh bằng CLI chính thức, hoặc chép thư mục skill vào đường dẫn của nền tảng ở trên."))
        }, color = TextC, fontSize = 14.sp, lineHeight = 20.sp)
        CodeBox(tr("npx skills add <owner/repo> --skill <tên> -a <nền-tảng>"))
        val ver = remember { Updater.currentVersion(ctx) }
        var autoUpd by remember { mutableStateOf(Updater.autoCheck(ctx)) }
        var updRepo by remember { mutableStateOf(Updater.repo(ctx)) }
        var checking by remember { mutableStateOf(false) }
        var checkMsg by remember { mutableStateOf("") }
        var checkOk by remember { mutableStateOf(true) }
        Section(tr("Giới thiệu & Cập nhật"))
        Column(Modifier.fillMaxWidth().glass().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(Primary), contentAlignment = Alignment.Center) {
                    Text("S", color = OnPrimary, fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
                }
                Spacer(Modifier.width(10.dp))
                Column {
                    Text("SkillHub v$ver", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = TextC)
                    Text(tr("Người tạo: Nguyễn Thanh MRT"), color = Primary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Text(tr("Tra cứu Agent Skills dùng chung mọi nền tảng AI"), color = Muted, fontSize = 12.5.sp, modifier = Modifier.padding(top = 8.dp))
            HorizontalDivider(Modifier.padding(vertical = 12.dp), color = Line)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("Tự kiểm tra cập nhật khi mở app"), color = TextC, fontSize = 14.sp)
                    Text(tr("Lấy bản APK mới từ GitHub Releases"), color = Muted, fontSize = 12.sp)
                }
                Switch(autoUpd, { autoUpd = it; Updater.setAutoCheck(ctx, it) },
                    colors = SwitchDefaults.colors(checkedTrackColor = Primary, checkedThumbColor = OnPrimary))
            }
            OutlinedTextField(updRepo, { updRepo = it; Updater.setRepo(ctx, it) }, Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true,
                label = { Text(tr("Repo phát hành (owner/repo)"), color = Muted, fontSize = 12.sp) },
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Primary, unfocusedBorderColor = Line, cursorColor = Primary))
            Button({
                if (checking) return@Button
                checking = true; checkMsg = tr("Đang kiểm tra bản mới…"); checkOk = true
                scope.launch {
                    when (val res = Updater.check(ctx, force = true)) {
                        is Updater.CheckResult.UpdateAvailable -> { checkMsg = ""; onUpdateFound(res.info) }
                        is Updater.CheckResult.UpToDate -> { checkOk = true; checkMsg = trf("✓ Đang dùng bản mới nhất (v{0})", res.current) }
                        is Updater.CheckResult.Error -> { checkOk = false; checkMsg = res.message }
                        null -> { checkMsg = "" }
                    }
                    checking = false
                }
            }, enabled = !checking, modifier = Modifier.padding(top = 10.dp).fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Primary, contentColor = OnPrimary)) {
                Text(if (checking) tr("Đang kiểm tra…") else tr("⟳ Kiểm tra cập nhật"))
            }
            if (checkMsg.isNotEmpty()) Text(checkMsg, color = if (checkOk) Primary else Warn, fontSize = 12.5.sp, modifier = Modifier.padding(top = 6.dp))
        }
        Spacer(Modifier.height(LocalNavPad.current))
    }
}

@Composable
private fun UpdateDialog(info: ReleaseInfo, onDismiss: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var got by remember { mutableStateOf(0L) }
    var total by remember { mutableStateOf(info.apkSize) }
    var apkFile by remember { mutableStateOf<java.io.File?>(null) }
    var err by remember { mutableStateOf("") }
    fun mb(b: Long) = "%.1f MB".format(b / (1024.0 * 1024.0))
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = Solid,
        title = { Text(trf("Có bản mới v{0}", info.version), color = TextC, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(trf("Hiện tại: v{0} → Mới: v{1}", Updater.currentVersion(ctx), info.version), color = Primary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                if (info.apkSize > 0) Text(trf("Dung lượng APK: {0}", mb(info.apkSize)), color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
                if (info.notes.isNotBlank()) Text(info.notes.take(1500), color = TextC, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
                if (busy) {
                    val p = if (total > 0) (got.toFloat() / total).coerceIn(0f, 1f) else 0f
                    Spacer(Modifier.height(12.dp))
                    if (total > 0) LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth(), color = Primary, trackColor = Surface2)
                    else LinearProgressIndicator(Modifier.fillMaxWidth(), color = Primary, trackColor = Surface2)
                    Text(if (total > 0) "${(p * 100).toInt()}% · ${mb(got)} / ${mb(total)}" else mb(got), color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                }
                if (err.isNotEmpty()) Text(err, color = Warn, fontSize = 12.5.sp, modifier = Modifier.padding(top = 8.dp))
            }
        },
        confirmButton = {
            if (info.apkUrl.isNotEmpty()) {
                Button({
                    val ready = apkFile
                    if (ready != null && ready.exists()) { Updater.install(ctx, ready); return@Button }
                    busy = true; err = ""; got = 0L; total = info.apkSize
                    scope.launch {
                        runCatching { Updater.download(ctx, info.apkUrl) { g, t -> got = g; if (t > 0) total = t } }
                            .onSuccess { f -> apkFile = f; busy = false; Updater.install(ctx, f) }
                            .onFailure { e -> busy = false; err = e.message ?: tr("Tải bản cập nhật thất bại") }
                    }
                }, enabled = !busy, colors = ButtonDefaults.buttonColors(containerColor = Primary, contentColor = OnPrimary)) {
                    Text(if (apkFile != null) tr("Mở trình cài đặt") else tr("Tải & cài ngay"))
                }
            } else {
                Button({ ctx.openUrl(info.htmlUrl); onDismiss() }, colors = ButtonDefaults.buttonColors(containerColor = Primary, contentColor = OnPrimary)) {
                    Text(tr("Mở GitHub ↗"))
                }
            }
        },
        dismissButton = {
            Row {
                TextButton({ ctx.openUrl(info.htmlUrl) }) { Text("GitHub ↗", color = Accent) }
                TextButton({ if (!busy) onDismiss() }, enabled = !busy) { Text(tr("Để sau"), color = Muted) }
            }
        }
    )
}

private val RISK_LABELS = mapOf(
    "pipe_shell" to "Tải script từ mạng rồi chạy thẳng (curl | sh)",
    "rm_rf" to "Có lệnh xoá đệ quy thư mục gốc / home (rm -rf)",
    "sudo" to "Dùng quyền quản trị (sudo)",
    "obfuscation" to "Mã bị làm rối (base64 + eval/exec)",
    "reverse_shell" to "Dấu hiệu reverse shell (/dev/tcp, nc -e)",
    "secrets" to "Đụng tới khoá bí mật (~/.ssh, ~/.aws, .netrc…)",
)

/** Kết quả quét tĩnh lúc tạo chỉ mục: số file, số script và các mẫu lệnh cần chú ý. */
@Composable
private fun SecurityBox(s: Skill) {
    if (s.files == 0 && s.risks.isEmpty()) return
    Section(tr("Kiểm tra an toàn"))
    val warn = s.risks.isNotEmpty()
    Column(Modifier.fillMaxWidth().glass(if (warn) Warn else null).padding(14.dp)) {
        Text(if (warn) tr("⚠ Có lệnh cần xem kỹ trước khi cài") else tr("🛡 Không thấy mẫu lệnh nguy hiểm"),
            color = if (warn) Warn else Primary, fontWeight = FontWeight.SemiBold)
        Text(trf("{0} file · {1} script", s.files, s.scripts), color = Muted, fontSize = 12.5.sp, modifier = Modifier.padding(top = 2.dp))
        s.risks.forEach { r -> Row(Modifier.padding(top = 6.dp)) { Text("•  ", color = Warn); Text(tr(RISK_LABELS[r] ?: r), color = TextC, fontSize = 13.5.sp) } }
        Text(tr("Quét tự động theo mẫu lệnh, không thay được việc tự đọc mã. Lệnh trong tài liệu hướng dẫn cũng được tính."),
            color = Muted, fontSize = 11.5.sp, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun InstalledView(all: List<Skill>, cls: Classifier, favs: Set<String>, query: String, onOpen: (Skill) -> Unit, onFav: (Skill) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val byId = remember(all) { all.groupBy { it.skillId } }
    val names = (Installed.global.keys.map { it to true } + Installed.project.keys.map { it to false })
        .filter { query.isBlank() || it.first.contains(query.trim(), true) }.sortedBy { it.first }
    val outdated = names.count { (n, _) -> byId[n]?.firstOrNull()?.let { Installed.outdated(it) } == true }
    LazyColumn(contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp + LocalNavPad.current)) {
        item {
            Column(Modifier.fillMaxWidth().glass(Primary).padding(14.dp)) {
                Text(if (Installed.syncedAt == 0L) tr("Chưa đồng bộ với AntiGem") else trf("Đồng bộ lần cuối: {0}",
                    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(Installed.syncedAt * 1000))),
                    color = TextC, fontWeight = FontWeight.SemiBold)
                Text(trf("{0} skill đã cài · {1} có bản mới", names.size, outdated), color = Muted, fontSize = 12.5.sp)
                Text(tr("SkillHub nhờ agent AntiGem liệt kê skill trong ~/.gemini/config/skills và ~/projects/.agent/skills, rồi mở lại SkillHub bằng link skillhub://."),
                    color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ Antigem.send(ctx, Antigem.syncPrompt()) }, colors = ButtonDefaults.buttonColors(containerColor = Primary, contentColor = OnPrimary)) {
                        Text(tr("⟳ Đồng bộ với AntiGem"))
                    }
                    OutlinedButton({ ctx.copy(Antigem.syncCmd) }, border = BorderStroke(1.dp, Line)) { Text(tr("Chép lệnh"), color = TextC) }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        if (names.isEmpty()) item { Empty(tr("Chưa có skill nào. Bấm “Đồng bộ với AntiGem” để lấy danh sách.")) }
        items(names, key = { "i:" + it.first + it.second }) { (n, g) ->
            val sk = byId[n]?.maxByOrNull { it.stars }
            if (sk != null) SkillCard(sk, cls, sk.id in favs, { onOpen(sk) }, { onFav(sk) })
            else Row(Modifier.padding(bottom = 10.dp).fillMaxWidth().glass().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(n, fontWeight = FontWeight.SemiBold, color = TextC)
                    Text(trf("{0} · cài ngày {1}", if (g) tr("🌐 Toàn cục") else tr("📁 Dự án"), viDate(Installed.date(n))) + " · " + tr("không có trong chỉ mục"),
                        color = Muted, fontSize = 12.sp)
                }
                TextButton({ Antigem.send(ctx, Antigem.uninstallPrompt(n, g)) }) { Text(tr("Gỡ"), color = Warn) }
            }
        }
    }
}

/** Khối tóm tắt bằng AI miễn phí (Pollinations.ai). */
@Composable
private fun AiBox(key: String, ready: Boolean, onRun: suspend (Boolean) -> String) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val lang = Ai.lang()
    var text by remember(key, lang) { mutableStateOf(Ai.cached(key)) }
    var busy by remember(key) { mutableStateOf(false) }
    var err by remember(key) { mutableStateOf("") }
    val auto = remember { ctx.getSharedPreferences("hub", Context.MODE_PRIVATE).getBoolean("aiAuto", false) }
    fun go(force: Boolean) {
        if (busy) return
        busy = true; err = ""
        scope.launch {
            runCatching { onRun(force) }.onSuccess { text = it }.onFailure { err = it.message ?: tr("Lỗi") }
            busy = false
        }
    }
    LaunchedEffect(key, ready, lang) { if (auto && ready && text == null) go(false) }
    Column(Modifier.padding(top = 14.dp).fillMaxWidth().glass(Accent.copy(alpha = .7f)).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("✨", fontSize = 18.sp); Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(tr("Tóm tắt bằng AI"), fontWeight = FontWeight.SemiBold, color = TextC)
                Text(trf("Miễn phí · Pollinations.ai · {0}", lang), color = Muted, fontSize = 11.5.sp)
            }
            if (text != null && !busy) {
                Text(tr("Chép"), color = Accent, fontSize = 13.sp, modifier = Modifier.clickable { ctx.copy(text!!) }.padding(6.dp))
                Text(tr("↻ Tạo lại"), color = Accent, fontSize = 13.sp, modifier = Modifier.clickable { go(true) }.padding(6.dp))
            }
        }
        when {
            busy -> {
                LinearProgressIndicator(Modifier.padding(top = 12.dp).fillMaxWidth(), color = Accent, trackColor = Surface2)
                Text(Ai.waitStatus.ifEmpty { tr("AI đang đọc và tóm tắt…") }, color = Muted, fontSize = 12.5.sp, modifier = Modifier.padding(top = 6.dp))
            }
            text != null -> {
                Spacer(Modifier.height(8.dp)); Markdown(text!!)
                Text(tr("AI có thể sai, hãy đối chiếu với SKILL.md gốc."), color = Muted, fontSize = 11.5.sp, modifier = Modifier.padding(top = 8.dp))
            }
            else -> {
                if (err.isNotEmpty()) Text(err, color = Warn, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                Button({ go(false) }, enabled = ready, modifier = Modifier.padding(top = 10.dp).fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF0B1220))) {
                    Text(if (ready) tr("✨ Tóm tắt ngay") else tr("Đang tải SKILL.md…"), fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun GithubTokenBox(repo: Repo) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { ctx.getSharedPreferences("hub", Context.MODE_PRIVATE) }
    var tok by remember { mutableStateOf(prefs.getString("ghToken", "")!!) }
    var show by remember { mutableStateOf(false) }
    var limit by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { limit = runCatching { repo.rateLimit().let { trf("Còn {0} lượt API · {1} lượt tìm kiếm", it.first, it.second) } }.getOrDefault("") }
    Section(tr("GitHub token (tuỳ chọn)"))
    Column(Modifier.fillMaxWidth().glass().padding(14.dp)) {
        Text(tr("Không có token: 60 lượt/giờ. Có token: 5.000 lượt/giờ. Chỉ cần token chỉ-đọc (public repo), không cấp quyền gì thêm."),
            color = Muted, fontSize = 12.5.sp)
        OutlinedTextField(tok, { tok = it.trim() }, Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true,
            placeholder = { Text("github_pat_…", color = Muted) },
            visualTransformation = if (show) androidx.compose.ui.text.input.VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation(),
            trailingIcon = { Text(if (show) "🙈" else "👁", modifier = Modifier.clickable { show = !show }.padding(12.dp)) },
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Primary, unfocusedBorderColor = Line, cursorColor = Primary))
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button({
                prefs.edit().putString("ghToken", tok).apply()
                scope.launch {
                    limit = runCatching { repo.rateLimit().let { trf("Còn {0} lượt API · {1} lượt tìm kiếm", it.first, it.second) } }
                        .getOrElse { it.message ?: tr("Lỗi") }
                }
            }, colors = ButtonDefaults.buttonColors(containerColor = Primary, contentColor = OnPrimary)) { Text(tr("Lưu & kiểm tra")) }
            TextButton({ ctx.openUrl("https://github.com/settings/personal-access-tokens/new") }) { Text(tr("Tạo token ↗"), color = Accent) }
            if (tok.isNotEmpty()) TextButton({ tok = ""; prefs.edit().remove("ghToken").apply(); limit = "" }) { Text(tr("Xoá"), color = Warn) }
        }
        if (limit.isNotEmpty()) Text(limit, color = TextC, fontSize = 12.5.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun AiSettings() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("hub", Context.MODE_PRIVATE) }
    var auto by remember { mutableStateOf(prefs.getBoolean("aiAuto", false)) }
    var n by remember { mutableIntStateOf(Ai.cacheSize()) }
    Section(tr("AI tóm tắt"))
    Column(Modifier.fillMaxWidth().glass().padding(14.dp)) {
        Text(tr("Dùng AI miễn phí của Pollinations.ai, không cần tài khoản hay key. Nội dung skill/repo được gửi lên máy chủ AI để tóm tắt."),
            color = Muted, fontSize = 12.5.sp)
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr("Tự tóm tắt khi mở skill/repo"), color = TextC, fontSize = 14.sp)
                Text(trf("Ngôn ngữ tóm tắt: {0}", Ai.lang()), color = Muted, fontSize = 12.sp)
            }
            Switch(auto, { auto = it; prefs.edit().putBoolean("aiAuto", it).apply() },
                colors = SwitchDefaults.colors(checkedTrackColor = Primary, checkedThumbColor = OnPrimary))
        }
        var autoPick by remember { mutableStateOf(prefs.getBoolean("aiAutoPick", true)) }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr("Tự hỏi AI khi gõ câu tìm kiếm"), color = TextC, fontSize = 14.sp)
                Text(tr("Gõ từ 4 từ trở lên rồi dừng tay, AI tự chọn skill phù hợp"), color = Muted, fontSize = 12.sp)
            }
            Switch(autoPick, { autoPick = it; prefs.edit().putBoolean("aiAutoPick", it).apply() },
                colors = SwitchDefaults.colors(checkedTrackColor = Primary, checkedThumbColor = OnPrimary))
        }
        var key by remember { mutableStateOf(Ai.apiKey) }
        Text(tr("Bản miễn phí ẩn danh: 1 câu trả lời mỗi 45 giây. Có Pollinations API key (đăng ký miễn phí) thì không bị giới hạn."),
            color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
        OutlinedTextField(key, { key = it.trim() }, Modifier.fillMaxWidth().padding(top = 6.dp), singleLine = true,
            placeholder = { Text(tr("Pollinations API key (tuỳ chọn)"), color = Muted) },
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Primary, unfocusedBorderColor = Line, cursorColor = Primary))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton({ Ai.apiKey = key; prefs.edit().putString("polliKey", key).apply(); Toast.makeText(ctx, tr("Đã lưu"), Toast.LENGTH_SHORT).show() }) {
                Text(tr("Lưu key"), color = Primary)
            }
            TextButton({ ctx.openUrl("https://enter.pollinations.ai/") }) { Text(tr("Lấy key ↗"), color = Accent) }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(trf("Đã lưu {0} bản tóm tắt", n), color = TextC, fontSize = 14.sp, modifier = Modifier.weight(1f))
            TextButton({ Ai.clear(); n = 0 }) { Text(tr("Xoá"), color = Warn) }
        }
    }
}

@Composable
private fun LanguageSettings() {
    val scope = rememberCoroutineScope()
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(tick, I18n.status) { models = MT.downloaded() }
    Section(tr("Ngôn ngữ"))
    Column(Modifier.fillMaxWidth().glass().padding(14.dp)) {
        Text(tr("Ngôn ngữ giao diện"), color = Muted, fontSize = 13.sp)
        Row(Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LANGS.forEach { l -> Chip(l.name, I18n.ui == l.code) { I18n.changeUi(l.code) } }
        }
        Text(tr("Dịch nội dung skill sang"), color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 14.dp))
        Row(Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip(tr("Tắt (giữ bản gốc)"), I18n.content == "off") { I18n.content = "off"; I18n.save() }
            LANGS.filter { it.code != com.google.mlkit.nl.translate.TranslateLanguage.ENGLISH }.forEach { l ->
                Chip(l.name, I18n.content == l.code) { I18n.content = l.code; I18n.save() }
            }
        }
        Text(tr("Dịch offline bằng Google ML Kit. Mỗi ngôn ngữ cần tải model ~30 MB một lần."), color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(tr("Chỉ tải model qua Wi‑Fi"), color = TextC, fontSize = 14.sp, modifier = Modifier.weight(1f))
            Switch(I18n.wifiOnly, { I18n.wifiOnly = it; I18n.save() }, colors = SwitchDefaults.colors(checkedTrackColor = Primary, checkedThumbColor = OnPrimary))
        }
        Text(tr("Model đã tải"), color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
        if (models.isEmpty()) Text(tr("Chưa có model nào"), color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        models.forEach { m ->
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(langName(m), color = TextC, fontSize = 14.sp, modifier = Modifier.weight(1f))
                if (m != com.google.mlkit.nl.translate.TranslateLanguage.ENGLISH)
                    TextButton({ scope.launch { runCatching { MT.delete(m) }; tick++ } }) { Text(tr("Xoá"), color = Warn) }
            }
        }
    }
}

@Composable
private fun Appearance() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val p = UiTheme.prefs
    fun set(n: UiPrefs) { UiTheme.prefs = n; UiPrefs.save(ctx, n) }
    Section(tr("Giao diện"))
    Column(Modifier.fillMaxWidth().glass().padding(14.dp)) {
        Text(tr("Chế độ"), color = Muted, fontSize = 13.sp)
        Row(Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MODE_NAMES.forEachIndexed { i, n -> Chip(tr(n), p.mode == i) { set(p.copy(mode = i)) } }
        }
        Text(tr("Màu nhấn"), color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 14.dp))
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            ACCENTS.forEachIndexed { i, (n, c) ->
                val col = Color(if (p.light) c.second else c.first)
                Box(Modifier.size(34.dp).clip(androidx.compose.foundation.shape.CircleShape).background(col)
                    .border(if (p.accent == i) 3.dp else 0.dp, TextC, androidx.compose.foundation.shape.CircleShape)
                    .clickable { set(p.copy(accent = i)) }, contentAlignment = Alignment.Center) {
                    if (p.accent == i) Text("✓", color = if (col.luminance() > .45f) Color.Black else Color.White, fontWeight = FontWeight.Bold)
                }
            }
        }
        if (p.glass) {
            Text(tr("Hình nền"), color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 14.dp))
            Row(Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WALLPAPERS.forEachIndexed { i, (n, cols) ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { set(p.copy(wallpaper = i)) }) {
                        Box(Modifier.size(54.dp, 72.dp).clip(RoundedCornerShape(12.dp)).background(androidx.compose.ui.graphics.Brush.linearGradient(cols))
                            .border(if (p.wallpaper == i) 2.dp else 1.dp, if (p.wallpaper == i) Primary else Line, RoundedCornerShape(12.dp)))
                        Text(tr(n), fontSize = 11.sp, color = if (p.wallpaper == i) Primary else Muted, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
            Text(tr("Kiểu kính"), color = Muted, fontSize = 13.sp, modifier = Modifier.padding(top = 14.dp))
            Row(Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                GLASS_PRESETS.forEach { g ->
                    Chip(tr(g.name), p.blur == g.blur && p.alpha == g.alpha) { set(p.copy(blur = g.blur, alpha = g.alpha, edge = g.edge, radius = g.radius)) }
                }
            }
            SliderRow(tr("Độ mờ kính"), "${p.blur.toInt()} dp", p.blur, 0f..48f) { set(p.copy(blur = it)) }
            SliderRow(tr("Độ đục"), "${(p.alpha * 100).toInt()}%", p.alpha, 0f..0.4f) { set(p.copy(alpha = it)) }
            SliderRow(tr("Viền sáng"), "${(p.edge * 100).toInt()}%", p.edge, 0f..1f) { set(p.copy(edge = it)) }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("Nền chuyển động"), color = TextC, fontSize = 14.sp)
                    Text(tr("Đẹp hơn nhưng tốn pin hơn"), color = Muted, fontSize = 12.sp)
                }
                Switch(p.animate, { set(p.copy(animate = it)) }, colors = SwitchDefaults.colors(checkedTrackColor = Primary, checkedThumbColor = OnPrimary))
            }
            if (android.os.Build.VERSION.SDK_INT < 31) Text(tr("Máy Android 11 trở xuống không hỗ trợ làm mờ thật, kính sẽ hiện dạng trong mờ."),
                color = Warn, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }
        SliderRow(tr("Bo góc"), "${p.radius.toInt()} dp", p.radius, 4f..30f) { set(p.copy(radius = it)) }
        SliderRow(tr("Cỡ chữ"), "${(p.fontScale * 100).toInt()}%", p.fontScale, 0.85f..1.3f) { set(p.copy(fontScale = it)) }
        TextButton({ set(UiPrefs()) }, Modifier.align(Alignment.End)) { Text(tr("Khôi phục mặc định"), color = Accent) }
    }
}

/** Khối “Cài vào AntiGem”: chọn phạm vi, gửi yêu cầu cho agent AntiGem hoặc chép lệnh. */
@Composable
private fun AntigemBox(prompt: (Boolean) -> String, cmd: (Boolean) -> String, title: String, skill: Skill? = null) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("hub", Context.MODE_PRIVATE) }
    var global by remember { mutableStateOf(prefs.getBoolean("agGlobal", true)) }
    val has = remember { Antigem.installed(ctx) }
    Section(title)
    Column(Modifier.fillMaxWidth().glass(Primary).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(Primary), contentAlignment = Alignment.Center) {
                Text("A", color = OnPrimary, fontWeight = FontWeight.ExtraBold)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("AntiGem", fontWeight = FontWeight.SemiBold, color = TextC)
                Text(if (has) tr("Đã có trên máy · agent sẽ chạy lệnh cài giúp bạn") else tr("Chưa thấy AntiGem, vẫn chép lệnh được"), color = Muted, fontSize = 12.sp)
            }
        }
        val inst = skill?.let { Installed.scope(it.skillId) }
        if (skill != null && inst != null) {
            val old = Installed.outdated(skill)
            Row(Modifier.padding(top = 10.dp).fillMaxWidth().glass(if (old) Warn else Primary, 10.dp).padding(10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (old) tr("↑ Có bản mới trên GitHub") else tr("✓ Đã cài trong AntiGem"), color = if (old) Warn else Primary, fontWeight = FontWeight.SemiBold)
                    Text(trf("{0} · cài ngày {1}", if (inst) tr("🌐 Toàn cục") else tr("📁 Dự án"), viDate(Installed.date(skill.skillId))),
                        color = Muted, fontSize = 12.sp)
                }
                TextButton({ Antigem.send(ctx, Antigem.uninstallPrompt(skill.skillId, inst)) }) { Text(tr("Gỡ"), color = Warn) }
            }
        }
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip(tr("🌐 Toàn cục"), global) { global = true; prefs.edit().putBoolean("agGlobal", true).apply() }
            Chip(tr("📁 Dự án"), !global) { global = false; prefs.edit().putBoolean("agGlobal", false).apply() }
        }
        Text(trf("Thư mục: {0}", Antigem.dir(global)), color = Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(top = 6.dp))
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ Antigem.send(ctx, prompt(global)) }, colors = ButtonDefaults.buttonColors(containerColor = Primary, contentColor = OnPrimary),
                modifier = Modifier.weight(1f)) { Text(tr("⇪ Gửi AntiGem cài"), fontWeight = FontWeight.SemiBold) }
            OutlinedButton({ ctx.copy(cmd(global)) }, border = BorderStroke(1.dp, Line)) { Text(tr("Chép lệnh"), color = TextC) }
        }
        CodeBox(cmd(global))
    }
}

@Composable
private fun SliderRow(label: String, value: String, v: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text(label, color = TextC, fontSize = 14.sp, modifier = Modifier.weight(1f)); Text(value, color = Muted, fontSize = 13.sp)
    }
    Slider(v, onChange, valueRange = range, colors = SliderDefaults.colors(thumbColor = Primary, activeTrackColor = Primary, inactiveTrackColor = Line))
}

/** Không có (hoặc chưa đủ) trong thư viện: mở tìm kiếm Google / GitHub / skills.sh. */
@Composable
private fun WebFallback(q: String, repo: Boolean, empty: Boolean) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val enc = java.net.URLEncoder.encode(q.trim(), "UTF-8")
    val google = "https://www.google.com/search?q=" + java.net.URLEncoder.encode(
        if (repo) "${q.trim()} agent skills github repo" else "\"${q.trim()}\" agent skill SKILL.md", "UTF-8")
    val github = if (repo) "https://github.com/search?type=repositories&s=stars&q=$enc+skills"
        else "https://github.com/search?type=code&q=$enc+path%3ASKILL.md"
    Column(Modifier.padding(top = 10.dp).fillMaxWidth().glass(if (empty) Primary else null).padding(14.dp)) {
        Text(if (empty) trf("Không có “{0}” trong thư viện", q.trim()) else tr("Chưa thấy thứ bạn cần?"), fontWeight = FontWeight.SemiBold, color = TextC)
        Text(if (empty) tr("Thử tìm trên web, nếu thấy repo phù hợp hãy thêm vào chỉ mục.") else tr("Tìm thêm ngoài thư viện:"), color = Muted, fontSize = 13.sp,
            modifier = Modifier.padding(top = 2.dp, bottom = 10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ ctx.openUrl(google) }, colors = ButtonDefaults.buttonColors(containerColor = Primary, contentColor = OnPrimary),
                contentPadding = PaddingValues(horizontal = 14.dp)) { Text(tr("G  Tìm trên Google"), fontWeight = FontWeight.SemiBold) }
            OutlinedButton({ ctx.openUrl(github) }, border = BorderStroke(1.dp, Line), contentPadding = PaddingValues(horizontal = 12.dp)) { Text("GitHub", color = TextC) }
            if (!repo) OutlinedButton({ ctx.openUrl("https://skills.sh/?q=$enc") }, border = BorderStroke(1.dp, Line), contentPadding = PaddingValues(horizontal = 12.dp)) { Text("skills.sh", color = TextC) }
        }
    }
}
