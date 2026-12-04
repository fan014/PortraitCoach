# 火山引擎 Seedream 5.0 Flash 手绘结构服务

这一服务实现实际的 `样图 → Seedream 5.0 Flash 图像编辑 → 简洁手绘 PNG → 主体结构线` 流程。Android 不持有 火山方舟 API Key。服务默认不运行，仓库没有附带账号密钥，也没有用真实 火山方舟 请求验收画面质量。

## 本机启动（Windows / USB 调试）

1. Python 3.11+，安装 `requirements.txt`（本机 Codex Python 已有 Pillow）。
2. 在仓库根目录运行：

   ```powershell
   .\scripts\start-sketch-api.ps1 -ModelName doubao-seedream-5-0-flash-260915
   ```

   脚本会隐藏输入 火山方舟 API Key 和你自选的后端访问令牌，不写入文件。默认模型为 `doubao-seedream-5-0-flash-260915`；若方舟要求使用推理接入点，可用 `-ModelName ep-你的接入点ID`，该接入点应绑定 Seedream 5.0 Flash。默认上游地址为 `https://ark.cn-beijing.volces.com/api/v3/images/generations`。
3. 手机开启 USB 调试，在另一终端运行：

   ```powershell
   $env:ANDROID_USER_HOME = Join-Path $env:USERPROFILE '.android'
   & D:\android-toolchain\sdk\platform-tools\adb.exe reverse tcp:8787 tcp:8787
   ```

4. App → 拍摄设置 → 配置 Seedream 手绘接口：地址填写 `http://127.0.0.1:8787/v1/sketch`，令牌填写步骤 2 自选的后端访问令牌（不是 火山方舟 API Key）。访问令牌不写入手机磁盘，重新打开相机页面可能需要重填。
5. 导入样图，裁掉截图 UI，点“上传并生成 AI 手绘”。切换“原图 / AI 手绘 / 结构线”检查人物位置与动作，满意后点“应用 AI 结构”。修改裁剪会清空当前 AI 结果。失败不会替换现有模板，也不会自动重试产生额外调用。

本机服务默认绑定 127.0.0.1，USB 断开后不可访问。部署到服务器时通过 HTTPS 反向代理暴露 `/v1/sketch`，把该完整地址填入 App；不支持向外部 HTTP 地址传图片/令牌。`http.server` 适合开发验证，公开服务需由部署方管理认证、限流、并发和请求超时。不要把访问令牌或服务商密钥放进 URL。

## 环境变量

- `ARK_API_KEY`：火山方舟 API Key，仅服务器进程。
- `SEEDREAM_MODEL`：模型名称或绑定 Flash 的接入点 ID；默认 `doubao-seedream-5-0-flash-260915`。
- `SEEDREAM_API_URL`：默认 火山方舟 `/api/v3/images/generations`，需要 HTTPS。
- `SKETCH_APP_TOKEN`：App 到本服务的访问令牌。
- `SKETCH_HOST` / `SKETCH_PORT`：默认 127.0.0.1 / 8787。

也可以用自己的 Python 运行 `server.py`；缺少 ARK_API_KEY 或 SKETCH_APP_TOKEN 时拒绝启动。脚本不自动安装依赖、不部署公网、不自动调用付费接口。

## 协议

`POST /v1/sketch`，`Authorization: Bearer <后端令牌>`，`Content-Type: application/json`：

```json
{"version":1,"image_base64":"裁剪后JPEG或PNG的base64"}
```

响应：

```json
{
  "version":1,
  "sketch_base64":"白底黑线PNG的base64",
  "source_width":768,
  "source_height":1024,
  "person_lines":[{"points":[{"x":0.4,"y":0.3},{"x":0.5,"y":0.4}],"closed":false,"detail":false}]
}
```

坐标相对于裁剪后的完整照片，范围 0–1；App 校验比例、路径数量、点数量和图片尺寸。错误返回 401/413/422/429/502/503/504 与简短 `error`，不会返回服务商原始错误、密钥或图片内容。App 不追随重定向；服务不下载模型返回的任意 URL，只接收 `b64_json`。

## 处理和实际限制

- 源图等比例放入 1024×1024 白色画布。模型要求保持位置/姿势/比例，生成后撤去同样的留白，避免裁剪坐标漂移。
- 提示词保留人物、发型外沿、衣领、袖口、裤腿分隔和手持物；去除背景、碎皱纹、阴影、纹理和截图文字。脸部留白。
- 后端通过 JSON POST 调用方舟 images/generations：参考图使用 PNG data URL，固定 `size=1024x1024`、`response_format=b64_json`、`output_format=png`、`watermark=false`。Flash 单次返回一张图，不发送 n、组图或流式参数。
- PNG 中的纯黑线经细化、连通追踪、轻度平滑转为路径；不是对原始照片运行边缘检测。过暗、空白、过度破碎或尺寸错误的输出会拒绝。
- 所有 AI 结构线统一遵循用户选择的虚线/实线/点线、粗细与不透明度；手动补线的细节开关独立控制。生成 PNG 仅供本次预览，确认后 App 保存结构路径与来源标记。
- 模型可能改变人物动作/位置，提示词不能保证精确复刻。必须对照原图确认；本轮未做真实模型质量测试。没有自动建筑结构生成，原有手动景物描线仍可用。
- 请求可能持续数分钟。App 取消后不应用结果，但无法保证已经开始的服务商生成任务被取消或不计费。
- 服务不会将原图、生成图或请求体写入文件，也不记录 HTTP 请求内容；图片仍会发送到 火山方舟，遵循配置账号对应的服务条款。

## 验证

```powershell
python -m unittest discover -s services/sketch-api -v
```

测试使用人工构造的线稿和模拟服务商响应，覆盖请求鉴权、图像编辑请求格式、等比例留白恢复、闭合结构、无效图拒绝。通过测试不代表真实模型输出已经验收。

创建 Key：[火山方舟 API Key 管理](https://ark.volcengine.com/region:cn-beijing/apikey)。账号需开通对应模型并具备可用额度；App 里填的是本项目 `/v1/sketch` 地址，不能直接填方舟上游地址。

图像编辑接口依据：[火山方舟 官方图像生成与编辑文档](https://docs.volcengine.com/docs/ark/image-generation-api?lang=zh)。
