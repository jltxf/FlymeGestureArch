package com.flyme.gesturearch

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingDeque

object EventHub {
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
        val entry = LogEntry(source = source, kind = kind, text = text)
        while (logs.size >= 200) logs.pollFirst()
        logs.addLast(entry)
        emit(GestureEvent.LogLine(source, text, kind != "RAW"))
    }

    fun recentLogs(): List<LogEntry> = logs.toList()

    fun clearLogs() = logs.clear()
}
