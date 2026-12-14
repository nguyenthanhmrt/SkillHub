#!/usr/bin/env python3
"""Quét các repo GitHub chia sẻ Agent Skills (SKILL.md) -> skills.json (gói sẵn trong app)."""
import json, re, sys, os, time, urllib.request, urllib.parse, concurrent.futures as cf

REPOS = [
    ("anthropics/skills", "Anthropic"),
    ("openai/skills", "OpenAI"),
    ("vercel-labs/agent-skills", "Vercel"),
    ("vercel-labs/skills", "Vercel"),
    ("obra/superpowers", "Cộng đồng"),
    ("huggingface/skills", "Hugging Face"),
    ("google-gemini/gemini-skills", "Google"),
    ("microsoft/skills", "Microsoft"),
    ("cloudflare/skills", "Cloudflare"),
    ("supabase/agent-skills", "Supabase"),
    ("expo/skills", "Expo"),
    ("K-Dense-AI/claude-scientific-skills", "Cộng đồng"),
    ("ComposioHQ/awesome-claude-skills", "Cộng đồng"),
    ("trailofbits/skills", "Trail of Bits"),
    ("getsentry/skills", "Sentry"),
]
UA = {"User-Agent": "SkillHub-indexer", "Accept": "application/vnd.github+json"}
TOKEN = os.environ.get("GITHUB_TOKEN")
if TOKEN:
    UA["Authorization"] = "Bearer " + TOKEN


def get(url, timeout=30):
    req = urllib.request.Request(url, headers=UA)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read().decode("utf-8", "replace")


def parse_front(md):
    m = re.match(r"^\ufeff?---\s*\n(.*?)\n---", md, re.S)
    out = {}
    if not m:
        return out
    lines = m.group(1).split("\n")
    i = 0
    while i < len(lines):
        ln = lines[i]
        mm = re.match(r"^([A-Za-z_-]+):\s*(.*)$", ln)
        if mm:
            k, v = mm.group(1), mm.group(2).strip()
            if v in (">", "|", ">-", "|-", ""):
                buf = []
                i += 1
                while i < len(lines) and (lines[i].startswith(" ") or lines[i] == ""):
                    buf.append(lines[i].strip())
                    i += 1
                v = " ".join(b for b in buf if b)
                out[k] = v
                continue
            out[k] = v.strip("\"'")
        i += 1
    return out


def scan_repo(repo, vendor):
    try:
        info = json.loads(get(f"https://api.github.com/repos/{repo}"))
        full = info["full_name"]
        branch = info["default_branch"]
        stars = info.get("stargazers_count", 0)
        tree = json.loads(get(f"https://api.github.com/repos/{full}/git/trees/{branch}?recursive=1"))
    except Exception as e:
        print("!!", repo, e, file=sys.stderr)
        return []
    paths = [t["path"] for t in tree.get("tree", []) if t["path"].endswith("SKILL.md") and t["type"] == "blob"]
    paths = [p for p in paths if "/template" not in p.lower() and not p.startswith(".")][:400]

    def one(p):
        try:
            md = get(f"https://raw.githubusercontent.com/{full}/{branch}/{p}")
        except Exception:
            return None
        fm = parse_front(md)
        folder = p.rsplit("/", 1)[0] if "/" in p else ""
        sid = folder.rsplit("/", 1)[-1] if folder else full.split("/")[1]
        return {
            "id": f"{full}/{sid}",
            "name": fm.get("name") or sid,
            "skillId": sid,
            "description": (fm.get("description") or "")[:600],
            "source": full,
            "vendor": vendor,
            "path": p,
            "branch": branch,
            "stars": stars,
            "license": fm.get("license", ""),
        }

    with cf.ThreadPoolExecutor(12) as ex:
        res = [r for r in ex.map(one, paths) if r]
    print(f"{full}: {len(res)} skills", file=sys.stderr)
    return res


RULES = json.load(open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "rules.json"), encoding="utf-8"))
_RX = {}


def _hits(kws, text):
    n = 0
    for k in kws:
        rx = _RX.get(k) or _RX.setdefault(k, re.compile(k))
        if rx.search(text):
            n += 1
    return n


