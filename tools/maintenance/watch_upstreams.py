"""Inspect public Git trees and releases. Only Deck's own tests ever run."""
import hashlib
from io import BytesIO
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
import zipfile

import upstreams as inventory
from runtime_contract import ABI, ROOT, require

DOC = "docs/dev/upstreams.md"
OUTPUT = ROOT / "build/upstreams"
REPORT = OUTPUT / "report.json"
VERIFIED = OUTPUT / "verified.json"
MIKA = "wangzan101/Mika"
SCRCPY = "Genymobile/scrcpy"
REMOTE = ROOT / "tools/remote-client"
# Other Remote suites include bundle installation and phone plug-in fixtures.
# Keep those in the existing host checks, outside the upstream watch.
REMOTE_TESTS = [REMOTE / "controller.test.mjs", REMOTE / "hosts.test.mjs"]
LABELS = {
    "janux": "Janux · 发布引擎", "bubblewrap": "Bubblewrap · 沙箱补丁",
    "gvoice": "GVoice Air · 原件与改编", "remote": "DS Harness Remote · 内置客户端",
    "scrcpy": "scrcpy · 局部改编", "extinguish": "Extinguish · 行为参考", "mika": "Mika · 设计参考",
}
REVIEW = {
    "janux": "核对发布流程、Makefile、执行策略与 arm64 引擎双摘要。验证旧存储、工作区恢复与回退，禁止仅凭版本放行。",
    "bubblewrap": "复查 Android 设备补丁，核对共享内存、只读根与设备限制。补丁可应用仍需重建并核对摘要。",
    "gvoice": "只原样比对 RecorderGuard。逐项审查 VoiceInterceptor 的助手转接和 OEM 名单，核对署名、录音授权、误触与取消。",
    "remote": "复核协议、配对和网关接口。在可信检出单独重建客户端，审查 app.js 与 licenses.txt。不要连接真实主机。",
    "scrcpy": "只复核 ShellContext 的系统上下文和身份处理。检查授权拒绝、服务不可用与安全退出。原改编版本未知。",
    "extinguish": "仅对照物理屏幕控制效果。核对助手身份、遮罩回退、亮屏和超时恢复，不同步代码。",
    "mika": "仅复核交互是否值得借鉴。Deck 独立决定并实现，需在设备上核对手势、授权和退出路径。",
}
# Public documentation and release notes only. Never point this at Mika's implementation.
DESIGN = {
    "悬浮窗": r"悬浮|浮窗|浮球|胶囊|floating (window|ball)|capsule|overlay",
    "副屏": r"副屏|虚拟屏|virtual display|secondary (display|screen)",
    "手机预览": r"手机预览|预览手机|屏幕预览|phone preview|screen preview",
    "智慧助手": r"智慧助手|系统助理|默认助理|语音助手|digital assistant|default assistant|assistant role",
}
DESIGN_REVIEW = {
    "悬浮窗": "检查拖动与长按区分、贴边和全屏隐藏后恢复。",
    "副屏": "检查创建失败、旋转、坐标映射与释放。",
    "手机预览": "检查预览开关、自动隐藏与退出后状态。",
    "智慧助手": "检查用户授权、唤醒提示、取消和录音确认。",
}
# These are local rule and state tests, not Android device or upstream acceptance.
PHONE_TESTS = {
    "gvoice": ["PcmRecorderTest", "CapsuleVoiceTest", "PreviewVoiceGateTest"],
    "extinguish": ["VolumeKeyDarkScreenRulesTest", "DisplayAwakeTest"],
    "scrcpy": ["ShizukuTransportTest", "DisplayFlagsTest"],
    "悬浮窗": ["OverlayMotionTest", "CapsuleControlsTest", "CapsuleDockTest", "CapsuleWindowVisibilityTest"],
    "副屏": ["DisplayFrameGeometryTest", "DisplayOrientationTest", "LazyDisplayTest", "PhoneViewportTest"],
    "手机预览": ["CapsulePreviewTest", "FeatureFlagsPreviewAutoHideTest"],
    "智慧助手": ["WakeReplyBankTest", "CapsuleVoiceTest", "PreviewVoiceGateTest"],
}


def digest(data):
    return hashlib.sha256(data.encode()).hexdigest()


