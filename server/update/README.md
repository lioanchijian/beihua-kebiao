# 北化课表更新服务与旧版兼容

当前正式版为 1.0.9.26（116），2026-12-28 发布，非强制更新。旧版兼容路由见[1.0.9.25 发布与事故复盘](../../docs/1.0.9.25-发布记录.md)。

## 先区分公网地址和磁盘文件

官网 `buctkb.cn` 和 `www.buctkb.cn` 使用同一套规则，站点目录为 `/var/www/beihua`。

| 公网 GET | Nginx 读取的文件 | 当前结果 | 缺文件时 |
| --- | --- | --- | --- |
| `/version.json` | 内部转到 `/version-latest.json` | 正式版 116 | 503 |
| `/version-latest.json` | `version-latest.json` | 正式版 116 | 503 |
| `/version-legacy.json` | `version.json` | 桥接版 109 | 404 |

前两个地址必须直接返回字节相同的 JSON，无 30x。磁盘上的 `website/version.json` 保留桥接包，**不要把它覆盖成正式版，也不要把公网旧地址切回 109**。只用静态文件服务器预览会漏掉 Nginx 的内部转发。

在现有 HTTPS `server` 内合并 [nginx-version-cache.conf](nginx-version-cache.conf)，旧的同名 `location` 应替换掉。线上已内联这些规则，不能重复 include。保留 HTTPS、HSTS、清单跨域读取和禁止缓存策略。不要影响 API、公告和下载目录的其他文件。

## 为什么要保留三个入口

- 1.0.9.22～24 和首发 1.0.9.25 只查 `/version.json`。清单有效就结束检查。旧地址先前返回 109，1.0.9.24 的本地版本是 114，客户端据此提示已经最新。
- 1.0.9.18 与上述版本发出的请求缺少能可靠区分版本的字段。不能根据 IP、User-Agent、缓存或请求先后猜版本。1.0.9.18 及更早用户请先从[官网](https://buctkb.cn/#download)覆盖安装 [1.0.9.19 桥接包](https://buctkb.cn/download/beihua-kebiao-1.0.9.19.apk)，再到设置检查更新。保留原应用和数据。
- 1.0.9.19～21 及官网修正版 1.0.9.25 优先读取 `/version-latest.json`。首发和修正版的 `versionCode` 都是 115。两个版本都可检测到版本码 116。
- GitHub 的 v1.0.9.25 资产与官网修正版哈希不同，在重新核对通过前不列作镜像。

## 每次发版

1. 在实际发布分支核对提交、签名和版本。检查上一版已发布 APK 的更新路径、签名轮换逻辑和本次合并的差异。新包需要让旧用户看到更新时，真实 APK 的 `versionCode` 必须递增。
2. 先本地核验。保留 1.0.9.19 桥接包和磁盘上的 `version.json`。生成新版本直链 APK 与 `beihua-kebiao-latest.apk`，校验它们和正式清单的 SHA-256。发版时优先使用新文件名，避免同名包残留在缓存中。
3. 经授权后备份站点和生效的 Nginx 配置，核对备份可读。先上传并核实安装包，再原子替换 `version-latest.json`，再更新页面。更改 Nginx 时先运行 `nginx -t`，通过后平滑重载。不要整目录覆盖站点。
4. 从公网验主站、备用站的三个入口、页面及每个 APK。上一正式版须实际检查更新并通过 APK 校验，同版本不能弹出升级。老签名设备另走桥接测试。新旧入口、安装包或签名不一致时停止分发，按备份恢复受影响文件。
5. 对照 GitHub 远端提交、标签指向、Release 资产的 SHA-256 与官网。只在校验通过且有发布授权时启用对应镜像。版本名、文件名、字节数相同不足以证明文件相同。

## 在工程根目录验证

需要 Python 3 和 `website/` 下的首页、两份清单。离线与本地 Nginx 检查还需要把受信任的正式版、latest 和 1.0.9.19 APK 放在 `website/download/`，这些包可能不在 Git 中。

```sh
# 静态文件和包内容
python -X utf8 server/update/verify_updates.py
# Linux 或 WSL 内用临时站点测真实 Nginx，包含清单缺失时的行为
python3 server/update/verify_updates.py --nginx /usr/sbin/nginx
# 公网只读检查，包含带参数的旧路径、下载和哈希
python -X utf8 server/update/verify_updates.py --online
# 启用 GitHub 下载前单独核对 Release 资产。历史版本 1.0.9.25 的首发包和官网修正版不同
python -X utf8 server/update/verify_updates.py --github
```

脚本检查 APK 中的更新路径和签名轮换相关字符串。上线前还要用 `apksigner verify` 核验签名，并在隔离设备上测试覆盖安装。校验脚本不上传、不修改正式服务器。
