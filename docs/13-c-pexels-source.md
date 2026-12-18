# 13 · C 备用来源：Pexels 官方 API（人像，国际源）

日期：2026-12-18。目的：增加一个真正有人像的官方图源，避免把高德 POI 照片误当人像参考。
Pexels 不是国内服务，**不能承诺中国大陆网络稳定可用**；本节单独记录当前实测和回退方式。

## 1. 国内可用性（先看这里）

当前开发网络（2026-12-18）实测：

| 目标 | 结果 |
|---|---|
| `https://api.pexels.com/v1/search`，不带 Key | HTTP 401，能建立 TLS 并得到 API 响应，说明当前网络可达 |
| `https://images.pexels.com/photos/220453/pexels-photo-220453.jpeg` | HTTP 200，`image/jpeg`，约 2.67 MB，CDN 可达 |
| `https://www.pexels.com/` | HTTP 403（页面反爬/Cloudflare 风格响应） |
| 注册/申请 API Key | 依赖 Pexels 账号和网站访问；如果页面 403，组员可能无法自助申请 |

因此：

- **Pexels 是国际源，不是“国内源”。** 当前这台机器能访问 API 和图片 CDN，但这不等于中国大陆所有网络都能用。
- 组员启用前必须自己先测 `api.pexels.com`、`images.pexels.com` 是否可达，以及是否能登录 Pexels 申请 Key。
- 如果不可达，不要把它当成 Commons 的替代品；此时继续用当前离线/本地导入，或使用高德 POI 场景图（见 `docs/12-c-amap-poi-source.md`，但高德图不是人像）。
- Pexels 网站 403 不等于 API 不可用（当前 API 是通的），但 Key 申请可能需要在浏览器/其他网络完成。

## 2. 接口和许可

- 官方 API 文档：https://www.pexels.com/api/documentation/
- 官方许可：https://www.pexels.com/license/
- 请求：`GET https://api.pexels.com/v1/search`，`Authorization: <API Key>`。
- 返回：`photos[].url`（来源页）、`photographer`、`alt`、
  `src.{original,large2x,large,medium,portrait,landscape,tiny}`。
- 许可要点：Pexels 照片可以免费使用、可以修改，不强制署名；禁止出售未经修改的副本、
  禁止暗示图中人物/品牌背书等。API 和许可条款仍需团队在正式使用前复核。

## 3. 实现

- `services/worker/portraitcoach_worker/sources/pexels.py`
  - `PexelsSource`：API Key 鉴权、按查询词调用搜索、解析照片、按 `large2x → large → original`
    尝试下载、调用图片校验和内容寻址写入。
  - 无 Key 时 `capabilities()` 为 `disabled`，不发起网络请求。
  - 缓存下载只针对允许的 Pexels 图片主机和 5.5 MB 上限；云端处理不开启。
- `services/worker/portraitcoach_worker/pexels_backend.py`
  - `PexelsBackend`：复用行程解析和查询词；只使用有人像意图的查询词和降级词；跨分组按
    Pexels photo ID 去重；每个分组最多取 6 张、最多下载 4 张到共享媒体目录。
  - 权限按 Pexels 许可映射：`status=verified`、`license_code=PEXELS`、
    `download_allowed=true`、`derivation_allowed=true`、`cloud_processing_allowed=false`，
    因此满足 A/B 的 reference 条件（但云端手绘仍关闭）。
  - 地点证据：Pexels 没有结构化地点字段，仍只从 `alt` 和来源页 URL 找地名证据；大多数
    结果会标为 `similar_scene`，不能假装是乌镇/西湖精确地点照片。
- `services/worker/portraitcoach_worker/pexels_probe.py`
  - 独立探测 CLI，可 `--download-dir` 下载 2–3 张校验后的照片做目视确认。
- `scripts/start-pexels-api.ps1`
  - 用 Pexels 后端启动业务 API，要求环境变量中有 Pexels Key。

## 4. 运行和切换

```powershell
cd E:\mycodes\PortraitCoach\PortraitCoach
$env:PYTHONPATH = "$PWD\services\worker;$PWD\services\api"
$env:PORTRAITCOACH_PEXELS_KEY = "你的 Pexels API Key"

# 先探测搜索和 CDN
python -m portraitcoach_worker.pexels_probe "Wuzhen people" --max-photos 3 `
  --download-dir .data/pexels-probe

# 启动 Pexels 后端的业务 API
powershell -ExecutionPolicy Bypass -File .\scripts\start-pexels-api.ps1
```

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `PORTRAITCOACH_PEXELS_KEY` | 空 | Pexels API Key；缺失则来源 disabled |
| `PEXELS_API_KEY` | 空 | Pexels Key 的备用变量名 |
| `PORTRAITCOACH_SOURCE_PEXELS` | `1` | Pexels 来源总开关 |
| `PORTRAITCOACH_PEXELS_MAX_QUERIES` | `2` | 每个分组每轮最多查询数 |
| `PORTRAITCOACH_PEXELS_MAX_GROUPS` | `8` | 最大分组数 |
| `PORTRAITCOACH_PEXELS_MAX_ITEMS` | `6` | 每个分组最多候选数 |
| `PORTRAITCOACH_PEXELS_MAX_MEDIA` | `4` | 每个分组最多下载媒体数 |
| `PORTRAITCOACH_PEXELS_REQUEST_INTERVAL` | `0.5` | 两次 Pexels 请求最小间隔秒数 |

切换方式仍是独立后端：

```text
Commons: portraitcoach_worker.backend:create_backend
高德:    portraitcoach_worker.amap_backend:create_backend
Pexels:  portraitcoach_worker.pexels_backend:create_backend
```

目前没有把 Commons + Pexels 合并成同一 API 内的多来源后端；用哪个启动脚本就加载哪个后端。

## 5. 当前验证与限制

- worker 离线测试 81 项通过，包括 Pexels 无 Key、成功解析、401/429、空结果、媒体下载、
  verified 权限映射、分组、降级、去重和工厂环境变量。
- 业务 API capabilities 已用 `PORTRAITCOACH_SEARCH_BACKEND=...pexels_backend:create_backend`
  验证：无 Key 时 `pexels/disabled`，设置测试 Key 时 `pexels/enabled`（尚未做真实照片请求）。
- **尚未用有效 Pexels Key 做真实 API 请求**；需要团队提供 Key 后再做 2–3 张人像的 CDN 下载
  验证。
- Pexels 是国际图库，地点覆盖不等于 commons 的地方志；主要价值是“能找到人像和姿势参考”，
  精确景点证据仍只能依赖文字线索或 Commons。
