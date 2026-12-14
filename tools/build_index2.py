#!/usr/bin/env python3
"""
SkillHub indexer v2: tìm repo chia sẻ Agent Skills, quét bằng git (không tốn hạn mức API),
quét rủi ro script, lấy ngày phát hành, gộp skill trùng, phân loại -> skills.json.

  python3 tools/build_index2.py app/src/main/assets/skills.json web/skills.json
Biến môi trường: GITHUB_TOKEN (tuỳ chọn), MAX_REPOS (mặc định 120), MIN_STARS (mặc định 300).
"""
import concurrent.futures as cf
import json, os, re, shutil, subprocess, sys, time, urllib.parse, urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
TMP = os.path.join(os.environ.get("TMPDIR", "/tmp"), "skillhub_idx")
MAX_REPOS = int(os.environ.get("MAX_REPOS", "320"))
MIN_STARS = int(os.environ.get("MIN_STARS", "100"))
TOPICS = [
    "agent-skills", "claude-skills", "agent-skill", "claude-code-skills",
    "codex-skills", "gemini-skills", "cursor-skills", "skills-sh", "mcp-skills",
]
AWESOME_LISTS = [
    "VoltAgent/awesome-agent-skills",
    "travisvn/awesome-claude-skills",
    "ComposioHQ/awesome-claude-skills",
    "BehiSecc/awesome-claude-skills",
]
SKILLSSH_KWS = [
    "skill", "design", "react", "code", "agent", "test", "ai", "api", "data",
    "git", "doc", "web", "app", "cloud", "dev", "security", "mobile", "python",
    "pdf", "ui", "sql", "next", "video", "write",
]

CURATED = {
    "anthropics/skills": "Anthropic", "openai/skills": "OpenAI", "vercel-labs/agent-skills": "Vercel",
    "vercel-labs/skills": "Vercel", "obra/superpowers": "Cộng đồng", "huggingface/skills": "Hugging Face",
    "google-gemini/gemini-skills": "Google", "cloudflare/skills": "Cloudflare", "supabase/agent-skills": "Supabase",
    "expo/skills": "Expo", "K-Dense-AI/scientific-agent-skills": "Cộng đồng", "ComposioHQ/awesome-claude-skills": "Cộng đồng",
    "trailofbits/skills": "Trail of Bits", "getsentry/skills": "Sentry",
}
ORG_VENDOR = {"anthropics": "Anthropic", "openai": "OpenAI", "vercel-labs": "Vercel", "vercel": "Vercel", "huggingface": "Hugging Face",
              "google-gemini": "Google", "google": "Google", "googleworkspace": "Google", "firebase": "Google", "cloudflare": "Cloudflare",
              "supabase": "Supabase", "expo": "Expo", "trailofbits": "Trail of Bits", "getsentry": "Sentry", "microsoft": "Microsoft",
              "github": "GitHub", "stripe": "Stripe", "netlify": "Netlify", "mongodb": "MongoDB", "datadog": "Datadog",
              "aws": "AWS", "awslabs": "AWS", "prisma": "Prisma", "remotion-dev": "Remotion", "obsidianmd": "Obsidian",
              "alibaba": "Alibaba", "larksuite": "Lark", "heygen-com": "HeyGen", "langchain-ai": "LangChain", "shopify": "Shopify",
              "docker": "Docker", "posthog": "PostHog", "resend": "Resend", "upstash": "Upstash", "clerk": "Clerk"}

HDR = {"User-Agent": "SkillHub-indexer", "Accept": "application/vnd.github+json"}
if os.environ.get("GITHUB_TOKEN"):
    HDR["Authorization"] = "Bearer " + os.environ["GITHUB_TOKEN"]