def request(args, env=None, *, binary=False):
    # Never print URLs with credentials, upstream file contents, release notes
    # or transport diagnostics. Only retry idempotent public reads.
    for attempt in range(3):
        try:
            return subprocess.run(args, env=env, capture_output=True, check=True,
                                  timeout=120 if binary else 60, encoding=None if binary else "utf-8").stdout
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            if attempt == 2:
                raise
            time.sleep(1 + attempt)


def release(project):
    data = json.loads(request(["gh", "api", f"repos/{project}/releases/latest"]))
    tag = data["tag_name"]
    require(re.fullmatch(r"v[0-9]+(?:\.[0-9]+){2,3}", tag), "Unexpected release tag")
    if project == MIKA:
        return {"tag": tag, "body": data.get("body") or ""}
    name = f"oronix-{tag}.apk"
    apk, = [a for a in data["assets"] if a["name"] == name]
    require(re.fullmatch(r"sha256:[0-9a-f]{64}", apk["digest"]) and int(apk["size"]) > 0,
            "Missing APK identity")
    return {"tag": tag, "sha256": apk["digest"][7:], "bytes": int(apk["size"]), "asset": int(apk["id"])}


def candidate_engine(project, release):
    # New Oronix versions are inspected as data. No extraction to disk and
    # no loading of candidate native code. Keep both download and read bounded.
    require(release["bytes"] <= 32 << 20, "Check oversized Oronix archive manually")
    raw = request(["gh", "api", f"repos/{project}/releases/assets/{release['asset']}",
                   "-H", "Accept: application/octet-stream"], binary=True)
    if len(raw) != release["bytes"] or hashlib.sha256(raw).hexdigest() != release["sha256"]:
        return None
    path = f"lib/{ABI}/libjanux.so"
    try:
        with zipfile.ZipFile(BytesIO(raw)) as apk:
            if apk.namelist().count(path) != 1 or apk.getinfo(path).file_size > 16 << 20:
                return None
            lib = apk.read(path)
    except (zipfile.BadZipFile, RuntimeError):
        return None
    if not lib.startswith(b"\x7fELF\x02\x01") or int.from_bytes(lib[18:20], "little") != 183:
        return None
    return {"bytes": len(lib), "sha256": hashlib.sha256(lib).hexdigest()}


def git(repo, *args, online=False):
    # A bare, shallow tree has no checkout or submodules. Don't forward gh
    # credentials to Git, run filters, or use the caller's Git configuration.
    env = {key: value for key, value in os.environ.items()
           if key == "PATH" or key.lower() in ("https_proxy", "http_proxy", "no_proxy")}
    env.update(HOME=str(repo), GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull,
               GIT_TERMINAL_PROMPT="0", GIT_ALLOW_PROTOCOL="https" if online else "")
    cmd = ["git", "-c", "http.version=HTTP/1.1", "-C", str(repo), *args]
    if online:
        return request(cmd, env)
    return subprocess.run(cmd, env=env, check=True, timeout=30, capture_output=True, encoding="utf-8").stdout


def fetch(repo, project, base, tag=None):
    git(repo, "init", "--bare", "--quiet")
    git(repo, "remote", "add", "origin", f"https://github.com/{project}.git")
    refs = ["HEAD:refs/heads/candidate", base]
    if tag:
        refs.append(f"refs/tags/{tag}:refs/tags/published")
    git(repo, "fetch", "--quiet", "--no-tags", "--no-recurse-submodules", "--depth=1",
        "--filter=blob:none", "origin", *refs, online=True)
    return git(repo, "rev-parse", "candidate^{commit}").strip()


def design_changes(patch, notes=""):
    lines = [line[1:] for line in patch.splitlines()
             if line.startswith(("+", "-")) and not line.startswith(("+++ ", "--- "))]
    lines.extend(notes.splitlines())
    relevant = [line for line in lines if any(re.search(p, line, re.I) for p in DESIGN.values())]
    areas = [area for area, p in DESIGN.items() if any(re.search(p, line, re.I) for line in relevant)]
    return areas, digest("\n".join(relevant))


def check_patch(repo):
    # Download just the file targeted by Deck's zero-context patch. A failed
    # transfer must be reported as unavailable, not as a patch conflict.
    if not git(repo, "ls-tree", "candidate", "--", "bubblewrap.c"):
        return False
    git(repo, "cat-file", "-s", "candidate:bubblewrap.c", online=True)
    git(repo, "read-tree", "candidate")
    try:
        git(repo, "apply", "--cached", "--check", "--unidiff-zero", str(ROOT / "tools/janux/android-devices.patch"))
        return True
    except subprocess.CalledProcessError:
        return False


