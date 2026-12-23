package dev.deepal.desktop
import dev.deepal.desktop.shell.*

fun main() {
    fun parse(rss: String, uid: Int = 10130) = CardRss.parseKiB(
        sequenceOf("Uid:\t10130\t10130\t10130\t10130", "VmSize:\t99999 kB", "VmRSS:\t  $rss"), uid
    )
    check(parse("12345 kB") == 12345L)
    check(parse("122 kB", 10131) == null)
    check(parse("0 kB") == null)
    check(parse("100 B") == null)
    check(parse("bad kB") == null)
    check(CardRss.parseKiB(sequenceOf("VmRSS: 44 kB"), 10130) == null)

    val processes = listOf(
        CardRss.Process(1, 10130, arrayOf("maps")),
        CardRss.Process(2, 10130, arrayOf("maps")),
        CardRss.Process(2, 10130, arrayOf("maps")),
        CardRss.Process(3, 110130, arrayOf("maps")),
        CardRss.Process(4, 10130, arrayOf("maps.other"))
    )
    check(CardRss.sumKiB("maps", 0, processes) { pid, uid ->
        check(uid == 10130)
        pid * 1024L
    } == 3072L)
    check(CardRss.sumKiB("maps", 0, processes) { pid, _ -> if (pid == 1) 400L else null } == -1L)
    check(CardRss.sumKiB("other", 0, processes) { _, _ -> error("无匹配进程") } == -1L)
    println("CardRssTest OK")
}
