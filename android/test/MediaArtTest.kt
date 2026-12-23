package dev.deepal.desktop
import dev.deepal.desktop.media.MediaArt

fun main() {
    val base = "https://y.gtimg.cn/music/photo_new/T002R"
    val suffix = "M000002D3HB53InO4v_2.jpg"
    val hd = base + "500x500" + suffix
    check(MediaArt.preferredUrl(listOf(base + "150x150" + suffix)) == hd)
    check(MediaArt.preferredUrl(listOf("content://art/1", hd)) == hd)
    check(MediaArt.preferredUrl(listOf("http://y.gtimg.cn/music/photo_new/T002R120x120$suffix?v=1")) == "$hd?v=1")
    check(MediaArt.preferredUrl(listOf(hd.replace("y.gtimg.cn", "y.gtimg.cn.example.org"))) == null)
    check(MediaArt.preferredUrl(listOf(hd.replace("T002", "T001"), "content://art/1")) == null)
    check(MediaArt.preferredUrl(emptyList()) == null)
}
