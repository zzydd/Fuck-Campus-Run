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


def http_failure(url, error):
    endpoint = urlsplit(url)
    if endpoint.hostname not in ("api.github.com", "api.gitcode.com"):
        return f"{endpoint.hostname} 失败 (HTTP {error.code})"
    description = f"{endpoint.hostname}{endpoint.path} 失败 (HTTP {error.code})"
    try:
        payload = json.loads(error.read(8192))
    except (ValueError, OSError):
        return description
    if not isinstance(payload, dict):
        return description
    fields = ("error_code_name", "error_message", "message", "error", "error_description", "errors")
    detail = " ".join(str(payload[key]) for key in fields if payload.get(key))
    for key in ("GH_TOKEN", "GITCODE_TOKEN"):
        if os.environ.get(key):
            detail = detail.replace(os.environ[key], "***")
    detail = re.sub(r"https?://\S+|[A-Za-z0-9_=-]{32,}", "***", detail)
    return (description + " " + " ".join(detail.split())[:300]).rstrip()


class UploadInterrupted(Exception):
    pass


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
            reason = http_failure(url, error)
            retry = error.code in (408, 429, 500, 502, 503, 504)
        except (URLError, TimeoutError, ConnectionError) as error:
            cause = getattr(error, "reason", error)
            reason = f"{urlsplit(url).hostname} 失败 ({type(cause).__name__})"
            retry = True
        if method != "GET" or not retry or attempt == 2:
            raise SystemExit(f"{method} {reason}")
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
    headers = {"Authorization": "Bearer " + os.environ["GH_TOKEN"]}
    release = json.loads(request(f"{GITHUB}/releases/tags/{tag}", headers=headers))
    require(not release["draft"] and not release["prerelease"] and release["tag_name"] == tag, "仅同步正式版")
    latest = json.loads(request(f"{GITHUB}/releases/latest", headers=headers))
    require(latest["id"] == release["id"], "只同步当前最新正式版，避免回退")
    require(all(asset["state"] == "uploaded" for asset in release["assets"]), "GitHub 附件尚未上传完成")
    return release


def attachment(tag, name):
    return f"{GITCODE}/releases/{tag}/attach_files/{quote(name, safe='')}/download"


def digest(data):
    return hashlib.sha256(data).hexdigest()


def verify_asset(asset, data):
    name = asset["name"]
    require(len(data) == asset["size"], f"GitHub 附件大小不匹配：{name}")
    if asset.get("digest"):
        require(asset["digest"] == "sha256:" + digest(data), f"GitHub 附件校验失败：{name}")


def prepare(tag):
    release = github_release(tag)
    assets = {asset["name"]: asset for asset in release["assets"]}
    packages = [asset for name, asset in assets.items() if name.lower().endswith(".apk")]
    require(len(packages) == 1, "请先在 GitHub Release 上传一个正式 APK，再运行同步")
    asset = packages[0]
    apk = request(asset["browser_download_url"])
    verify_asset(asset, apk)
    checksum = digest(apk)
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


def put_file(ticket, data):
    require(ticket and ticket.get("url") and ticket.get("headers"), "GitCode 未返回完整上传信息")
    args = ["curl", "--disable", "--silent", "--proto", "=https", "--http1.1",
            "--connect-timeout", "12", "--speed-limit", "131072", "--speed-time", "20",
            "--max-time", "210", "--request", "PUT", "--header", "Expect:",
            "--output", os.devnull, "--write-out", "%{http_code} %{size_upload} %{time_total} %{speed_upload}"]
    for key, value in ticket["headers"].items():
        args.extend(["--header", f"{key}: {value}"])
    result = subprocess.run(args + ["--data-binary", "@-", "--url", ticket["url"]], input=data, capture_output=True)
    status, sent, elapsed, speed = result.stdout.decode().split()
    print(f"PUT HTTP {status} curl={result.returncode} 已发送 {sent}/{len(data)} bytes，"
          f"用时 {elapsed}s，均速 {speed} B/s", flush=True)
    if result.returncode or status in ("408", "429") or status.startswith("5"):
        raise UploadInterrupted(f"GitCode 上传中断：HTTP {status} curl={result.returncode}")
    require(status.startswith("2"), f"GitCode 拒绝上传：HTTP {status}")


def upload(tag, name, data, assets):
    if not any(asset["name"] == name for asset in assets):
        print(f"上传 {name} ({len(data)} bytes)", flush=True)
        ticket = gitcode(f"/releases/{tag}/upload_url?file_name={quote(name, safe='')}")
        try:
            put_file(ticket, data)
        except UploadInterrupted:
            time.sleep(5)
            current = gitcode(f"/releases/tags/{tag}").get("assets") or []
            if not any(asset["name"] == name for asset in current):
                raise
    url = attachment(tag, name)
    for attempt in range(6):
        remote = request(url, missing=True)
        if remote is not None:
            require(digest(remote) == digest(data), "GitCode 同名附件内容不符，未覆盖")
            print(f"匿名回读通过: {name} {len(data)} bytes sha256={digest(data)}")
            return
        time.sleep(5)
    raise UploadInterrupted(f"未能匿名回读 GitCode 附件：{name}")


