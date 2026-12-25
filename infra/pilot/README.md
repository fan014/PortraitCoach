# A 组内测服务部署

单台 Linux 主机，Docker Compose、Caddy、FastAPI 内联 Worker 和 SQLite。容器只对外发布 80/443，应用的 8000 端口留在容器网络。已有反向代理占用 80/443 时不要启动此代理，先与原站点协调域名与转发。此配置仅用于小规模内测。

1. 准备指向该主机的域名，检查已有服务、剩余内存与磁盘、对外网络和来源可达性。域名与网络未就绪时使用现有 USB 联调方案。
2. 在仓库的 infra/pilot 目录内执行下列命令，为每人生成独立凭据。已有 .env 时脚本拒绝覆盖。通过私密渠道分别发放，不能将文件提交到 Git。

```sh
umask 077
python3 - <<'PY'
from secrets import token_urlsafe
import json
keys = {name: token_urlsafe(32) for name in ("A", "B", "C", "D")}
with open(".env", "x") as f:
    f.write("PILOT_DOMAIN=\n")
    f.write("SIGNING_KEY=" + token_urlsafe(48) + "\n")
    f.write("PILOT_KEYS='" + json.dumps(keys) + "'\n")
PY
```

3. 填写 .env 中的 PILOT_DOMAIN，仅填主机名。确认 Docker Compose 配置可用，再启动服务。

```sh
docker compose config --quiet
docker compose up -d --build
docker compose ps
```

4. 从外网检查 HTTPS 的 /v1/providers/capabilities，未带凭据应返回 401。通过 App 登录后用两份行程验证候选、签名媒体下载和跨账号隔离。服务端日志不记录凭据、签名地址或原始行程。C 新增来源时按其适配器配置注入密钥，分别实测可用性。
5. 打包时向 Gradle 传入 `-PportraitCoachOrigin=https://你的域名`。0.18 客户端使用自动会话。联调前在 .env 设置 PORTRAITCOACH_GUEST_SESSIONS=1 并为会话接口配置入口限流，默认关闭匿名访问。不要将密钥编译到 APK。没有公网环境时默认回环地址适用于 USB 转发。
6. 停止使用 `docker compose stop`，保留数据卷。更新前停写并备份 state 卷和 .env。留意磁盘中的媒体文件，业务结果过期不等于磁盘文件同步回收。

## 切换搜索图源（独立后端二选一）

图源不是自动并存的。先在服务器把仓库更新到最新 main，再在 `infra/pilot/.env` 选择其中一个后端，执行 `docker compose up -d --build` 后生效。

```sh
# Pexels（人像图源，需 Pexels API Key；服务器需能访问 api.pexels.com 和 images.pexels.com）
PORTRAITCOACH_SEARCH_BACKEND=portraitcoach_worker.pexels_backend:create_backend
PORTRAITCOACH_PEXELS_KEY=你的PexelsKey

# 或高德（国内可达，只返回景点/场景照片，不能生成轮廓）
# PORTRAITCOACH_SEARCH_BACKEND=portraitcoach_worker.amap_backend:create_backend
# PORTRAITCOACH_AMAP_KEY=你的高德Web服务Key

# 或 Commons（默认；服务器必须能访问 Wikimedia Commons）
# PORTRAITCOACH_SEARCH_BACKEND=portraitcoach_worker.backend:create_backend
```

切换后用已登录凭据检查 `GET /v1/providers/capabilities`，确认目标 `provider_id` 为 `enabled`；再提交一次搜索验证任务状态。只更新代码但不重新构建镜像时，线上仍会运行旧图源。
