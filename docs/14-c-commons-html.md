# 14 · Commons HTML 模式（公开页面爬取）

日期：2026-12-18。需求：C 的 Commons 图源改为 HTML 爬取，不再走 `api.php` / `rest.php`。
本次在保留原 API 路径的同时，新增了 HTML 适配器，并把 Commons 后端默认模式切到 HTML。

## 1. 抓取目标

- 搜索页：`https://commons.wikimedia.org/wiki/Special:MediaSearch?search=...&type=image`
  - 页面内嵌 `RLCONF` 的 `sdmsInitialSearchResults` 数据；解析文件标题、搜索片段、
    `imageinfo`（尺寸、MIME、缩略图、原图、来源页 URL）。
- 文件页：`https://commons.wikimedia.org/wiki/File:...`
  - 解析渲染后的许可模板：
    - `span.licensetpl_short`（如 `CC BY-SA 3.0`）
    - `span.licensetpl_link`（许可链接）
    - `td#fileinfotpl_aut`（作者）
    - `td#fileinfotpl_src`（来源）
    - `a[href^="/wiki/Category:"]`（分类）

HTML 模式**不调用** `api.php`、`rest.php`、`imageinfo` 等接口；它只请求
`commons.wikimedia.org` 的公开 HTML 页面和 `thumb.wikimedia.org` / `upload.wikimedia.org`
的图片地址。

## 2. 实现

- `services/worker/portraitcoach_worker/sources/wikimedia_html.py`
  - `WikimediaCommonsHtmlSource`：继承原 Commons 适配器的限速、媒体下载和权限结构；
    重写搜索流程为 HTML 抓取。
  - 解析 `Special:MediaSearch` 的 `RLCONF` 内嵌数据；如果页面返回
    `hasApiError=true` 且消息包含 `too busy`，返回 `rate_limited` /
    `PROVIDER_RATE_LIMITED`，不绕过、不轮换身份。
  - 逐页读取文件页，解析许可、作者、分类；单个文件页失败不会阻塞其他候选。
  - 每个查询默认最多取 20 个搜索结果；每次 `search()` 最多读取 8 个文件页，避免
    一次任务发出过多请求。
  - 图片地址：预览优先 500px 缩略图；媒体优先 1280px 缩略图。原图宽度不超过 1280 时
    直接用原图，避免 Wikimedia 拒绝“缩略图宽度不小于原图”的请求。
- `services/worker/portraitcoach_worker/backend.py`
  - `create_backend` 读取 `PORTRAITCOACH_COMMONS_MODE`：
    - 默认 `html`
    - `api` 使用原来的 REST + imageinfo 适配器
  - 默认请求间隔仍为 1 秒、每组最多 3 条查询；这两项对 HTML 模式同样生效。
- `scripts/start-search-api.ps1`
  - 默认以 HTML 模式启动；可传 `-CommonsMode api` 切回 API。

## 3. 权限和媒体

HTML 模式沿用 `rights.py` 的保守映射：

- CC0 / Public domain、CC BY、CC BY-SA 仍按原规则判断可下载/可衍生；
- NC、ND、GFDL、未知或缺失许可不会成为可生成轮廓的候选；
- 媒体仍只对允许下载且允许衍生的候选下载，校验 JPEG/PNG 和 5.5MB 上限后写入
  `media_key`；
- 不新增账号、不伪装浏览器登录、不使用 cookie、不绕过访问限制。

HTML 文件页的许可来自模板渲染结果，可能比 API 的 `extmetadata` 更脆（模板改版会影响
解析）；遇到无法识别的许可会保守跳过。

## 4. 配置

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `PORTRAITCOACH_COMMONS_MODE` | `html` | `html` 为公开 HTML 页面抓取；`api` 为原 REST/imageinfo 适配器 |
| `PORTRAITCOACH_COMMONS_HTML_MAX_FILE_PAGES` | `8` | 每次搜索最多读取多少个文件页 |
| `PORTRAITCOACH_COMMONS_MAX_QUERIES` | `3` | 每个分组最多发出的查询数 |
| `PORTRAITCOACH_COMMONS_REQUEST_INTERVAL` | `1.0` | 两次请求最小间隔秒数 |
| `PORTRAITCOACH_WIKIMEDIA_USER_AGENT` | 项目默认 UA | 建议包含可联系的项目/团队标识 |

启动：

```powershell
cd E:\mycodes\PortraitCoach\PortraitCoach
powershell -ExecutionPolicy Bypass -File .\scripts\start-search-api.ps1

# 切回 API 模式
powershell -ExecutionPolicy Bypass -File .\scripts\start-search-api.ps1 -CommonsMode api
```

直接用 CLI 时：

```powershell
$env:PORTRAITCOACH_COMMONS_MODE = 'html'   # 或 api
python -m portraitcoach_worker "乌镇两日。第一天西栅河边拍全身，第二天东栅巷道拍半身。"
```

## 5. 当前验证

- 离线测试：worker 66 passed，2 skipped；其中新增解析测试覆盖：
  - MediaSearch 内嵌数据和排序；
  - 大图 1280px 缩略图、小图直接使用原图；
  - 文件页许可、作者、分类解析；
  - 不请求 `api.php` / `rest.php`；
  - 搜索 `too busy` 映射为 `rate_limited`；
  - 文件页失败、空结果、工厂默认 HTML / 切换 API。
- 已用真实 Commons 文件页验证解析结果，例如
  `File:Wuzhen Xizha 2009-15.jpg` 解析出 `CC BY-SA 3.0`、作者 `Gerbil`、分类等。
- 2026-12-18 实际运行：HTML 模式成功返回 `Wuzhen Xizha 2009-15.jpg`
  （`CC BY-SA 3.0`，作者 `Gerbil`，地点 `matched`）；同一次运行中另一个分组的搜索页返回
  `Search is currently too busy. Please try again later.`，最终 source 状态为
  `partial` / `PROVIDER_RATE_LIMITED`。因此 HTML 模式已有真实端到端候选，但 Wikimedia
  搜索集群繁忙时会退化为部分结果，尚未稳定跑完两套验收行程。同期 REST API 搜索可以返回
  结果。这不是 HTML 解析器异常；需要稳定时可用 `-CommonsMode api` 切回 API 适配器。
- 真实媒体下载已验证：1280px 的 `Wuzhen Xizha 2009-15.jpg` 为 458,538 字节，正常通过
  JPEG 校验并写入内容寻址的 `media_key`。
- 如果组员网络无法访问 `commons.wikimedia.org`，HTML 模式同样无法工作；HTML 不能解决
  网络可达性问题。

## 6. 和 API 模式的选择

| 维度 | HTML 模式 | API 模式 |
|---|---|---|
| 是否 API Key | 不需要 | 不需要 |
| 数据来源 | 公开 MediaSearch + 文件页模板 | REST 搜索 + imageinfo |
| 许可/作者完整性 | 依赖 HTML 模板解析，较脆 | 结构化字段，较完整 |
| 每候选请求数 | 约 1 个文件页 | 批量 imageinfo，更少 |
| 当前可用性 | MediaSearch 可能 `too busy` | 当前可返回结果 |
| 建议 | 满足必须 HTML 抓取的要求 | 需要稳定时切回 |

默认已切到 HTML 以符合本次要求；API 代码保留，可随时切换。