def remote_commit(host, ref):
    listing = subprocess.check_output(["git", "ls-remote", f"https://{host}/{REPO}.git",
                                       ref, ref + "^{}"], text=True, timeout=45)
    refs = {name: sha for sha, name in (line.split() for line in listing.splitlines())}
    return refs.get(ref + "^{}", refs.get(ref))


def push_ref(source, ref):
    token = os.environ.get("GITCODE_TOKEN")
    require(token, "未配置 GitHub Actions Secret GITCODE_TOKEN")
    auth = base64.b64encode(f"{REPO.split('/')[0]}:{token}".encode()).decode()
    result = subprocess.run(
        ["git", "--config-env=http.https://gitcode.com/.extraHeader=GITCODE_AUTH",
         "-c", "http.followRedirects=false", "push", "--no-follow-tags",
         f"https://gitcode.com/{REPO}.git", f"{source}:{ref}"],
        env={**os.environ, "GIT_TERMINAL_PROMPT": "0", "GITCODE_AUTH": "Authorization: Basic " + auth},
        capture_output=True, text=True, timeout=180)
    if result.returncode:
        reason = result.stderr.replace(auth, "***").replace(token, "***")
        raise SystemExit(f"GitCode 推送 {ref} 失败，检查 Pull 镜像是否关闭以及令牌写权限：{reason[:600]}")


def sync_ref(ref):
    source = "HEAD" if ref == "refs/heads/main" else ref
    expected = subprocess.check_output(["git", "rev-parse", "--verify", source + "^{commit}"], text=True).strip()
    require(remote_commit("github.com", ref) == expected, f"GitHub {ref} 已变化，请重新运行")
    current = remote_commit("gitcode.com", ref)
    if current != expected:
        require(not current or ref == "refs/heads/main", "两站标签指向不同提交，未覆盖")
        push_ref(source, ref)
        for pause in (0, 2, 5, 10):
            time.sleep(pause)
            if remote_commit("gitcode.com", ref) == expected:
                break
        else:
            raise SystemExit(f"GitCode 尚未返回 {ref} 对应提交")
    print(f"GitCode {ref} 已同步至 {expected}", flush=True)
    return expected


def mirror(tag):
    release = github_release(tag)
    ref = f"refs/tags/{tag}"
    target = sync_ref(ref)
    sources = {asset["name"]: asset for asset in release["assets"]}
    manifest = json.loads(MANIFEST.read_bytes())
    require("update.json" in sources and any(asset["browser_download_url"] == manifest["fallbackUrl"]
                                             for asset in sources.values()), "同步时发行附件已改变")
    fields = {"name": release["name"] or tag, "body": release["body"] or ""}
    existing = gitcode(f"/releases/tags/{tag}", missing=True)
    if existing is None:
        existing = gitcode("/releases", method="POST", payload={
            **fields, "tag_name": tag, "release_status": "latest",
        })
    require(existing and existing["tag_name"] == tag, "GitCode 发行版不匹配")
    if existing.get("release_status") != "latest" or any(existing.get(key) != value for key, value in fields.items()):
        gitcode(f"/releases/{tag}", method="PATCH", payload={**fields, "release_status": "latest"})
    assets = existing.get("assets") or []
    data = MANIFEST.read_bytes()
    verify_asset(sources["update.json"], data)
    upload(tag, "update.json", data, assets)
    for name, source in sources.items():
        if name == "update.json":
            continue
        if source["browser_download_url"] == manifest["fallbackUrl"]:
            data = APK.read_bytes()
            require(manifest["sha256"] == digest(data), "同步时 APK 已改变")
        else:
            data = request(source["browser_download_url"])
        verify_asset(source, data)
        upload(tag, name, data, assets)
    require(remote_commit("gitcode.com", ref) == target == remote_commit("github.com", ref), "标签提交不匹配，停止同步")
    github_release(tag)
    latest = json.loads(request(GITCODE + "/releases/latest"))
    require(latest["tag_name"] == tag and not latest.get("prerelease"), "请核对 GitCode 最新正式版状态")
    print(f"同步完成: https://gitcode.com/{REPO}/releases/tag/{tag}")


if __name__ == "__main__":
    if sys.argv[1] == "main":
        sync_ref("refs/heads/main")
        sys.exit(0)
    tag_name = os.environ["RELEASE_TAG"]
    require(re.fullmatch(r"v[0-9]+\.[0-9]+\.[0-9]+", tag_name), "版本标签应为 v主版.次版.修订版")
    try:
        {"prepare": prepare, "mirror": mirror}[sys.argv[1]](tag_name)
    except UploadInterrupted as failure:
        print(failure, flush=True)
        sys.exit(75)