def remote_entries():
    # Mirror the two direct source aliases in tools/remote-client/build.mjs.
    # Verify only existing import targets. Do not build or run a candidate.
    entries = set()
    for file in REMOTE.glob("*.js"):
        imports = re.findall(r"""from ['"](@source|@ds-harness-remote)/([\w./-]+)['"]""",
                             file.read_text(encoding="utf-8"))
        for alias, path in imports:
            if alias == "@ds-harness-remote":
                package, _, subpath = path.partition("/")
                path = f"{package}/src/{subpath or 'index'}.ts"
            entries.add("packages/" + path)
    require(entries, "Review Remote client aliases")
    return entries


def inspect(name, source, repo, recipe):
    project, base = (MIKA, inventory.pin(MIKA, DOC)) if name == "mika" else (source.project, source.base)
    row = {"name": name, "project": project, "base": base, "notes": [], "areas": [], "state": "CURRENT"}
    published = release(project) if name in ("janux", "mika") else {}
    row["head"] = fetch(repo, project, base, published.get("tag"))
    if published:
        published["commit"] = git(repo, "rev-parse", "published^{commit}").strip()
    if name == "mika":
        notes = published.pop("body")
        patch = git(repo, "diff", "--no-renames", "--no-ext-diff", "--no-textconv", "-U0",
                    base, "candidate", "--", "README*.md", ":(glob)docs/**/*.md", online=True)
        new_release = published["commit"] != base
        areas, signal = design_changes(patch, notes if new_release else "")
        row["areas"] = areas
        row["notes"].append("说明中涉及" + "、".join(areas) if areas else "未匹配四项设计关键词")
        if areas or new_release:
            row["state"] = "REVIEW"
    else:
        _, _, signal = inventory.compare(source, repo, "candidate", raw=True)
        changes = [line.split("\t", 1)[1] for line in signal.splitlines()]
        row["count"] = len(changes)
        # Keep arbitrary paths out of annotations. Git quotes unusual file names.
        row["sample"] = [p for p in changes if re.fullmatch(r"[\w./+-]{1,150}", p)][:8]
        row["notes"].append(f"选取范围及许可变更 {len(changes)} 项")
        if changes:
            row["state"] = "REVIEW"
        if name == "remote":
            entries = remote_entries()
            listed = git(repo, "ls-tree", "-r", "--name-only", "candidate", "--", *sorted(entries))
            missing = sorted(entries.difference(listed.splitlines()))
            changed = sorted(entries.intersection(changes))
            row["imports"] = {"total": len(entries), "changed": changed, "missing": missing}
            row["notes"].append(f"直接引用 {len(entries)} 项，变化 {len(changed)} 项，缺失 {len(missing)} 项")
            if missing:
                row["state"] = "FAIL"
            row["sample"] = list(dict.fromkeys(missing + changed + row["sample"]))[:8]
        if name == "gvoice":
            row["notes"].append("RecorderGuard 原件有变化" if inventory.GUARD in changes else "RecorderGuard 原件一致")
            if any(p != inventory.GUARD and p in source.paths for p in changes):
                row["notes"].append("改编来源有变化，需逐项复核")
        if name == "bubblewrap":
            applies = check_patch(repo)
            row["notes"].append("补丁试应用通过" if applies else "补丁无法直接应用")
            if not applies:
                row["state"] = "FAIL"
        if name == "janux":
            pinned = recipe["oronix"]
            if published["tag"] != "v" + pinned["version"]:
                row["state"] = "REVIEW"
                if published["commit"] != row["head"]:
                    _, _, delta = inventory.compare(source, repo, "published", raw=True)
                    row["notes"].append(f"发布标签范围变更 {len(delta.splitlines())} 项")
                published["engine"] = candidate_engine(project, published)
                if not published["engine"]:
                    row["state"] = "FAIL"
                    row["notes"].append("发布物摘要或 arm64 引擎结构不符")
                elif published["engine"] == recipe["libjanux"]:
                    row["notes"].append("新发布物的引擎字节未变")
                else:
                    row["notes"].append("候选引擎摘要不同，需复核存储兼容")
            elif any(published[k] != pinned[k] for k in ("sha256", "bytes", "commit")):
                row["state"] = "FAIL"
                row["notes"].append("同版本的标签或发布物身份与固定输入不符")
            else:
                row["notes"].append("标签和 APK 发布摘要与固定输入一致")
    if published:
        row["release"] = published
    checks = [Path(__file__), Path(inventory.__file__), ROOT / ".github/workflows/upstreams.yml"]
    if name == "bubblewrap":
        checks.append(ROOT / "tools/janux/android-devices.patch")
    if name == "remote":
        checks.extend([*REMOTE_TESTS, REMOTE / "build.mjs", *sorted(REMOTE.glob("*.js"))])
    rules = [digest(p.read_text(encoding="utf-8")) for p in checks]
    row["key"] = digest(json.dumps([name, base, signal, published, row["state"], rules], sort_keys=True))
    return row


