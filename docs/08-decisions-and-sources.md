# 08 · 决策记录与资料

## 1. 默认假设

当前按中国旅行人像、简体中文、成年人单人拍摄、手机后置相机为主设计。项目暂名“拍照搭子”，工程名 PortraitCoach，不代表已完成商标或域名核验。

用户没有指定首发系统、团队、预算、云厂商和商业模式，因此先用 Android 单端原生验证方案，完整保留 iOS 架构。首版优先证明“现场指导有用”，并行验证平台接入。

## 2. 架构决策

| 决策 | 理由 | 重新评估时机 |
|---|---|---|
| 原生相机管线 | 便于控制预览、帧、推理与硬件能力 | 真机验证或双端资源变化 |
| 实时推理端侧 | 降低延迟，支持离线，避免持续传输人像 | 目标设备性能不足 |
| 后端模块化单体 | 便于早期迭代和运维 | 有明确负载或团队边界时 |
| 来源适配器隔离 | 平台权限和数据字段不同 | 新平台获批接入 |
| 规则指导 + 离线语义解析 | 可控延迟、可测试、能解释失败 | 足够数据证明替代方案更优 |
| 非破坏编辑 | 保留原图、便于撤销与复现 | 始终保持 |
| 暂不自训大模型 | 当前首先需要验证产品价值和数据 | 授权数据、评估及商业收益充分时 |

## 3. 开发前需确认的产品事项

这些事项不阻碍本次文档交付，但会影响排期：首批用户 Android/iPhone 比例；开发人数和预算；是否已有摄影师授权内容；优先旅行目的地；是否必须首发自动平台搜索；对照片云处理的接受程度。

若必须首发支持小红书/抖音/Instagram 全部自动检索，应把“实际获批并验证”设为立项放行条件，不能只按代码工作量估计上线日期。

## 4. 官方资料与证据边界

查阅日期：2026-09-29。下列页面为技术依据，未执行 SDK 集成或实际账号调用。上线时需重新核验版本、权限和政策。

1. [Apple AVFoundation Exposure](https://developer.apple.com/documentation/avfoundation/capture-device-exposure)：曝光模式、测光点、补偿和自定义曝光相关接口。支持情况需设备检测。
2. [Android CameraX Configuration](https://developer.android.com/media/camera/camerax/configuration)：CameraControl 提供变焦、补光、对焦测光和曝光补偿，配合 CameraInfo 获取能力。
3. [Android CameraControl API](https://developer.android.google.cn/reference/androidx/camera/core/CameraControl)：接口和 Camera2 互操作冲突风险，不能假设手动参数在全部设备等价可用。
4. [Google MediaPipe Pose Landmarker Android](https://developers.google.com/edge/mediapipe/solutions/vision/pose_landmarker/android)：图像及视频人体关键点检测候选方案；实际性能与动作适用性须本项目验证。
5. [MediaPipe PoseLandmark](https://ai.google.dev/edge/api/mediapipe/python/mp/tasks/vision/PoseLandmark)：关键点语义定义，可用于制定跨端模板契约。
6. [抖音类型与权限目录](https://open.douyin.com/platform/resource/docs/accession-guide/type-and-permission/)：相关关键词视频管理权限需要申请，不能预设默认开放。
7. [抖音视频搜索文档](https://developer.open-douyin.com/docs/resource/zh-CN/dop/develop/openapi/douyin-search-capability/)：存在视频搜索接口；具体资格、配额和媒体使用范围需在开发者后台验证。
8. [小红书开放平台](https://open.xiaohongshu.com/) 与 [账号授权快速接入](https://openaccount.xiaohongshu.com/docs/quick-start)：能确认官方平台及账号授权入口，不能据此认定存在通用高赞笔记搜索授权。
9. [Meta 官方 Postman Instagram API 文档](https://www.postman.com/meta/instagram/documentation/6yqw8pt/instagram-api?entity=request-23987686-6fa9ed1d-3310-4844-ad25-f0001ab66f11)：描述专业账号 API 范围。本次没有完成标签检索权限验证，未采用非官方文章中的额度作为产品承诺。

文档中关于架构取舍、权重、阈值、功能阶段和用户实验的内容是本项目设计建议，不是上述资料提供的实测结论。没有实施真实高赞图片采集。
