package dev.deepal.desktop.amap

import dev.deepal.desktop.amap.GuideSession.End

/** 仅在开发机上验证进程内交付，测试接收端不连接车机。 */
private class Receiver : GuideSession.Output {
    val events = mutableListOf<String>()
    var active: GuideRoute? = null
    var reads = 0

    fun load(progress: GuideProgress): GuideRoute {
        check(active == null)
        reads++
        val link = GuideRoute.Link(23L, progress.metres, 1, 0, doubleArrayOf(119.1, 31.0, 119.2, 31.1))
        return GuideRoute(progress.pathId.toLong(), progress.metres,
            listOf(GuideRoute.Segment(progress.metres, 2, 0, listOf(link))))
    }

    override fun onRoute(route: GuideRoute, progress: GuideProgress) {
        check(active == null && route.pathId == progress.pathId.toLong())
        check(route.segments.single().links.single().topologyId == 23L)
        active = route
        events.add("route ${progress.pathId} ${progress.remainingMetres}")
    }

    override fun onProgress(progress: GuideProgress) {
        check(active?.pathId == progress.pathId.toLong() && active?.metres == progress.metres)
        events.add("progress ${progress.remainingMetres}")
    }

    override fun onEnd(reason: End, updates: Int) {
        check(active != null)
        active = null
        events.add("$reason $updates")
    }
}

fun main() {
    fun info(id: Int = 37, total: Int = 300, left: Int = total) = GuideProgress(id, total, left, 10, id)

    // 1. 完整主路线只交付一次。剩余里程为零属于有效进度，结束回调可重复。
    run {
        val r = Receiver()
        val s = GuideSession(r::load, r)
        s.accept(info(), 100L)
        s.accept(info(left = 0), 200L)
        s.end(End.STOP)
        s.end(End.STOP)
        s.expire(30_000L)
        check(r.reads == 1 && r.active == null)
        check(r.events == listOf("route 37 300", "progress 0", "STOP 2"))
    }

    // 2. 切线、同编号里程变化都先清旧数据，托管销毁后不再保留路线。
    run {
        val r = Receiver()
        val s = GuideSession(r::load, r)
        s.accept(info(), 0L)
        s.accept(info(38), 1L)
        s.accept(info(38, 400), 2L)
        s.end(End.DETACHED)
        check(r.events == listOf("route 37 300", "CHANGED 1", "route 38 300",
            "CHANGED 1", "route 38 400", "DETACHED 1"))
    }

    // 3. 旧超时任务不得撤掉仍在更新的路线。恰好超时或车机休眠后必须重新读取。
    run {
        val r = Receiver()
        val s = GuideSession(r::load, r)
        s.accept(info(), 0L)
        s.accept(info(left = 100), 4999L)
        s.expire(5000L)
        check(r.reads == 1 && s.deadline == 9999L && r.active != null)
        s.expire(9999L)
        s.accept(info(), 10000L)
        s.accept(info(), 60000L)
        check(r.reads == 3 && r.events == listOf("route 37 300", "progress 100", "TIMEOUT 2",
            "route 37 300", "TIMEOUT 1", "route 37 300"))
    }

    // 4. 原生读取失败、返回错路或引导无效都不能交付旧路线，下一次正常数据可以恢复。
    run {
        val r = Receiver()
        val s = GuideSession({ p ->
            when (p.pathId) {
                38L -> error("missing")
                39L -> r.load(info())
                else -> r.load(p)
            }
        }, r)
        s.accept(info(), 0L)
        for (id in listOf(38, 39)) {
            check(runCatching { s.accept(info(id), 1L) }.isFailure)
            check(r.active == null && s.deadline == 0L)
        }
        s.accept(info(40), 2L)
        s.end(End.INVALID)
        check(r.events == listOf("route 37 300", "CHANGED 1", "route 40 300", "INVALID 1"))
    }
    println("GuideSession 4/4 OK")
}