def projects():
    recipe, _, _, sources = inventory.inventory()
    shell = inventory.APP + "cap/phone/shell/ShellContext.kt"
    require(SCRCPY in inventory.read(shell), "Check ShellContext attribution")
    sources["scrcpy"] = inventory.Source(SCRCPY, inventory.pin(SCRCPY, DOC), "review point", {
        "server/src/main/java/com/genymobile/scrcpy/" + file: shell
        for file in ("FakeContext.java", "Workarounds.java")
    })
    # Design signals stay out of the source inventory and --compare.
    sources["mika"] = None
    return recipe, sources


def blocked_reason(error):
    # Transport errors may include a signed download URL or local configuration.
    if isinstance(error, subprocess.SubprocessError):
        command = getattr(error, "cmd", ())
        step = ("GitHub 发布物" if "api" in command else
                "公开 Git 获取" if any(c in command for c in ("fetch", "cat-file", "diff")) else "Git 对象校验")
        reason = "超时" if isinstance(error, subprocess.TimeoutExpired) else "失败"
        return f"{step}{reason}，重试并检查网络、发布标签和复查起点"
    return f"{type(error).__name__}，检查工具、发布物格式及来源路径"


def scan():
    recipe, sources = projects()
    rows = []
    for name in LABELS:
        try:
            with tempfile.TemporaryDirectory(prefix="deck-upstream-") as directory:
                row = inspect(name, sources[name], Path(directory), recipe)
        except (OSError, ValueError, KeyError, TypeError, zipfile.BadZipFile, subprocess.SubprocessError) as error:
            row = {"name": name, "state": "BLOCKED", "notes": [blocked_reason(error)]}
        rows.append(row)
        print(LABELS[name], row["state"], flush=True)
    return rows


def plan(rows, mode, verified):
    for row in rows:
        name = row["name"]
        if row["state"] == "BLOCKED":
            row["test"] = "BLOCKED"
        elif mode != "full" and row["state"] == "CURRENT":
            row["test"] = "SKIPPED"
        elif mode == "daily" and row["state"] == "REVIEW" and verified.get(name) == row["key"]:
            row["test"] = "REUSED"
        else:
            row["test"] = "PENDING"
            if name == "mika":
                row["targets"] = list(DESIGN) if mode == "full" else row["areas"] or list(DESIGN)
            else:
                row["targets"] = [name]


def group(name):
    if name in ("janux", "bubblewrap"):
        return "janux"
    return "remote" if name == "remote" else "android"


def regress(rows):
    # Never interpolate upstream names, diff text, or shell commands from the
    # report. Use only local targets and class names in the allowlist above.
    gradle = ["./gradlew", "--no-parallel", "--max-workers=1"]
    for kind in ("remote", "janux", "android"):
        # Repeating --watch test reruns the plan, including a failed group.
        selected = [r for r in rows if "targets" in r and group(r["name"]) == kind]
        if not selected:
            continue
        if kind == "remote":
            cmd = ["node", "--test", "--test-concurrency=1", *REMOTE_TESTS]
        elif kind == "janux":
            cmd = gradle + [":janux:test"]
        else:
            classes = {c for r in selected for label in r["targets"] for c in PHONE_TESTS[label]}
            require(classes, "Missing Android test selection")
            cmd = gradle + ["-PdevInstall", ":app:testStandardDebugUnitTest"]
            for cls in sorted(classes):
                cmd.extend(["--tests", "*." + cls])
        try:
            if kind == "android":
                subprocess.run([sys.executable, "tools/janux/prepare_runtime.py"], cwd=ROOT, check=True)
            status = "PASS" if subprocess.run(cmd, cwd=ROOT).returncode == 0 else "FAIL"
        except (OSError, subprocess.SubprocessError):
            status = "BLOCKED"
        for row in selected:
            row["test"] = status