RISKS = {
    "pipe_shell": re.compile(r"(curl|wget)[^\n|]{0,200}\|\s*(sudo\s+)?(ba|z)?sh\b"),
    "rm_rf": re.compile(r"rm\s+-[a-zA-Z]*(rf|fr)[a-zA-Z]*\s+(/|~|\$HOME|\*)(\s|$|/\s)"),
    "sudo": re.compile(r"(^|[\s;&|`(])sudo\s+\S"),
    "obfuscation": re.compile(r"base64\s+(-d|--decode)\s*\|\s*(ba)?sh|eval\s*\(\s*(atob|base64|Buffer\.from)|exec\s*\(\s*(base64|compile\()"),
    "reverse_shell": re.compile(r"/dev/tcp/|\bnc\s+(-\w+\s+)*-e\s|bash\s+-i\s+>&"),
    "secrets": re.compile(r"\.ssh/id_(rsa|ed25519)|\.aws/credentials|\.netrc\b|security\s+find-generic-password"),
}
SCRIPT_EXT = (".sh", ".bash", ".zsh", ".py", ".js", ".mjs", ".cjs", ".ts", ".ps1", ".rb", ".pl", ".go")


def log(*a):
    print(*a, file=sys.stderr, flush=True)


def get_json(url):
    for i in range(4):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers=HDR), timeout=40) as r:
                return json.loads(r.read().decode())
        except urllib.error.HTTPError as e:
            if e.code in (403, 429):
                log("  rate limited, chờ 65s…"); time.sleep(65); continue
            raise
    raise RuntimeError("rate limit: " + url)


def discover_topics():
    found = {}
    for t in TOPICS:
        try:
            d = get_json(f"https://api.github.com/search/repositories?q=topic:{t}&sort=stars&per_page=100")
        except Exception as e:
            log("!! discover", t, e); continue
        for i in d.get("items", []):
            if i.get("fork") or i.get("archived"):
                continue
            if i["stargazers_count"] >= MIN_STARS:
                found[i["full_name"]] = max(found.get(i["full_name"], 0), i["stargazers_count"])
        time.sleep(6.5)
    ranked = [r for r, _ in sorted(found.items(), key=lambda x: -x[1])]
    log(f"Topics ({len(TOPICS)}): {len(ranked)} repo >= {MIN_STARS} sao")
    return ranked


def discover_skillssh():
    """Lấy top repo theo tổng lượt cài trên skills.sh (dù ít sao) + map installs cho từng skill."""
    repos = {}
    installs = {}
    for k in SKILLSSH_KWS:
        try:
            req = urllib.request.Request(f"https://skills.sh/api/search?q={urllib.parse.quote(k)}&limit=100",
                                         headers={"User-Agent": "SkillHub-indexer"})
            with urllib.request.urlopen(req, timeout=20) as r:
                d = json.loads(r.read().decode())
        except Exception as e:
            log("!! skills.sh", k, e); continue
        for s in d.get("skills", []):
            src = s.get("source", "")
            ins = int(s.get("installs") or 0)
            sid = s.get("id", "")
            if sid and ins > installs.get(sid.lower(), 0):
                installs[sid.lower()] = ins
            if src.count("/") == 1 and "." not in src.split("/")[0]:
                repos[src] = repos.get(src, 0) + ins
    ranked = [r for r, _ in sorted(repos.items(), key=lambda x: -x[1])]
    log(f"skills.sh: {len(ranked)} repo, {len(installs)} skill có lượt cài")
    return ranked, installs


def discover_awesome():
    """Đọc các repo awesome-list để lấy thêm link repo GitHub chứa skill."""
    bad_owner = {"topics", "orgs", "marketplace", "sponsors", "features", "settings", "apps", "users", "explore", "collections", "about", "pricing", "login", "signup", "site", "enterprise"}
    found = []
    seen = set()
    for ar in AWESOME_LISTS:
        try:
            req = urllib.request.Request(f"https://raw.githubusercontent.com/{ar}/HEAD/README.md",
                                         headers={"User-Agent": "SkillHub-indexer"})
            with urllib.request.urlopen(req, timeout=20) as r:
                txt = r.read().decode("utf-8", "replace")
        except Exception as e:
            log("!! awesome", ar, e); continue
        for m in re.finditer(r"https://github\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)", txt):
            owner, repo = m.group(1), m.group(2).rstrip(".")
            if repo.endswith(".git"):
                repo = repo[:-4]
            if owner.lower() in bad_owner or repo.lower() in ("issues", "pulls", "wiki", "releases", "discussions", "actions"):
                continue
            full = f"{owner}/{repo}"
            fl = full.lower()
            if fl not in seen and fl != ar.lower():
                seen.add(fl); found.append(full)
    # Ưu tiên các repo có tên liên quan skill/agent/claude/codex/gemini/cursor/mcp
    hint = re.compile(r"skill|agent|claude|codex|gemini|cursor|copilot|mcp|superpower|prompt", re.I)
    found.sort(key=lambda r: (0 if hint.search(r) else 1, r.lower()))
    log(f"Awesome lists: {len(found)} repo")
    return found


