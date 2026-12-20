# PortraitCoach 业务 API

这是 A 的首批实现。包含内测会话、图源能力查询、搜索任务提交/轮询/取消、结果分页、参考图交接和删除。拍摄和端侧轮廓在 Android，Seedream 网关在相邻的 `sketch-api`。真实图片搜索由 C 接入。

## 本机联调

在项目根目录用 Python 3.12 执行：

```powershell
python -m pip install -r services/api/requirements.txt
.\scripts\start-business-api.ps1
```

脚本只监听 `127.0.0.1`。在 [本机 Swagger UI](http://127.0.0.1:8000/docs) 用终端打印的本次凭据授权 `PilotBearer`，执行 `POST /v1/sessions`，再把返回的 `access_token` 填到 `SessionBearer`。如需用 Android USB 联调，先用 `adb reverse tcp:8000 tcp:8000`。模拟凭据和签名在脚本重启时重新生成。SQLite 中已存在的任务仍按同一个 `demo` 身份读取，但须重新登录和取新媒体链接。

| 顺序 | 请求 |
|---|---|
| 1 | `POST /v1/sessions`，Bearer 用内测凭据 |
| 2 | `POST /v1/search-jobs`，Bearer 换成会话令牌，设置 `Idempotency-Key: demo-search-1`，JSON 为 `{"itinerary_text":"乌镇两日，西栅河边与东栅巷道。"}` |
| 3 | 轮询回执的 `status_url`。完成后读取 `result_url`，得到按日分组的候选图 |
| 4 | `POST /v1/references`，换一个幂等键，JSON 为 `{"source_type":"candidate","image_id":"<候选 ID>"}` |
| 5 | 打开返回的 `media.url` 获取模拟 PNG。这个地址带短时签名，下载时不传会话令牌 |

输入以 `联调:部分成功`、`联调:无结果` 或 `联调:来源失败` 开头，可以复现对应状态。普通输入得到两组固定候选。PNG 是纯色占位图，可用于验证下载与 UI 状态。B 验证人物轮廓时使用已有的本地人像。

## C 的接入点

在服务的 Python 模块路径中提供工厂函数 `create_backend(settings)`，设置 `PORTRAITCOACH_SEARCH_BACKEND=your_module:create_backend`，关闭 `PORTRAITCOACH_DEMO`。函数返回实现 [SearchBackend](portraitcoach_api/search.py) 的对象：

- `capabilities()` 返回来源列表与开关。客户端只从业务 API 读取，不持有供应商密钥。
- `search(query, *, deadline)` 接收 [SearchRequest](portraitcoach_api/schemas.py) 和 UTC 秒级截止时间，返回 `SearchBatch`。提供分组、候选、逐来源状态。A 分配候选 ID、负责分页。返回部分成功或空结果使用对应的 `outcome`，全部不可用且没有回退时抛 `SearchUnavailable`。
- 调用第三方时从行程中抽取地点和拍摄偏好，设置每个来源的超时。超过租约的结果不会发布。最多 50 个分组、200 张图。提供 HTTPS 来源地址。每张图注明预览、下载、衍生许可，以及地点证据。没有确证时使用 `similar_scene` 或 `unknown`。
- 将允许下发并生成轮廓的图片完成格式和尺寸校验后，以唯一文件名原子写入 `settings.media_dir`，再把文件名填到 `media_key`。支持 JPEG 和 PNG，最大 5.5 MB。图源与 Worker 使用同一个私有媒体目录。仅有链接或媒体尚未就绪的候选可用于浏览，业务 API 不从调用方传入的网址下载文件。

## 外部灵感后端代理（0.20）

- `POST /v1/inspiration/search`：需要匿名安装会话；请求 `{"keyword":"乌镇西栅 全身","platforms":["xiaohongshu","douyin"]}`。后端复用 `portraitcoach_worker.social_crawler` 的公开索引解析，带两档查询变体、超时/429/5xx 有限重试、进程内短时缓存和 1 小时内上次成功结果回退。返回条目始终 `review_only=true`、`training_allowed=false`，作者缺失时 `author_display="见原帖"`。
- `GET /v1/inspiration/preview?ticket=...`：签名短时预览代理（不要求会话，ticket 30 分钟过期，仅代理白名单公开缩略图）。
- 关键环境变量：`PORTRAITCOACH_INSPIRATION_TIMEOUT`(7s)、`PORTRAITCOACH_INSPIRATION_INTERVAL`(0.6s)、`PORTRAITCOACH_INSPIRATION_CACHE_TTL`(600s)、`PORTRAITCOACH_INSPIRATION_BUDGET`(14s)、`PORTRAITCOACH_INSPIRATION_STALE_TTL`(3600s)。无需新增第三方密钥。
- 部署：Docker 镜像已复制 `services/api/portraitcoach_api` 与 `services/worker/portraitcoach_worker`；更新后需 `docker compose up -d --build`（或重启本机 `start-search-api.ps1`）。Android 0.20 会优先调用该接口，旧服务器返回 404 时回退直连公开索引。
- 详细行为与验证见 [17 · 外部灵感后端代理、手机文件导入与多人构图框架](../../docs/17-inspiration-backend-and-multiperson.md)。

## 配置与测试

| 环境变量 | 用途 |
|---|---|
| `PORTRAITCOACH_PILOT_KEYS` | JSON 对象，键是稳定内测身份，值是至少 32 字符的独立随机凭据。删除身份或轮换凭据并重启可撤销旧会话 |
| `PORTRAITCOACH_SIGNING_KEY` | 至少 32 字节的独立随机密钥，多进程共用，签署结果游标和媒体链接 |
| `PORTRAITCOACH_DATABASE_URL` | 默认文件 SQLite。PostgreSQL 使用 `postgresql+psycopg://…`，安装 `requirements-postgres.txt` |
| `PORTRAITCOACH_MEDIA_DIR` | 私有媒体目录。Worker 和 API 需要访问同一目录 |
| `PORTRAITCOACH_PUBLIC_BASE_URL` | 返回媒体链接用的实际 HTTPS 域名，本机允许 HTTP 回环 |
| `PORTRAITCOACH_INLINE_WORKER` | 默认 `1` 在 API 进程运行 Worker。独立运行时置 `0`，从服务目录运行 `python -m portraitcoach_api.worker` |

开发启动会创建初始表。本地 SQLite 模式已验证，PostgreSQL 和预发环境仍需部署测试。在预发先启动 API 初始化数据库，再启动 Worker。反向代理需限制请求体、连接速率和超时，访问日志避开 `Authorization` 和媒体签名查询参数。数据库中只保存会话令牌摘要。搜索任务终止时清除原行程文本，结果默认 24 小时后不可读。参考图删除会立即撤销下载，Worker 清理引用记录，来源图库的共享文件由图库自身管理。

```powershell
python -m pip install -r services/api/requirements-dev.txt
Push-Location services/api
python -m pytest -q
Pop-Location
```

接口来源为 [项目 OpenAPI 契约](../../contracts/portraitcoach.v1.openapi.yaml)。数据库锁的设计使用 [SQLAlchemy 行锁](https://docs.sqlalchemy.org/en/20/core/selectable.html#sqlalchemy.sql.expression.GenerativeSelect.with_for_update)。
