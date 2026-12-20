package com.portraitcoach.app

/** Where a locally usable pose reference came from. */
enum class ReferenceOrigin { PRACTICE, LOCAL_IMPORT, SOCIAL_PRIVATE, VERIFIED_REMOTE }

/**
 * Provenance and local-use limits for a reference.
 *
 * External-inspiration results are never constructed as [ImportedReference]s. A
 * [ReferenceOrigin.SOCIAL_PRIVATE] reference only comes from the explicit
 * "save as private reference" action after the user has seen the original post
 * link and author line.
 */
data class ReferenceAttribution(
    val origin: ReferenceOrigin = ReferenceOrigin.LOCAL_IMPORT,
    val platform: String? = null,
    val author: String? = null,
    val title: String? = null,
    val sourceUrl: String? = null,
) {
    val isPrivate: Boolean get() = origin == ReferenceOrigin.LOCAL_IMPORT || origin == ReferenceOrigin.SOCIAL_PRIVATE

    /** Built-in and licensed remote references may use the explicit cloud sketch action. */
    val cloudUploadAllowed: Boolean get() = origin == ReferenceOrigin.PRACTICE || origin == ReferenceOrigin.VERIFIED_REMOTE

    /** Only licensed remote references may enter a shared offline pack. */
    val offlinePackAllowed: Boolean get() = origin == ReferenceOrigin.VERIFIED_REMOTE

    /** Private imports and social references never become public templates. */
    val publicLibraryAllowed: Boolean get() = origin == ReferenceOrigin.VERIFIED_REMOTE

    fun displayLine(): String = when (origin) {
        ReferenceOrigin.PRACTICE -> "自有练习模板"
        ReferenceOrigin.LOCAL_IMPORT -> "本机导入 · 仅本机处理，不上传云端"
        ReferenceOrigin.SOCIAL_PRIVATE -> buildString {
            append("私人参考 · 来源：")
            append(platform?.takeIf { it.isNotBlank() } ?: "原帖")
            append(" · 作者：")
            append(author?.takeIf { it.isNotBlank() } ?: "见原帖")
            append(" · 仅本机处理，不上传，不进入公共模板库或离线包")
        }
        ReferenceOrigin.VERIFIED_REMOTE -> buildString {
            append("已核验参考图")
            author?.takeIf { it.isNotBlank() }?.let { append(" · 作者：$it") }
            title?.takeIf { it.isNotBlank() }?.let { append(" · 《$it》") }
        }
    }

    companion object {
        fun practice() = ReferenceAttribution(ReferenceOrigin.PRACTICE)
        fun localImport() = ReferenceAttribution(ReferenceOrigin.LOCAL_IMPORT)
        fun socialPrivate(platform: String, author: String?, title: String, sourceUrl: String) =
            ReferenceAttribution(ReferenceOrigin.SOCIAL_PRIVATE, platform, author, title, sourceUrl)
        fun verifiedRemote(title: String?, author: String?, sourceUrl: String?) =
            ReferenceAttribution(ReferenceOrigin.VERIFIED_REMOTE, "已核验图源", author, title, sourceUrl)
    }
}
