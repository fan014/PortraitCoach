# 09 · 工程目录与本地迁移

## 规划结构

```text
PortraitCoach/
├── README.md
├── docs/                       产品、架构、算法、内容、接口与研发计划
├── apps/
│   ├── android/                Kotlin + Compose + CameraX
│   ├── ios/                    Swift + SwiftUI + AVFoundation
│   └── content-admin/          模板审核、来源许可与下架工具
├── services/
│   ├── api/                    业务 API 和服务端鉴权
│   └── worker/                 参考解析、索引和可选修图任务
├── packages/
│   ├── template-schema/        版本化模板契约
│   ├── guidance-spec/          跨端一致的规则与测试样例
│   └── model-adapters/         模型供应商抽象
├── contracts/                  后续 OpenAPI / JSON Schema
├── datasets/                   数据集说明和脱敏清单，不提交私人图片
├── infra/                      后续部署、监控和环境配置
├── scripts/                    后续开发与数据验证脚本
└── tests/                      跨模块契约、端到端与设备测试计划
```

Android 目录已建立 M0 原型并生成 Debug APK；其他模块仍为规划占位。实际进度见 [工作日志](WORKLOG.md)。跨端共享的是模板契约、规则定义和测试样例，暂不承诺直接共享 Kotlin/Swift 推理实现。

## 迁移约定

原目录：`C:\Users\10436\Documents\ChatGPT\相机`

目标目录：`D:\Projects\PortraitCoach`

迁移应包含已有 `.git` 和全部文档。目标已存在时不覆盖，应先检查。移动后比较文件数量、相对路径与 SHA-256，确认 Git 可读取。

当前聊天的初始工作目录可能仍指向旧路径；文件迁移不等于桌面应用已自动更新项目配置。后续在 Codex 中打开 D 盘目录继续工作。迁移结果与校验以本次交付消息为准。
