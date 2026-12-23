package dev.deepal.desktop.core

import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** 后台工作的执行线程。 */
internal enum class Worker {
    /** 车辆与空调的 Binder 读写，串行执行，同一服务不会并发。 */
    Vehicle,
    /** ADB、socket、子进程和文件读取，允许长时间阻塞。 */
    Io,
    /** 封面下载和解码。 */
    Art,
    /** Android 主线程；只用来把结果交回界面侧的状态。 */
    Main,
}

/** 可取消的周期或延时任务。cancel() 之后不再触发，已经排队但还没执行的那一次也会被跳过。 */
internal class Task internal constructor(
    private val gate: AtomicBoolean,
    private val future: Future<*>?
) : AutoCloseable {
    /** 任务是否仍会执行。 */
    val isActive: Boolean get() = gate.get()

    /** 取消任务，重复调用没有副作用。 */
    fun cancel() {
        if (gate.compareAndSet(true, false)) {
            future?.cancel(false)
        }
    }

    override fun close() = cancel()
}

/**
 * 后台线程与定时任务的唯一入口。业务代码不自己创建线程或定时器：
 * 周期任务用 [every]，延时任务用 [after]，一次性工作用 [run] 和 [submit]。
 *
 * 调度线程只负责计时并把工作转交目标线程，不执行业务。
 * 服务停止后晚到的回调仍可能投递工作，这类投递被静默丢弃，不会抛异常；
 * [stop] 之后再次使用会重新创建线程，Activity 重建时可以复用。
 */
internal object Workers {
    private const val TAG = "Workers"

    private val lock = Any()
    private val pools = HashMap<Worker, ExecutorService>() // 后台线程的单线程池，按种类缓存
    private val main: Executor by lazy { Executor { runnable -> Handler(Looper.getMainLooper()).post(runnable) } } // 主线程
    private val scheduled = mutableSetOf<Future<*>>() // 尚未取消的定时任务，停止时统一取消
    private var timer: ScheduledExecutorService? = null
    @Volatile private var stopped = false

    /** 取得指定线程种类的执行器；后台线程按需创建。 */
    private fun pool(worker: Worker): Executor = if (worker == Worker.Main) {
        main
    } else {
        synchronized(lock) {
            pools[worker] ?: Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "deepal-${worker.name.lowercase()}").apply { isDaemon = true }
            }.also { pools[worker] = it }
        }
    }

    private fun scheduler(): ScheduledExecutorService = synchronized(lock) {
        timer ?: Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "deepal-scheduler").apply { isDaemon = true }
        }.also { timer = it }
    }

    /**
     * 登记周期任务：首次在 initialDelayMs 后执行，之后每隔 periodMs 执行一次。
     * 上一次还没结束时到点的触发会排队，不会并发执行。
     * @param periodMs 周期，毫秒
     * @param initialDelayMs 首次执行的延迟，毫秒
     * @param skipIfBusy 上次仍在排队或执行时跳过本次，避免慢速 Binder 调用积压
     * @param on 执行工作的线程
     * @param task 任务；抛出的异常只会被记录
     */
    fun every(
        periodMs: Long,
        initialDelayMs: Long = 0L,
        on: Worker = Worker.Vehicle,
        skipIfBusy: Boolean = false,
        task: () -> Unit
    ): Task {
        val gate = AtomicBoolean(true)
        val busy = AtomicBoolean(false)
        val run: () -> Unit = if (!skipIfBusy) task else {
            { try { task() } finally { busy.set(false) } }
        }
        val future = synchronized(lock) {
            scheduler().scheduleWithFixedDelay({
                if (gate.get() && (!skipIfBusy || busy.compareAndSet(false, true))) dispatch(on, gate, run)
            }, initialDelayMs, periodMs, TimeUnit.MILLISECONDS).also { scheduled += it }
        }
        return Task(gate, future)
    }

    /**
     * 登记延时任务：delayMs 之后执行一次。
     * @param delayMs 延迟，毫秒
     * @param on 执行工作的线程
     * @param task 任务；抛出的异常只会被记录
     */
    fun after(delayMs: Long, on: Worker = Worker.Vehicle, task: () -> Unit): Task {
        val gate = AtomicBoolean(true)
        val future = synchronized(lock) {
            scheduler().schedule({
                if (gate.get()) dispatch(on, gate, task)
            }, delayMs, TimeUnit.MILLISECONDS).also { scheduled += it }
        }
        return Task(gate, future)
    }

    /**
     * 在指定线程执行一次任务。
     * @param on 执行工作的线程
     * @param task 任务；抛出的异常只会被记录
     */
    fun run(on: Worker = Worker.Vehicle, task: () -> Unit) {
        dispatch(on, AtomicBoolean(true), task)
    }

    /**
     * 提交有结果的一次性工作，例如封面下载。
     * @param on 执行工作的线程
     * @param task 工作函数
     * @return 可取消的 Future，结果为工作函数的返回值
     */
    fun <T : Any> submit(on: Worker, task: () -> T?): Future<T?> {
        require(on != Worker.Main) { "主线程不提交有结果的工作" }
        return (pool(on) as ExecutorService).submit(task)
    }

    /** 把工作转交目标线程；线程池已关闭时丢弃，不打断调用方。 */
    private fun dispatch(on: Worker, gate: AtomicBoolean, task: () -> Unit) {
        try {
            pool(on).execute {
                if (gate.get()) runTask(task)
            }
        } catch (_: RejectedExecutionException) {
            // 停止之后才到的回调：没有线程可以执行，直接丢弃。
        }
    }

    /** 丢弃任务里的异常，周期任务不能因为一次失败而永久停止。 */
    private fun runTask(task: () -> Unit) {
        try {
            task()
        } catch (error: Throwable) {
            Log.w(TAG, "后台任务异常", error)
        }
    }

    /** 取消全部定时任务并关闭工作线程；之后再次使用会重新创建。退出时调用一次。 */
    fun stop() {
        synchronized(lock) {
            stopped = true
            scheduled.forEach { it.cancel(false) }
            scheduled.clear()
            timer?.shutdownNow()
            timer = null
            pools.values.forEach { it.shutdown() }
            pools.clear()
            stopped = false
        }
    }
}
