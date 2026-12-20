#!/usr/bin/env python3
"""把对象存储里的构建产物同步成 GitHub draft release。

安全约束：
  - 本脚本随仓库提交，CI 只执行仓库里的这份，不再 curl 远端脚本。（审计 L-1）
  - 每个 APK 的 sha256 写死在本文件里，清单里出现表外条目一律 REJECT。
    所以“能写桶”不等于“能决定 release 里放什么”。
  - 桶里的 _plan.json 不属于信任域（审计 LW-2）：条目数、单条字节数、
    字段类型/长度/字符集全部有上限，超限直接整批拒绝，不让 CI 被拖死。
  - tag / name 做格式校验后才进 release 元数据（审计 LW-3）。
  - token 不进 argv（审计 LW-5），放到 600 权限的 curl 配置文件里。

发版流程：换 APK 时先更新 SHA256，再提交。
"""

import hashlib
import json
import os
import re
import subprocess
import time
import urllib.request

# 审计 L-11 附带：桶地址不写进仓库，由 repo variable APK_BASE 提供。
# 刻意不设默认值——给默认值等于把存储项目 ref 印在公开仓库里，那是攻击面。
BASE = (os.environ.get("APK_BASE") or "").strip()
if not BASE:
    raise SystemExit(
        "APK_BASE 未设置，拒绝继续。\n"
        "在仓库 Settings → Secrets and variables → Actions → Variables 里新增 APK_BASE，\n"
        "值为对象存储中公开只读的 APK 目录（以 / 结尾）。\n"
        "本脚本不提供内置默认值：默认值会把存储项目标识写进公开仓库。"
    )
if not BASE.endswith("/"):
    BASE += "/"
REPO = os.environ["GITHUB_REPOSITORY"]
TOKEN = os.environ["GH_TOKEN"]

SHA256 = {
    "LinuxBox-0.27-uring2-arm64.apk": "1c3792591d8313d3624c8071fb0c2e1aac6d057ddb9ee3986cadd91502083edc",
    "LinuxBox-0.28-audit-arm64.apk": "796697849742d45a3dcc8a48923fe860e0849e56ba07b41a917156f19128ba1f",
    "LinuxBox-0.29-lint-arm64.apk": "4e86a68ef1e41eb1663a6faf0c32fff9256a89ebc48473fc55964a8da48f2cee",
    "LinuxBox-stage1-arm64-debug.apk": "5da8aa7d9484dbf19358a74dea5d6d9ea3f101a6fde1e359ae48987d2207b0ac",
    "LinuxBox-stage2-arm64-debug.apk": "9ce107cc0d9936c9eccce992b21c09e67b106a88fba9f7f0493c39927e30407f",
    "LinuxBox-stage3-arm64-debug.apk": "e6d4e5b2f3e87a747b356cc902f689a971aafd84f75adee4370c5eb3d105f475",
    "LinuxBox-0.4-bundled-arm64.apk": "82dad21feda3ae48a9e72ab6efb82c287834dbd0a23cefb2fc63883ac995a108",
    "LinuxBox-0.4.1-bundled-arm64.apk": "54c3ba56a9b1204ff8321a07538d4f0d805b67d54120573196ec49b9b1339dd6",
    "LinuxBox-0.5-bundled-arm64.apk": "9591f98d8766188ba75c187b57bc36600efe242de629c46af28a5a4327f2da3e",
    "LinuxBox-0.7-tree-arm64.apk": "ab7c25b12ab779b7cd4da759e7f17c1919d4cdd78575ae368941067e8f02bb85",
    "LinuxBox-0.7.1-tree-arm64.apk": "bc0c651b311af449727dbed4d333e48c0d320c32f6a07af2f2c3245d64caa299",
    "LinuxBox-0.7.2-tree-arm64.apk": "5a7ac62f1954b66453bf14ae617b41813c2f31b50f7d58ca205baa83f5985de2",
    "LinuxBox-0.8-exec-arm64.apk": "b0f15447b9016425384c333dc2c9c6ba81b02364675e18be6bcbf3412c14ec62",
    "LinuxBox-0.9-dual-arm64.apk": "f15e2ae4f701e3cee63f3659cb2aca2c26b53ae0432fde4e3a91effa13b546fe",
    "LinuxBox-0.10.1-arm64.apk": "f61d7284b050c258004170f59eabad7e43d8a8632fa983a1b4deef67e149a966",
    "LinuxBox-0.11-static-arm64.apk": "585a3718d7230558886b7403f0997df434f2327c0c8478dda5a6cc0c64a140bb",
    "LinuxBox-0.12-zip-arm64.apk": "77eb02f23fcc56e8fd03f890289a1906805d66af304e3e33cbcba1ca43cb7ec6",
    "LinuxBox-0.12.1-zip-arm64.apk": "ac5f344dfecbc6178c61cccf8a584e2ac253ac60998d81718ff6998a3bb36eab",
    "LinuxBox-0.13-probe-arm64.apk": "f655da419af70e7b436154a798db96d0241b2d78efbcd586c10414244e686451",
    "LinuxBox-0.14-sh-arm64.apk": "ecc9a29b5072bccbc806801a46e52bdc4504b6c4f380ad901b055e6a8c025f1a",
    "LinuxBox-0.15-shell-arm64.apk": "a42d9b3509a47b37037e2a851dcf6dee669275d17f305da7e38790ffe6fdc815",
    "LinuxBox-0.16-diag-arm64.apk": "3b95842d578a8b13310aba2cc24f9b759cf114d60240e40a6fe300691169d974",
    "LinuxBox-0.17-sim-arm64.apk": "d31603cf2e6f9137942526e94cfb1129034ef4c9713ac615afe2cce460c4ad0d",
    "LinuxBox-0.19-vm-arm64.apk": "e968410e5f04132f8333a3923db25864357289f8b7f671a9f453a95b0b50cc89",
    "LinuxBox-0.19.2-log-arm64.apk": "4051046a339b2f615005f9fc7a6049245dd6d991bd3eb5dfcd07e16fce2205e2",
    "LinuxBox-0.20-input-arm64.apk": "a590b768f79bab8074bdac38dbe0159cde2e951fc262ee5100287f5636d8a7de",
    "LinuxBox-0.21-submit-arm64.apk": "6ff3e798f8c2ce0050f91ad84a979064270eca50829de8f11146f0fae365d35f",
    "LinuxBox-0.22-issue-arm64.apk": "74f2a2590efa403f73d0d2e08db347ec9c2bef03ae1adc2c03db3f8c8a30160d",
    "LinuxBox-0.23-draft-arm64.apk": "d130b723e67bd8a0ab720d000115fc9ce1464a15bbefb8f3e28f92aa886c1d82",
    "LinuxBox-0.24-diag-arm64.apk": "ad58f73324a43e01799533913c5795f18ffd5f38ad10d0d3aae9fa8cea7a4d7c",
    "LinuxBox-0.25-probe-arm64.apk": "7d68f44ff48ab828394e54cf748912850305be6cf6ac1ef19639a35b9c14c95c",
    "LinuxBox-0.26-uring-arm64.apk": "b2cf52d8f18a82b3801e520a51180f05c25c77b2054dafd4b0ba7e8e098607cb",
}