def summary(rows):
    lines = ["## 功能上游巡检", "", "| 范围 | 复查起点 → 默认分支 | 发现 | Deck 回归 | 依据 |",
             "| --- | --- | --- | --- | --- |"]
    for row in rows:
        name = row["name"]
        points = "—"
        if "head" in row:
            url = "https://github.com/" + row["project"]
            points = " → ".join(f"[{row[k][:8]}]({url}/tree/{row[k]})" for k in ("base", "head"))
            if "release" in row:
                tag = row["release"]["tag"]
                points += f" · [发布 {tag}]({url}/releases/tag/{tag})"
        lines.append(f"| {LABELS[name]} | {points} | {row['state']} | {row['test']} | {'，'.join(row['notes'])} |")
    lines.extend(["", "CURRENT 仅表示选取范围未见变化。REVIEW 需要人工复核。REUSED 复用已通过的相同差异。"
                  "回归按 Remote、Janux 和 Android 分组，仅检查 Deck 现有实现。候选集成、设备验收和设计取舍另行确认。", ""])
    classes = sorted({c for r in rows for area in r.get("targets", []) for c in PHONE_TESTS.get(area, [])})
    if classes:
        lines.extend(["本次 Android 规则　" + "、".join(f"`{c}`" for c in classes), ""])
    for row in rows:
        if row["state"] in ("REVIEW", "FAIL") or row["test"] == "FAIL":
            name = row["name"]
            lines.append(f"- **{LABELS[name]}**　{REVIEW[name]}")
            if name == "mika":
                for area in row["areas"] or DESIGN:
                    lines.append(f"  - {area}　{DESIGN_REVIEW[area]}")
            if row.get("sample"):
                lines.append("  - 变更示例　" + "、".join(f"`{p}`" for p in row["sample"]))
    return "\n".join(lines) + "\n"


def outcome(rows):
    states = {row[field] for row in rows for field in ("state", "test")}
    if "BLOCKED" in states:
        return 2
    return int("FAIL" in states)


def main(action):
    OUTPUT.mkdir(parents=True, exist_ok=True)
    mode = os.getenv("DECK_UPSTREAM_MODE", "changes")
    require(mode in ("changes", "daily", "full"), "Expected DECK_UPSTREAM_MODE=changes, daily or full")
    if action == "scan":
        REPORT.unlink(missing_ok=True)
        (OUTPUT / "report.md").unlink(missing_ok=True)
        rows = scan()
        previous = {}
        if mode == "daily" and VERIFIED.exists():
            try:
                saved = json.loads(VERIFIED.read_text(encoding="utf-8"))
                if isinstance(saved, dict):
                    previous = saved
            except ValueError:
                pass  # A damaged cache never skips a regression.
        plan(rows, mode, previous)
        if os.getenv("GITHUB_ACTIONS") == "true":
            for row in rows:
                if row["state"] == "REVIEW" and row["test"] == "PENDING":
                    print("::warning title=功能上游待复核::" + LABELS[row["name"]] + " 有新差异，请查看巡检摘要。")
        if os.getenv("GITHUB_OUTPUT"):
            groups = {group(r["name"]) for r in rows if r["test"] == "PENDING"}
            with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as stream:
                for name in ("janux", "android", "remote"):
                    print(f"{name}={str(name in groups).lower()}", file=stream)
    else:
        rows = json.loads(REPORT.read_text(encoding="utf-8"))
        require([r["name"] for r in rows] == list(LABELS), "Run --watch before --watch test")
        regress(rows)
    REPORT.write_text(json.dumps(rows, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    markdown = summary(rows)
    (OUTPUT / "report.md").write_text(markdown, encoding="utf-8")
    print(markdown)
    code = outcome(rows)
    if action == "test" and mode == "daily" and not code:
        verified = {r["name"]: r["key"] for r in rows if r["test"] in ("PASS", "REUSED")}
        VERIFIED.write_text(json.dumps(verified), encoding="utf-8")
    return code
