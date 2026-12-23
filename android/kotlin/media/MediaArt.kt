package dev.deepal.desktop.media

/** 只替换 QQ 音乐专辑图的尺寸，保留专辑 ID、版本后缀和查询参数。 */
internal object MediaArt {
    const val EDGE = 500
    private val album = Regex(
        """https?://y\.gtimg\.cn/music/photo_new/T002R\d+x\d+(M000[A-Za-z0-9_-]+\.jpg(?:[?#].*)?)"""
    )

    fun preferredUrl(urls: List<String>): String? = urls.firstNotNullOfOrNull { url ->
        val suffix = album.matchEntire(url)?.groupValues?.get(1) ?: return@firstNotNullOfOrNull null
        "https://y.gtimg.cn/music/photo_new/T002R${EDGE}x${EDGE}$suffix"
    }
}