def parse_front(md):
    m = re.match(r"^\ufeff?---\s*\n(.*?)\n---", md, re.S)
    out = {}
    if not m:
        return out
    lines = m.group(1).split("\n")
    i = 0
    while i < len(lines):
        mm = re.match(r"^([A-Za-z_-]+):\s*(.*)$", lines[i])
        if mm:
            k, v = mm.group(1), mm.group(2).strip()
            if v in (">", "|", ">-", "|-", ""):
                buf = []; i += 1
                while i < len(lines) and (lines[i].startswith(" ") or lines[i] == ""):
                    buf.append(lines[i].strip()); i += 1
                out[k] = " ".join(b for b in buf if b)
                continue
            out[k] = v.strip("\"'")
        i += 1
    return out


def git(*args, timeout=240, cwd=None):
    return subprocess.run(["git", *args], cwd=cwd, capture_output=True, text=True, timeout=timeout,
                          env={**os.environ, "GIT_TERMINAL_PROMPT": "0"})


CACHE = os.path.join(HERE, "out", "cache")


def scan_repo(full, vendor):
    """Thử lại tối đa 3 lần khi lỗi mạng; lưu kết quả từng repo để chạy lại được khi bị ngắt giữa chừng."""
    cf_ = os.path.join(CACHE, full.replace("/", "__") + ".json")
    if os.path.exists(cf_) and time.time() - os.path.getmtime(cf_) < 3 * 86400:
        sk = json.load(open(cf_, encoding="utf-8"))
        for x in sk:
            x["vendor"] = vendor
        return full, sk, "cache"
    for attempt in range(3):
        res = _scan_repo(full, vendor)
        if res[2] != "ERR":
            os.makedirs(CACHE, exist_ok=True)
            with open(cf_, "w", encoding="utf-8") as fh:
                json.dump(res[1], fh, ensure_ascii=False)
            return res
        time.sleep(15 * (attempt + 1))
    return full, [], ""


