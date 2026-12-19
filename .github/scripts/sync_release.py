import base64
import hashlib
import json
import os
import re
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.parse import quote, urlsplit
from urllib.request import Request, urlopen


REPO = "zzydd/Fuck-Campus-Run"
PACKAGE = "cn.zzydd.app.fuck_campus_run"
CERTIFICATE = "fb27e11ffa66dce4a6701ec799468d2ab063def153acbcf83a30169d78acafdd"
GITHUB = f"https://api.github.com/repos/{REPO}"
GITCODE = f"https://api.gitcode.com/api/v5/repos/{REPO}"
WORK = Path(os.environ.get("RUNNER_TEMP", tempfile.gettempdir())) / "campus-release"
MANIFEST = WORK / "update.json"
APK = WORK / "release.apk"


def require(condition, message):
    if not condition:
        raise SystemExit(message)


def request(url, *, method="GET", data=None, headers=None, missing=False):
    require(urlsplit(url).scheme == "https", "仅允许 HTTPS")
    connection = Request(url, method=method, data=data)
    for name, value in (headers or {}).items():
        connection.add_unredirected_header(name, value)
    for attempt in range(3):
        try:
            with urlopen(connection, timeout=60) as response:
                require(urlsplit(response.url).scheme == "https", "下载被重定向到不安全的地址")
                return response.read()
        except HTTPError as error:
            if missing and error.code == 404:
                return None
            reason = f"HTTP {error.code}"
            retry = error.code in (429, 500, 502, 503, 504)
        except (URLError, TimeoutError, ConnectionError) as error:
            reason = type(error).__name__
            retry = True
        if method != "GET" or not retry or attempt == 2:
            raise SystemExit(f"{method} {urlsplit(url).hostname} 失败 ({reason})")
        time.sleep(3 * (attempt + 1))


def gitcode(path, *, method="GET", payload=None, missing=False):
    token = os.environ.get("GITCODE_TOKEN")
    require(token, "未配置 GitHub Actions Secret GITCODE_TOKEN")
    headers = {"Authorization": "Bearer " + token, "Content-Type": "application/json"}
    data = json.dumps(payload).encode() if payload else None
    result = request(GITCODE + path, method=method, data=data, headers=headers, missing=missing)
    return json.loads(result) if result else None


def verify_apk(path, tag):
    tools = Path(os.environ["ANDROID_HOME"]) / "build-tools" / "36.0.0"
    suffix = ".bat" if os.name == "nt" else ""
    signature = subprocess.check_output(
        [tools / ("apksigner" + suffix), "verify", "--print-certs", path], text=True
    )
    fingerprints = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]+)$",
                              signature, re.MULTILINE)
    require([value.lower() for value in fingerprints] == [CERTIFICATE], "APK 正式签名不匹配")
    badging = subprocess.check_output([tools / "aapt2", "dump", "badging", path]).decode("utf-8", "replace")
    package = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging, re.MULTILINE)
    require(package and package[1] == PACKAGE and "application-debuggable" not in badging, "请提供正式版 APK")
    require("v" + package[3] == tag, "安装包版本与标签不符")
    return int(package[2]), package[3]


def github_release(tag):
    release = json.loads(request(f"{GITHUB}/releases/tags/{tag}"))
    require(not release["draft"] and not release["prerelease"] and release["tag_name"] == tag, "仅同步正式版")
    require(json.loads(request(f"{GITHUB}/releases/latest"))["tag_name"] == tag, "只同步当前最新正式版，避免回退")
    return release


def attachment(tag, name):
    return f"{GITCODE}/releases/{tag}/attach_files/{quote(name, safe='')}/download"


def digest(data):
    return hashlib.sha256(data).hexdigest()


def prepare(tag):
    release = github_release(tag)
    assets = {asset["name"]: asset for asset in release["assets"] if asset["state"] == "uploaded"}
    packages = [asset for name, asset in assets.items() if name.lower().endswith(".apk")]
    require(len(packages) == 1, "请先在 GitHub Release 上传一个正式 APK，再运行同步")
    asset = packages[0]
    apk = request(asset["browser_download_url"])
    require(len(apk) == asset["size"], "GitHub APK 大小不匹配")
    checksum = digest(apk)
    if asset.get("digest"):
        require(asset["digest"] == "sha256:" + checksum, "GitHub APK 校验失败")
    WORK.mkdir(parents=True, exist_ok=True)
    APK.write_bytes(apk)
    code, version = verify_apk(APK, tag)
    notes = (release["body"] or "").splitlines()
    manifest = {
        "versionName": version, "versionCode": code, "packageName": PACKAGE,
        "updateLog": [line.strip().removeprefix("- ") for line in notes if line.strip()],
        "size": len(apk), "sha256": checksum,
        "apkUrl": attachment(tag, asset["name"]), "fallbackUrl": asset["browser_download_url"],
    }
    MANIFEST.write_bytes((json.dumps(manifest, ensure_ascii=False, indent=2) + "\n").encode())
    if "update.json" not in assets:
        subprocess.run(["gh", "release", "upload", tag, str(MANIFEST), "--repo", REPO], check=True)
    remote = request(f"https://github.com/{REPO}/releases/download/{tag}/update.json")
    require(remote == MANIFEST.read_bytes(), "GitHub 已有不同的 update.json，未覆盖")
    print(f"{tag} versionCode={code} size={len(apk)} sha256={checksum}")


