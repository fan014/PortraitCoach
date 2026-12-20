# 12 · C 备用来源：高德 POI 2.0 官方图片接口

日期：2026-12-18。背景：部分组员的网络无法访问 Wikimedia Commons，需要一个国内可达的
官方图片来源作为场景/景点参考。这里没有写网页爬虫，也没有绕过登录、验证码或访问限制；
只接入高德开放平台的公开 Web 服务接口。

## 1. 接口

- 官方文档：[搜索 POI 2.0](https://lbs.amap.com/api/webservice/guide/api-advanced/newpoisearch)
- 请求：`GET https://restapi.amap.com/v5/place/text`
- 参数：`key`、`keywords`、`show_fields=photos`、`page_size`、`page_num`
- 照片字段：`pois[].photos[].title`、`pois[].photos[].url`
- 站点链接：根据 POI `id` 生成 `https://www.amap.com/ssr/place?id=...`
- Key 类型：**Web 服务 API Key**，不是 Web 端 JS Key；申请入口：
  [创建应用和 Key](https://lbs.amap.com/api/webservice/create-project-and-key)

当前开发网络已验证 `restapi.amap.com` 可达：无 Key 测试收到 HTTP 200 和
`INVALID_USER_KEY / 10001`，说明网络正常，只缺有效 Key。**尚未取得有效 Key，所以真实照片
还没有完成抓取验证。**

## 2. 实现

- `services/worker/portraitcoach_worker/sources/amap.py`
  - `AmapPoiSource`：调用官方接口、解析 POI 和照片 URL、限流/超时/API 错误。
  - 没有 Key 时 `capabilities()` 返回 `disabled`，不发起请求，不伪造照片。
  - `media_fetch=False`；照片只作为预览/来源链接。
- `services/worker/portraitcoach_worker/amap_backend.py`
  - `AmapPoiBackend`：复用行程解析，按分组的 `地点` 生成关键字（例如“乌镇 西栅”），
    每个分组最多取 `PORTRAITCOACH_AMAP_MAX_PHOTOS` 张照片（默认 3）。
  - 输出 `SearchBatch`，每项 `rights.status=link_only` 且：
    - `preview_allowed=true`：可以展示缩略图；
    - `link_allowed=true`：可以跳转来源；
    - `download_allowed=false`、`derivation_allowed=false`、
      `cloud_processing_allowed=false`：**不能创建 reference，不能直接交给 B 生成轮廓**。
  - 通过 `PORTRAITCOACH_SEARCH_BACKEND=portraitcoach_worker.amap_backend:create_backend`
    启用；它是独立后端，暂不与 Commons 合并。
- `services/worker/portraitcoach_worker/amap_probe.py`
  - 独立探测脚本，适合“先测两三张”，不要求启动 API。
- `scripts/start-amap-api.ps1`
  - 以高德后端启动业务 API；会读取 `PORTRAITCOACH_AMAP_KEY` 或 `AMAP_KEY`。

## 3. 配置和运行

在仓库根目录：

```powershell
$env:PYTHONPATH = "$PWD\services\worker;$PWD\services\api"
$env:PORTRAITCOACH_AMAP_KEY = "你的高德 Web 服务 Key"

# 只看官方接口返回的照片
python -m portraitcoach_worker.amap_probe "乌镇 西栅" --max-photos 3 --page-size 5

# 启动业务 API（使用 AMap 后端）
powershell -ExecutionPolicy Bypass -File .\scripts\start-amap-api.ps1
```

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `PORTRAITCOACH_AMAP_KEY` | 空 | 高德 Web 服务 Key，缺失则来源 disabled |
| `AMAP_KEY` | 空 | 备用变量名，优先级低于 `PORTRAITCOACH_AMAP_KEY` |
| `PORTRAITCOACH_SOURCE_AMAP` | `1` | 来源总开关 |
| `PORTRAITCOACH_AMAP_MAX_PHOTOS` | `3` | 每个分组最多返回照片数 |
| `PORTRAITCOACH_AMAP_REQUEST_INTERVAL` | `0.2` | 两次高德请求最小间隔秒数 |

Key 只通过环境变量传入，不写入仓库、日志或数据库。CLI 和 API 都会沿用 A 的会话、任务、
结果和 reference 流程。

## 4. 限制和风险

- 高德 POI 照片是**景点/场景照片**，不是单人旅行人像模板，不能替代 Commons 的人像参考。
- API 返回照片 URL 不等于已经获得下载、缓存、二次展示或衍生授权；当前按 link/preview
  only 处理。版权、肖像权和高德平台条款需要后续确认。
- 当前是独立后端，尚未做“Commons + AMap 同时查询、按来源合并”的复合后端。
- 没有针对高德照片做人像主体检测；错误码、限流和超时已能通过 `sources` 报告。

## 5. 当前验证状态

- worker 离线测试 71 项通过，覆盖无 Key disabled、成功解析、嵌套照片、`INVALID_USER_KEY`、
  API 限流、超时、空结果、link-only 权限、分组、去重和工厂环境变量。
- 通过业务 API 的 `GET /v1/providers/capabilities` 验证：
  - 没有 `PORTRAITCOACH_AMAP_KEY` 时返回 `amap_poi/disabled`；
  - 设置测试 Key 时返回 `amap_poi/enabled`，且 `derivation_allowed=false`。
- 尚未用真实有效 Key 调用 `/v5/place/text` 取得照片；因此还没有“2–3 张真实照片”的验收
  证据。当前网络对 `restapi.amap.com` 的 TCP/TLS 与 API 响应均正常，缺的只有有效 Key。

## 6. 真实测试依赖

需要团队申请一个高德 Web 服务 Key 后运行 `amap_probe`，检查 2–3 张图片 URL 实际可访问。
完成这一步后，再决定是否把 AMap 与 Commons 合并为一个可切换/可并行的复合来源。