def _scan_repo(full, vendor):
    d = os.path.join(TMP, full.replace("/", "__"))
    shutil.rmtree(d, ignore_errors=True)
    try:
        r = git("clone", "-q", "--depth", "1", "--filter=blob:limit=300k", f"https://github.com/{full}.git", d, timeout=300)
        if r.returncode != 0:
            err = r.stderr.strip()
            log("!! clone", full, err[:120])
            transient = any(k in err for k in ("Could not resolve", "timed out", "Connection", "early EOF", "RPC failed", "SSL"))
            return full, [], "ERR" if transient else ""
        branch = git("rev-parse", "--abbrev-ref", "HEAD", cwd=d).stdout.strip() or "HEAD"
        paths = git("ls-files", cwd=d).stdout.splitlines()
        skill_md = [p for p in paths if p.endswith("SKILL.md") and not re.search(r"(^|/)(templates?|examples?/template)/", p.lower())
                    and not p.startswith(".") and "/node_modules/" not in p][:400]
        out = []
        for p in skill_md:
            fp = os.path.join(d, p)
            try:
                md = open(fp, encoding="utf-8", errors="replace").read()
            except OSError:
                continue
            fm = parse_front(md)
            if not fm.get("name") and not fm.get("description"):
                continue  # không phải skill chuẩn
            folder = p.rsplit("/", 1)[0] if "/" in p else ""
            sid = folder.rsplit("/", 1)[-1] if folder else full.split("/")[1]
            files = [f for f in paths if (f.startswith(folder + "/") if folder else "/" not in f or f.startswith("scripts/"))]
            scripts = [f for f in files if f.lower().endswith(SCRIPT_EXT)]
            risks = set()
            for f in files[:200]:
                lf = f.lower()
                if not (lf.endswith(SCRIPT_EXT) or lf.endswith(".md")):
                    continue
                try:
                    txt = open(os.path.join(d, f), encoding="utf-8", errors="ignore").read(300_000)
                except OSError:
                    continue
                for k, rx in RISKS.items():
                    if rx.search(txt):
                        risks.add(k)
            out.append({
                "id": f"{full}/{sid}", "name": fm.get("name") or sid, "skillId": sid,
                "description": (fm.get("description") or "")[:600], "source": full, "vendor": vendor,
                "path": p, "branch": branch, "stars": 0, "license": fm.get("license", "")[:80],
                "files": len(files), "scripts": len(scripts), "risks": sorted(risks),
            })
        # Ngày phát hành: lấy lịch sử commit (không tải blob).
        dates = {}
        if out:
            git("fetch", "-q", "--unshallow", "--filter=blob:none", cwd=d, timeout=240)
            # Theo dõi đổi tên chính xác (-M100%, không cần tải blob) để ngày phát hành là lần xuất hiện đầu tiên thật.
            lg = git("log", "--reverse", "--format=>%as", "--name-status", "-M100%", "--", "*SKILL.md", cwd=d, timeout=240).stdout
            cur = None
            for ln in lg.splitlines():
                if ln.startswith(">"):
                    cur = ln[1:]; continue
                parts = ln.split("\t")
                if not cur or len(parts) < 2:
                    continue
                st = parts[0]
                if st.startswith("R") and len(parts) >= 3:
                    old_p, new_p = parts[1], parts[2]
                    created = dates.pop(old_p, [cur, cur])[0]
                    dates[new_p] = [created, cur]
                elif st.startswith("D"):
                    dates.pop(parts[1], None)
                else:
                    p0 = parts[-1]
                    if p0 in dates:
                        dates[p0][1] = cur
                    else:
                        dates[p0] = [cur, cur]
        for s in out:
            if s["path"] in dates:
                s["created"], s["updated"] = dates[s["path"]]
        return full, out, branch
    except subprocess.TimeoutExpired:
        log("!! timeout", full); return full, [], "ERR"
    finally:
        shutil.rmtree(d, ignore_errors=True)


def repo_meta(sources, vendors):
    out = []
    srcs = sorted(sources)
    for i in range(0, len(srcs), 12):
        chunk = srcs[i:i + 12]
        q = " ".join("repo:" + r for r in chunk)
        try:
            d = get_json("https://api.github.com/search/repositories?per_page=100&q=" + urllib.parse.quote(q))
        except Exception as e:
            log("!! meta", e); continue
        for it in d.get("items", []):
            out.append({
                "full": it["full_name"], "vendor": vendors.get(it["full_name"], "Cộng đồng"),
                "description": (it.get("description") or "")[:300], "stars": it.get("stargazers_count", 0),
                "forks": it.get("forks_count", 0), "license": (it.get("license") or {}).get("spdx_id") or "",
                "pushed": (it.get("pushed_at") or "")[:10], "created": (it.get("created_at") or "")[:10],
                "topics": it.get("topics", [])[:8], "homepage": it.get("homepage") or "",
            })
        time.sleep(7)
    return out


RULES = json.load(open(os.path.join(HERE, "rules.json"), encoding="utf-8"))
_RX = {}


def _hits(kws, text):
    return sum(1 for k in kws if (_RX.get(k) or _RX.setdefault(k, re.compile(k))).search(text))


def classify(s):
    name = (s["name"] + " " + s["skillId"]).lower().replace("-", " ").replace("_", " ")
    desc = (s.get("description") or "").lower(); src = s["source"].lower()
    best, bs = "other", 0
    for c in RULES["categories"]:
        if c["kw"]:
            sc = 3 * _hits(c["kw"], name) + _hits(c["kw"], desc) + _hits(c["kw"], src)
            if sc > bs:
                best, bs = c["id"], sc
    fs = sorted(((3 * _hits(f["kw"], name) + _hits(f["kw"], desc), f["id"]) for f in RULES["functions"]), key=lambda x: -x[0])
    s["category"] = best
    s["functions"] = [f for sc, f in fs if sc > 0][:3]


