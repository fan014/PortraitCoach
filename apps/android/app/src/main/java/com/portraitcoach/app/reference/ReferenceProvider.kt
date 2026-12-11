package com.portraitcoach.app.reference

import android.net.Uri

/**
 * 参考图媒体交接（docs/05 §6 的 `ReferenceProvider.open(referenceId)`）。
 *
 * 分工：**D 负责取图**——从业务 API 的 `POST /v1/references` 拿到短期 `media.url`（5 分钟、
 * 已带签名、下载时不带会话令牌），校验后缓存成本地可读 `Uri`；**B 只消费 `Uri` 并负责
 * 方向校正、裁剪、轮廓与模板保存**。B 不持有业务令牌，也不在拍照链路上发网络请求。
 *
 * 过期与撤销：`media.url` 过期后重新调用 `POST/GET /v1/references` 刷新；业务 API 每次
 * 请求都会重验素材状态，删除后已签发链接立即失效（返回 `410 ASSET_EXPIRED`）。B 侧只需
 * 把失败映射为「重选一张」，不要静默沿用本地缓存。
 */
interface ReferenceProvider {
    /** 取回可读媒体。失败时返回结构化原因，由界面决定是重试还是换图。 */
    suspend fun open(referenceId: String): ReferenceResult
}

sealed interface ReferenceResult {
    data class Ready(val uri: Uri, val width: Int?, val height: Int?) : ReferenceResult

    /** 本地缓存有效，但业务侧仍可能有更新；下一轮拍摄前应复核。 */
    data class Cached(val uri: Uri) : ReferenceResult

    data class Unavailable(val reason: ReferenceError, val message: String) : ReferenceResult
}

enum class ReferenceError {
    /** `410 ASSET_EXPIRED` / `ASSET_REVOKED`：换图或重新检索。 */
    EXPIRED,

    /** `403 SOURCE_PERMISSION_REQUIRED`：该候选只允许展示或跳转，不允许生成本地轮廓。 */
    NOT_ALLOWED,

    /** 网络失败或 `5xx`：可重试，但不得用旧图冒充本次结果。 */
    TRANSIENT,
}
