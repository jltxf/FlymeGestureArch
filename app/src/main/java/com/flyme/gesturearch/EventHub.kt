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

    @Synchronized fun log(source: String, kind: String, text: String) {
        if (!printEnabled) return
        val entry = LogEntry(source = source, kind = kind, text = text)
        while (logs.size >= 200) logs.pollFirst()
        // 使用 offerLast 而非 addLast：并发下队列短暂满时安全丢弃，不抛 IllegalStateException: Deque full
        logs.offerLast(entry)
        emit(GestureEvent.LogLine(source, text, kind != "RAW"))
    }

    fun recentLogs(): List<LogEntry> = logs.toList()

    fun clearLogs() = logs.clear()
}