def norm(t):
    return re.sub(r"[^a-z0-9]+", " ", (t or "").lower()).strip()


def dedupe(skills):
    """Cùng tên + cùng đầu mô tả => một skill; giữ bản phát hành sớm nhất (bản gốc), ghi lại các repo khác."""
    groups = {}
    for s in skills:
        groups.setdefault((norm(s["name"]), norm(s["description"])[:100]), []).append(s)
    out = []
    for g in groups.values():
        g.sort(key=lambda s: (s.get("created") or "9999", -s.get("stars", 0)))
        keep = g[0]
        others = sorted({x["source"] for x in g[1:] if x["source"] != keep["source"]})
        if others:
            keep["alsoIn"] = others[:20]
        out.append(keep)
    return out


def main(outs):
    os.makedirs(TMP, exist_ok=True)
    vendors = dict(CURATED)
    seen_low = {r.lower() for r in vendors}

    def add_repo(r):
        if len(vendors) >= MAX_REPOS:
            return
        if r.lower() not in seen_low:
            seen_low.add(r.lower())
            vendors[r] = ORG_VENDOR.get(r.split("/")[0].lower(), "Cộng đồng")

    sh_repos, sh_installs = discover_skillssh()
    for r in sh_repos[:90]:
        add_repo(r)
    for r in discover_topics():
        add_repo(r)
    for r in discover_awesome():
        add_repo(r)
    for r in sh_repos[90:]:
        add_repo(r)

    allsk, seen = [], set()
    seed = os.environ.get("SEED")
    done = set()
    if seed and os.path.exists(seed):
        for sk in json.load(open(seed, encoding="utf-8"))["skills"]:
            if sk["source"] in vendors and sk["id"] not in seen:
                seen.add(sk["id"]); allsk.append(sk); done.add(sk["source"])
        log(f"Dùng lại {len(done)} repo từ {seed}")
    todo = {r: v for r, v in vendors.items() if r not in done}
    log(f"Quét {len(todo)} repo (tổng {len(vendors)})…")
    with cf.ThreadPoolExecutor(6) as ex:
        futs = {ex.submit(scan_repo, r, v): r for r, v in todo.items()}
        for i, f in enumerate(cf.as_completed(futs), 1):
            full, sk, mode = f.result()
            if i % 10 == 0 or len(sk) > 0:
                log(f"[{i}/{len(futs)}] {full}: {len(sk)} skill ({mode})")
            for s in sk:
                if s["id"] not in seen:
                    seen.add(s["id"]); allsk.append(s)
    with_skills = sorted({s["source"] for s in allsk})
    repos = repo_meta(with_skills, vendors)
    meta = {r["full"].lower(): r for r in repos}
    for s in allsk:
        m = meta.get(s["source"].lower())
        if m:
            s["stars"] = m["stars"]
            if m["full"] != s["source"]:   # repo đã đổi tên
                s["id"] = s["id"].replace(s["source"], m["full"], 1); s["source"] = m["full"]
        ins = sh_installs.get(s["id"].lower(), 0)
        if ins > 0:
            s["installs"] = ins
        classify(s)
    before = len(allsk)
    allsk = dedupe(allsk)
    log(f"Gộp trùng: {before} -> {len(allsk)}")
    data = {"generated": time.strftime("%Y-%m-%d"), "count": len(allsk), "repos": repos,
            "categories": [{k: c[k] for k in ("id", "name", "icon", "kw")} for c in RULES["categories"]],
            "functions": RULES["functions"], "skills": allsk}
    for o in outs:
        os.makedirs(os.path.dirname(os.path.abspath(o)), exist_ok=True)
        with open(o, "w", encoding="utf-8") as fh:
            json.dump(data, fh, ensure_ascii=False, separators=(",", ":"))
    log(f"TOTAL {len(allsk)} skill / {len(repos)} repo")


if __name__ == "__main__":
    main(sys.argv[1:] or ["skills.json"])
