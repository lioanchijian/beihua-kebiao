#!/usr/bin/env python3
"""只读核验更新通道、下载文件与签名迁移入口。使用 Python 标准库。"""
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import shutil
import socket
import subprocess
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile
from contextlib import contextmanager
from html.parser import HTMLParser

PROJECT = Path(__file__).resolve().parents[2]
HOSTS = ("buctkb.cn", "www.buctkb.cn")
BRIDGE = "beihua-kebiao-1.0.9.19.apk"
LATEST = "beihua-kebiao-latest.apk"
BRIDGE_HASH = "73784221b5bbe8e67406773d83151bd1b4ebe7e12b8a8f8f6dac1aa5864a571d"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def sha(data):
    return hashlib.sha256(data).hexdigest()


class Downloads(HTMLParser):
    def __init__(self, host):
        super().__init__()
        self.base = f"https://{host}/"
        self.links = set()

    def handle_starttag(self, tag, attrs):
        if tag != "a":
            return
        attrs = dict(attrs)
        href = attrs.get("href") or ""
        url = urllib.parse.urljoin(self.base, href)
        if ".apk" in href.lower() or ("btn" in (attrs.get("class") or "").split()
                                     and "/releases/" in href):
            self.links.add(url)


def verify_page(html, host, latest):
    page = Downloads(host)
    page.feed(html)
    page.close()
    allowed = {BRIDGE, LATEST, "beihua-kebiao-" + latest["versionName"] + ".apk"}
    allowed_urls = {f"https://{h}/download/{name}" for h in HOSTS for name in allowed}
    require(page.links <= allowed_urls, f"{host} 页面仍有未核验的 APK 链接")
    paths = {urllib.parse.urlsplit(url).path for url in page.links}
    require({"/download/" + BRIDGE, "/download/" + LATEST} <= paths, f"{host} 官网缺少新旧入口")


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def get(host, path, port=None, expected=200):
    if port:
        url = f"http://127.0.0.1:{port}{path}"
        client = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())
    else:
        url = f"https://{host}{path}"
        client = urllib.request.build_opener(NoRedirect())
    req = urllib.request.Request(url, headers={
        "Host": host, "User-Agent": "okhttp/4.12.0", "Cache-Control": "no-cache"
    })
    try:
        response = client.open(req, timeout=45)
    except urllib.error.HTTPError as err:
        response = err
    with response as r:
        require(r.status == expected, f"{host}{path}: HTTP {r.status}, 预期 {expected}")
        if path.startswith("/version") and expected == 200:
            require(r.headers.get_content_type() == "application/json", f"{path} 不是 JSON")
            require(r.headers.get("Access-Control-Allow-Origin") == "*", f"{path} CORS 缺失")
        if path.startswith("/version") or path.endswith(LATEST):
            cache = r.headers.get("Cache-Control", "")
            require("no-store" in cache and "no-cache" in cache, f"{path} 缓存策略错误")
            require("max-age=" in r.headers.get("Strict-Transport-Security", ""), f"{path} 缺少 HSTS")
        data = r.read(100 * 1024 * 1024 + 1)
        require(len(data) <= 100 * 1024 * 1024, "文件意外超过 100 MiB")
        return data


def metadata(site):
    latest = json.loads((site / "version-latest.json").read_text(encoding="utf-8-sig"))
    bridge = json.loads((site / "version.json").read_text(encoding="utf-8-sig"))
    props = PROJECT / "sources/android-app/app/version.properties"
    if props.is_file():
        values = dict(re.findall(r"^(VERSION_NAME|VERSION_CODE)=(\S+)", props.read_text(encoding="utf-8"), re.M))
        require(int(values["VERSION_CODE"]) == latest["versionCode"] and
                values["VERSION_NAME"] == latest["versionName"], "应用版本与正式清单不符")
    require(latest["versionCode"] >= 115 and latest["versionName"] != bridge["versionName"], "正式版本回退")
    require(bridge["versionCode"] == 109 and bridge["versionName"] == "1.0.9.19"
            and bridge["sha256"] == BRIDGE_HASH, "磁盘上的迁移清单必须保留 109")
    for spec in (latest, bridge):
        require(re.fullmatch("[a-f0-9]{64}", spec["sha256"]), "SHA-256 字段格式错误")
        require(spec.get("forceUpdate") is False, "本次修补不允许强制更新")
    return latest, bridge


def verify_routes(port, latest, bridge):
    for host in HOSTS:
        standard = get(host, "/version-latest.json", port)
        compat = get(host, "/version.json", port)
        require(standard == compat and json.loads(compat) == latest, f"{host} 新旧入口不一致")
        require(get(host, "/version.json?check=compat", port) == standard, f"{host} 带参数的旧路径异常")
        require(json.loads(get(host, "/version-legacy.json", port)) == bridge, f"{host} 旧签名入口异常")
        verify_page(get(host, "/", port).decode("utf-8"), host, latest)
        print(f"{host}  /version.json = /version-latest.json = {latest['versionCode']}，旧签名入口 109")


def verify_files(site, port, online, latest, bridge):
    for spec in (latest, bridge):
        filename = "beihua-kebiao-" + spec["versionName"] + ".apk"
        names = {filename} if spec == bridge else {filename, LATEST}
        urls = {spec["downloadUrl"], *(s["url"] for s in spec["downloadSources"])}
        require({urllib.parse.urlsplit(u).netloc for u in urls} == set(HOSTS), "更新清单缺少主备站点或含额外来源")
        expected = {f"https://{host}/download/{name}" for host in HOSTS for name in names}
        require(urls <= expected, "下载源或文件名不符")
        for url in sorted(expected):
            parts = urllib.parse.urlsplit(url)
            if online or port:
                payload = get(parts.netloc, parts.path, port)
            else:
                payload = (site / parts.path.lstrip("/")).read_bytes()
            require(sha(payload) == spec["sha256"], f"{url} 安装包与清单校验值不同")
            print(f"{url}  SHA-256 OK")
        with zipfile.ZipFile(io.BytesIO(payload)) as apk:
            require("AndroidManifest.xml" in apk.namelist(), "不是 Android 安装包")
            dex = b"".join(apk.read(k) for k in apk.namelist() if re.fullmatch(r"classes\d*\.dex", k))
            require(b"https://buctkb.cn/version-latest.json" in dex, f"{filename} 缺少正式更新入口")
            require(b"getSigningCertificateHistory" in dex, f"{filename} 需检查签名轮换支持")


