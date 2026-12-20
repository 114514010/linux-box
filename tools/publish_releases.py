#!/usr/bin/env python3
"""把对象存储里的构建产物同步成 GitHub draft release。

安全约束（审计 C-1）：
  - 本脚本随仓库提交，CI 只执行仓库里的这份，不再 curl 远端脚本。
  - 产物清单（tag/name）来自对象存储，但**每个 APK 的 sha256 表写死在本文件里**，
    清单里出现表外条目一律拒绝。所以“能改桶”不等于“能决定 release 里放什么”。
发版流程：换 APK 时先更新下面的 SHA256，再提交。
"""

import json
import os
import subprocess
import time
import urllib.request

BASE = "https://italvpoympshnytuvczk.supabase.co/storage/v1/object/public/apk/"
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


def api(*args, inp=None):
    cmd = ["gh", "api", *args] + (["--input", "-"] if inp else [])
    return subprocess.run(cmd, input=inp, capture_output=True, text=True, timeout=300)


def sha256_of(path):
    import hashlib
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def main():
    plan = json.loads(urllib.request.urlopen(BASE + "_plan.json", timeout=120).read().decode("utf-8"))
    print("plan entries:", len(plan), flush=True)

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

    ok = fail = skip = 0
    for it in plan:
        tag = it.get("t")
        apk = it.get("a")
        want_sha = SHA256.get(apk)
        if not tag or not apk:
            print("BAD ENTRY", it, flush=True)
            fail += 1
            continue
        if not want_sha:
            print("REJECT not in sha256 table:", tag, apk, flush=True)
            fail += 1
            continue
        try:
            rel = by_tag.get(tag)
            if rel is None:
                payload = json.dumps({
                    "tag_name": tag,
                    "name": it.get("n") or ("LinuxBox " + tag),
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
            want_size = it.get("s", 0)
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
                     "--retry-delay", "3", "--max-time", "900", "-o", path, BASE + apk],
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
                ["curl", "-sS", "--http1.1", "--max-time", "1800", "-X", "POST",
                 "-H", "Authorization: Bearer " + TOKEN,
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

    print("SUMMARY ok=%d skip=%d fail=%d total=%d" % (ok, skip, fail, len(plan)), flush=True)
    if fail:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