def classify(s):
    """Cùng thuật toán với Classifier.kt và index.html: tên x3 + mô tả + repo."""
    name = (s["name"] + " " + s["skillId"]).lower().replace("-", " ").replace("_", " ")
    desc = (s.get("description") or "").lower()
    src = s["source"].lower()
    best, bs = "other", 0
    for c in RULES["categories"]:
        if not c["kw"]:
            continue
        sc = 3 * _hits(c["kw"], name) + _hits(c["kw"], desc) + _hits(c["kw"], src)
        if sc > bs:
            best, bs = c["id"], sc
    fs = []
    for f in RULES["functions"]:
        sc = 3 * _hits(f["kw"], name) + _hits(f["kw"], desc)
        if sc:
            fs.append((sc, f["id"]))
    fs.sort(key=lambda x: -x[0])
    s["category"] = best
    s["functions"] = [f for _, f in fs[:3]]
    return s


def git_dates(full):
    """Clone blobless rồi đọc lịch sử: ngày đầu tiên & gần nhất mỗi SKILL.md xuất hiện trong commit."""
    import subprocess, tempfile, shutil
    d = tempfile.mkdtemp(dir=os.environ.get("TMPDIR"))
    out = {}
    try:
        subprocess.run(["git", "clone", "-q", "--filter=blob:none", "--no-checkout", f"https://github.com/{full}.git", d],
                       check=True, timeout=600)
        log = subprocess.run(["git", "-C", d, "log", "--format=>%as", "--name-only", "--no-renames", "--", "*SKILL.md"],
                             capture_output=True, text=True, timeout=600).stdout
        date = None
        for ln in log.splitlines():
            if ln.startswith(">"):
                date = ln[1:]
            elif ln.endswith("SKILL.md") and date:
                cur = out.get(ln)
                if not cur:
                    out[ln] = [date, date]   # [created, updated] — log đi từ mới -> cũ
                else:
                    cur[0] = date
    except Exception as e:
        print("!! git", full, e, file=sys.stderr)
    finally:
        shutil.rmtree(d, ignore_errors=True)
    return out


def repo_meta(sources, vendors):
    """1 lượt Search API (quota riêng 10/phút) lấy metadata cho mọi repo bằng nhiều bộ lọc repo:."""
    q = " ".join("repo:" + r for r in sorted(sources))
    url = "https://api.github.com/search/repositories?per_page=100&q=" + urllib.parse.quote(q)
    items = json.loads(get(url)).get("items", [])
    out = []
    for i in items:
        out.append({
            "full": i["full_name"], "vendor": vendors.get(i["full_name"], "Cộng đồng"),
            "description": (i.get("description") or "")[:300], "stars": i.get("stargazers_count", 0),
            "forks": i.get("forks_count", 0), "license": (i.get("license") or {}).get("spdx_id") or "",
            "pushed": (i.get("pushed_at") or "")[:10], "created": (i.get("created_at") or "")[:10],
            "topics": i.get("topics", [])[:8], "homepage": i.get("homepage") or "",
        })
    return out


def main(out_paths, reuse=False):
    allsk, seen = [], set()
    if reuse and os.path.exists(out_paths[0]):
        allsk = json.load(open(out_paths[0], encoding="utf-8"))["skills"]
    else:
        for repo, vendor in REPOS:
            for s in scan_repo(repo, vendor):
                if s["id"] in seen:
                    continue
                seen.add(s["id"])
                allsk.append(s)
    for full in sorted({s["source"] for s in allsk}):
        dates = git_dates(full)
        print(f"dates {full}: {len(dates)}", file=sys.stderr)
        for s in allsk:
            if s["source"] == full and s["path"] in dates:
                s["created"], s["updated"] = dates[s["path"]]
    for s in allsk:
        classify(s)
    vendors = {s["source"]: s["vendor"] for s in allsk}
    try:
        repos = repo_meta(vendors.keys(), vendors)
        stars = {r["full"]: r["stars"] for r in repos}
        for s in allsk:
            s["stars"] = stars.get(s["source"], s.get("stars", 0))
    except Exception as e:
        print("!! repo meta", e, file=sys.stderr)
        repos = []
    data = {"generated": time.strftime("%Y-%m-%d"), "count": len(allsk), "repos": repos,
            "categories": [{k: c[k] for k in ("id", "name", "icon", "kw")} for c in RULES["categories"]],
            "functions": RULES["functions"], "skills": allsk}
    for o in out_paths:
        os.makedirs(os.path.dirname(o), exist_ok=True)
        with open(o, "w", encoding="utf-8") as f:
            json.dump(data, f, ensure_ascii=False, separators=(",", ":"))
    print("TOTAL", len(allsk), file=sys.stderr)


if __name__ == "__main__":
    args = [a for a in sys.argv[1:] if a != "--reuse"]
    main(args or ["skills.json"], reuse="--reuse" in sys.argv)
