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