# 审计 LW-2 / LW-3：桶里的 _plan.json 不属于信任域。
# 它能做的只有“报菜名”，所以每个字段都要有上限，不正常就整批拒绝。
MAX_PLAN_ENTRIES = 200
MAX_PLAN_BYTES = 512 * 1024
MAX_APK_BYTES = 200 * 1024 * 1024
NAME_MAX = 120
TAG_RE = re.compile(r"^v[A-Za-z0-9][A-Za-z0-9._-]{0,39}$")
APK_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,119}\.apk$")


def api(*args, inp=None):
    cmd = ["gh", "api", *args] + (["--input", "-"] if inp else [])
    return subprocess.run(cmd, input=inp, capture_output=True, text=True, timeout=300)


def sha256_of(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def load_plan():
    req = urllib.request.Request(BASE + "_plan.json", headers={"User-Agent": "linux-box-publish"})
    with urllib.request.urlopen(req, timeout=120) as r:
        raw = r.read(MAX_PLAN_BYTES + 1)
    if len(raw) > MAX_PLAN_BYTES:
        raise SystemExit("REJECT plan too large (> %d bytes)" % MAX_PLAN_BYTES)
    plan = json.loads(raw.decode("utf-8"))
    if not isinstance(plan, list):
        raise SystemExit("REJECT plan is not a list")
    if len(plan) > MAX_PLAN_ENTRIES:
        raise SystemExit("REJECT plan has %d entries (> %d)" % (len(plan), MAX_PLAN_ENTRIES))
    return plan


def sanitize(it):
    """把一条 plan 收缩成可信字段；任一项不合规就返回 None。"""
    if not isinstance(it, dict):
        return None
    tag = it.get("t")
    apk = it.get("a")
    name = it.get("n")
    size = it.get("s", 0)
    if not isinstance(tag, str) or not TAG_RE.match(tag):
        return None
    if not isinstance(apk, str) or not APK_RE.match(apk):
        return None
    if name is not None and (
        not isinstance(name, str)
        or len(name) > NAME_MAX
        or any(ord(c) < 32 for c in name)
    ):
        return None
    if isinstance(size, bool) or not isinstance(size, int) or size < 0 or size > MAX_APK_BYTES:
        return None
    return {"t": tag, "a": apk, "n": name or ("LinuxBox " + tag), "s": size}


def curl_config_with_token():
    """审计 LW-5：Authorization 不放 argv（runner 上其他进程能读 /proc/pid/cmdline）。"""
    path = "/tmp/.lb_curlrc"
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w") as f:
        f.write('header = "Authorization: Bearer %s"\n' % TOKEN)
    return path


def main():
    raw_plan = load_plan()
    print("plan entries:", len(raw_plan), flush=True)

    plan = []
    for idx, it in enumerate(raw_plan):
        clean = sanitize(it)
        if clean is None:
            print("REJECT malformed entry #%d" % idx, flush=True)
            raise SystemExit(1)
        plan.append(clean)

    rels = []
    for page in (1, 2, 3):
        r = api("repos/%s/releases?per_page=100&page=%d" % (REPO, page))
        if r.returncode != 0:
            print("LIST FAIL", page, (r.stderr or "")[-200:], flush=True)
            break
        chunk = json.loads(r.stdout or "[]")
        rels += chunk
        if len(chunk) < 100:
            break
    by_tag = {x["tag_name"]: x for x in rels}
    print("existing releases:", len(rels), flush=True)

    cfg = curl_config_with_token()
    ok = fail = skip = 0
    try:
        for it in plan:
            tag, apk = it["t"], it["a"]
            want_sha = SHA256.get(apk)
            if not want_sha:
                print("REJECT not in sha256 table:", tag, apk, flush=True)
                fail += 1
                continue
            try:
                rel = by_tag.get(tag)
                if rel is None:
                    payload = json.dumps({
                        "tag_name": tag,
                        "name": it["n"],
                        "body": "LinuxBox 历史构建（%s）。草稿版本，待真机验证后再正式发布。" % tag,
                        "draft": True,
                    })
                    c = api("repos/%s/releases" % REPO, "-X", "POST", inp=payload)
                    if c.returncode != 0:
                        print("CREATE FAIL", tag, (c.stderr or "")[-300:], flush=True)
                        fail += 1
                        continue
                    rel = json.loads(c.stdout)
                    by_tag[tag] = rel
                    print("created", tag, rel["id"], flush=True)

                rid = rel["id"]
                have = {a["name"]: a["size"] for a in rel.get("assets", [])}
                want_size = it["s"]
                if apk in have and (want_size == 0 or have[apk] == want_size):
                    print("asset skip", apk, have[apk], flush=True)
                    skip += 1
                    continue

                path = "/tmp/" + apk
                good = False
                for attempt in (1, 2, 3):
                    if os.path.exists(path):
                        os.remove(path)
                    d = subprocess.run(
                        ["curl", "-sSL", "--http1.1", "--retry", "4", "--retry-all-errors",
                         "--retry-delay", "3", "--max-time", "900",
                         "--max-filesize", str(MAX_APK_BYTES),
                         "-o", path, BASE + apk],
                        capture_output=True, text=True, timeout=960)
                    got_size = os.path.getsize(path) if os.path.exists(path) else 0
                    if got_size > 1024 and sha256_of(path) == want_sha:
                        good = True
                        break
                    print("download/verify retry", attempt, apk, "size", got_size,
                          (d.stderr or "")[-120:], flush=True)
                    time.sleep(3)
                if not good:
                    print("VERIFY FAIL", apk, flush=True)
                    fail += 1
                    continue

                u = subprocess.run(
                    ["curl", "-K", cfg, "-sS", "--http1.1", "--max-time", "1800",
                     "-X", "POST",
                     "-H", "Accept: application/vnd.github+json",
                     "-H", "Content-Type: application/octet-stream",
                     "--data-binary", "@" + path,
                     "https://uploads.github.com/repos/%s/releases/%s/assets?name=%s" % (REPO, rid, apk)],
                    capture_output=True, text=True, timeout=1860)
                body = u.stdout or ""
                if '"state"' in body:
                    print("upload OK", apk, flush=True)
                    ok += 1
                else:
                    print("upload FAIL", apk, body[-300:], (u.stderr or "")[-200:], flush=True)
                    fail += 1
                os.remove(path)
            except Exception as e:
                print("EXC", tag, type(e).__name__, str(e)[-200:], flush=True)
                fail += 1
    finally:
        try:
            os.remove(cfg)
        except OSError:
            pass

    print("SUMMARY ok=%d skip=%d fail=%d total=%d" % (ok, skip, fail, len(plan)), flush=True)
    if fail:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