def upload(tag, name, data, assets):
    if not any(asset["name"] == name for asset in assets):
        ticket = gitcode(f"/releases/{tag}/upload_url?file_name={quote(name, safe='')}")
        require(ticket and ticket.get("url") and ticket.get("headers"), "GitCode 未返回完整上传信息")
        request(ticket["url"], method="PUT", data=data, headers=ticket["headers"])
    url = attachment(tag, name)
    for attempt in range(6):
        remote = request(url, missing=True)
        if remote is not None:
            require(digest(remote) == digest(data), "GitCode 同名附件内容不符，未覆盖")
            print(f"匿名回读通过: {len(data)} bytes sha256={digest(data)}")
            return
        time.sleep(5)
    raise SystemExit("未能匿名回读 GitCode 附件，请稍后重试")


def tag_refs(host, tag):
    listing = subprocess.check_output(["git", "ls-remote", f"https://{host}/{REPO}.git",
                                       f"refs/tags/{tag}", f"refs/tags/{tag}^{{}}"], text=True, timeout=45)
    return set(listing.splitlines())


def ensure_tag(tag):
    expected = tag_refs("github.com", tag)
    require(expected, "GitHub 标签不存在")
    current = tag_refs("gitcode.com", tag)
    if not current:
        token = os.environ.get("GITCODE_TOKEN")
        require(token, "未配置 GitHub Actions Secret GITCODE_TOKEN")
        print("GitCode 镜像尚未拉取本标签，仅同步该标签", flush=True)
        ref = "refs/tags/" + tag
        with tempfile.TemporaryDirectory() as folder:
            git = ["git", "--git-dir", folder]
            subprocess.run(["git", "init", "--bare", "--quiet", folder], check=True)
            subprocess.run(git + ["fetch", "--quiet", "--no-tags", f"https://github.com/{REPO}.git", f"{ref}:{ref}"],
                           check=True, timeout=75)
            resolved = subprocess.check_output(git + ["rev-parse", ref], text=True).strip()
            require(f"{resolved}\t{ref}" in expected, "拉取期间 GitHub 标签发生变化")
            auth = base64.b64encode(("zzydd:" + token).encode()).decode()
            result = subprocess.run(git + ["-c", "http.followRedirects=false",
                                    "--config-env=http.https://gitcode.com/.extraHeader=RELEASE_AUTH",
                                    "push", "--no-follow-tags", f"https://gitcode.com/{REPO}.git", f"{ref}:{ref}"],
                                    env={**os.environ, "RELEASE_AUTH": "Authorization: Basic " + auth,
                                         "GIT_TERMINAL_PROMPT": "0"}, capture_output=True, timeout=90)
        if result.returncode:
            print("标签推送未确认，继续等待 Pull 镜像", flush=True)
        for attempt in range(20):
            current = tag_refs("gitcode.com", tag)
            if current:
                break
            time.sleep(12)
    require(current, "GitCode 缺少标签，请检查镜像或令牌的仓库写入权限后重试")
    require(current == expected, "两站版本标签不一致，未覆盖")


def mirror(tag):
    release = github_release(tag)
    source = next(asset for asset in release["assets"] if asset["name"].lower().endswith(".apk"))
    manifest = json.loads(MANIFEST.read_bytes())
    require(manifest["fallbackUrl"] == source["browser_download_url"] and
            manifest["sha256"] == digest(APK.read_bytes()), "同步时 APK 已改变")
    ensure_tag(tag)
    fields = {"name": release["name"] or tag, "body": release["body"] or ""}
    existing = gitcode(f"/releases/tags/{tag}", missing=True)
    if existing is None:
        existing = gitcode("/releases", method="POST", payload={
            **fields, "tag_name": tag, "release_status": "pre",
        })
    require(existing and existing["tag_name"] == tag, "GitCode 发行版不匹配")
    assets = existing.get("assets") or []
    upload(tag, source["name"], APK.read_bytes(), assets)
    upload(tag, "update.json", MANIFEST.read_bytes(), assets)
    github_release(tag)
    if existing.get("release_status") != "latest" or any(existing.get(key) != value for key, value in fields.items()):
        gitcode(f"/releases/{tag}", method="PATCH", payload={**fields, "release_status": "latest"})
    latest = json.loads(request(GITCODE + "/releases/latest"))
    require(latest["tag_name"] == tag and not latest.get("prerelease"), "请核对 GitCode 最新正式版状态")
    print(f"同步完成: https://gitcode.com/{REPO}/releases/tag/{tag}")


if __name__ == "__main__":
    tag_name = os.environ["RELEASE_TAG"]
    require(re.fullmatch(r"v[0-9]+\.[0-9]+\.[0-9]+", tag_name), "版本标签应为 v主版.次版.修订版")
    {"prepare": prepare, "mirror": mirror}[sys.argv[1]](tag_name)
