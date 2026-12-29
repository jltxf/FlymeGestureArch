package com.flyme.gesturearch

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingDeque

object EventHub {
    /** 日志打印开关：默认关闭，由「实时日志」页按钮控制；关闭时不记录、不推送 UI */
    @Volatile
    var printEnabled: Boolean = false

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<(GestureEvent) -> Unit>()
    private val logs = LinkedBlockingDeque<LogEntry>(200)

    fun addListener(listener: (GestureEvent) -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: (GestureEvent) -> Unit) {
        listeners.remove(listener)
    }

    fun emit(event: GestureEvent) {
        mainHandler.post {
            listeners.forEach { runCatching { it(event) } }
        }
    }

    fun log(source: String, kind: String, text: String) {
        if (!printEnabled) return
        val entry = LogEntry(source = source, kind = kind, text = text)
        // 多线程日志并发写入时 size 检查与 addLast 之间可能出现竞争，导致 Deque full 崩溃；
        // 用 offerLast + 同步块保证满队列时丢弃最旧一条而不是抛异常。
        synchronized(logs) {
            while (!logs.offerLast(entry)) logs.pollFirst()
        }
        emit(GestureEvent.LogLine(source, text, kind != "RAW"))
    }

    fun recentLogs(): List<LogEntry> = logs.toList()

    fun clearLogs() = logs.clear()
}