def verify_github(latest):
    # 直接校验用户实际下载的文件，避免匿名 API 限流、旧资产缺少 digest 等情况。
    version = latest["versionName"]
    require(re.fullmatch(r"\d+(?:\.\d+){3}", version), "版本名格式错误")
    url = ("https://github.com/lioanchijian/beihua-kebiao/releases/download/"
           f"v{version}/beihua-kebiao-{version}.apk")
    with urllib.request.urlopen(url, timeout=45) as r:
        require(r.status == 200 and r.url.startswith("https://"), "GitHub 下载失败")
        payload = r.read(100 * 1024 * 1024 + 1)
        require(len(payload) <= 100 * 1024 * 1024, "GitHub 安装包意外超过 100 MiB")
    digest = sha(payload)
    require(digest == latest["sha256"],
            f"GitHub Release SHA-256 为 {digest}，与官网清单不同，不能将它作为同一包的镜像")
    print("GitHub Release SHA-256 OK")


@contextmanager
def local_nginx(binary, site):
    """在独立临时目录中运行真实 Nginx，不碰系统配置、网站文件或运行中的服务。"""
    executable = str(Path(binary).resolve())
    with tempfile.TemporaryDirectory(prefix="buct-route-") as tmp:
        prefix = Path(tmp)
        (prefix / "logs").mkdir()
        root = prefix / "www"
        root.mkdir()
        for name in ("version.json", "version-latest.json", "index.html"):
            shutil.copyfile(site / name, root / name)
        (root / "download").symlink_to((site / "download").resolve(), target_is_directory=True)
        with socket.socket() as probe:
            probe.bind(("127.0.0.1", 0))
            port = probe.getsockname()[1]
        routes = Path(__file__).with_name("nginx-version-cache.conf").read_text(encoding="utf-8")
        config = prefix / "test.conf"
        config.write_text(f"""
daemon off;
master_process off;
pid {prefix}/nginx.pid;
error_log stderr crit;
events {{ worker_connections 64; }}
http {{
    access_log off;
    client_body_temp_path {prefix}/body;
    proxy_temp_path {prefix}/proxy;
    fastcgi_temp_path {prefix}/fcgi;
    uwsgi_temp_path {prefix}/uwsgi;
    scgi_temp_path {prefix}/scgi;
    server {{
        listen 127.0.0.1:{port};
        server_name buctkb.cn www.buctkb.cn;
        root {root};
        location / {{ try_files $uri $uri/ =404; }}
        {routes}
        location /download/ {{ add_header Cache-Control "public, max-age=3600"; }}
    }}
}}
""", encoding="utf-8")
        cmd = [executable, "-p", tmp + "/", "-c", str(config), "-e", "stderr"]
        subprocess.run(cmd + ["-t"], check=True)
        proc = subprocess.Popen(cmd)
        try:
            for _ in range(60):
                require(proc.poll() is None, "Nginx 提前退出")
                try:
                    with socket.create_connection(("127.0.0.1", port), timeout=.2):
                        break
                except OSError:
                    time.sleep(.05)
            yield port, root
        finally:
            if proc.poll() is None:
                proc.terminate()
            proc.wait(timeout=10)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--site", type=Path, default=PROJECT / "website", help="含下载包和两份清单的目录")
    target = parser.add_mutually_exclusive_group()
    target.add_argument("--online", action="store_true", help="通过 HTTPS 检查主站和备用站")
    target.add_argument("--nginx", type=Path, help="在 Linux 中用指定的 Nginx 可执行文件验证路由")
    parser.add_argument("--github", action="store_true", help="另行核对 GitHub Release，未同步时以非零状态退出")
    args = parser.parse_args()
    latest, bridge = metadata(args.site)
    if args.nginx:
        with local_nginx(args.nginx, args.site) as (port, root):
            verify_routes(port, latest, bridge)
            verify_files(args.site, port, False, latest, bridge)
            # 发布途中某一份清单缺失时，不应误报最新或串用另一份。
            (root / "version-latest.json").rename(root / "missing.json")
            for path in ("/version.json", "/version-latest.json"):
                get(HOSTS[0], path, port, 503)
            require(json.loads(get(HOSTS[0], "/version-legacy.json", port)) == bridge, "桥接入口依赖正式清单")
            (root / "missing.json").rename(root / "version-latest.json")
            (root / "version.json").rename(root / "missing.json")
            get(HOSTS[0], "/version-legacy.json", port, 404)
            require(json.loads(get(HOSTS[0], "/version.json", port)) == latest, "正式入口依赖旧文件")
            print("缺失清单隔离检查通过")
    else:
        if args.online:
            verify_routes(None, latest, bridge)
        else:
            verify_page((args.site / "index.html").read_text(encoding="utf-8"), HOSTS[0], latest)
        verify_files(args.site, None, args.online, latest, bridge)
    if args.github:
        verify_github(latest)
    print("全部选定的检查已通过")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, zipfile.BadZipFile, subprocess.CalledProcessError) as err:
        raise SystemExit(f"核验未通过：{err}")
