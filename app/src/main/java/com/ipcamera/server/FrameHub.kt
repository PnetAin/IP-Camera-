package com.ipcamera.server

import java.util.concurrent.atomic.AtomicInteger

/** Latest-JPEG mailbox shared by the camera analyzer (producer) and HTTP clients (consumers). */
object FrameHub {
    class Frame(val seq: Long, val jpeg: ByteArray, val time: Long = System.currentTimeMillis())

    val viewers = AtomicInteger(0)
    @Volatile var running = false
    @Volatile private var demandUntil = 0L

    private val lock = Object()
    private var current: Frame? = null
    private var seq = 0L

    /** Producer asks this before spending CPU on JPEG encoding. */
    fun wanted(): Boolean = viewers.get() > 0 || System.currentTimeMillis() < demandUntil

    /** One-shot consumers (snapshot) call this to make the camera encode for a few seconds. */
    fun demand(ms: Long = 3000) { demandUntil = System.currentTimeMillis() + ms }

    fun publish(jpeg: ByteArray) = synchronized(lock) {
        seq++
        current = Frame(seq, jpeg)
        lock.notifyAll()
    }

    /** Blocks until a frame newer than [afterSeq] exists, or [timeoutMs] passes (returns null). */
    fun await(afterSeq: Long, timeoutMs: Long): Frame? = synchronized(lock) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (running && (current?.seq ?: 0L) <= afterSeq) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) return null
            lock.wait(left)
        }
        current?.takeIf { it.seq > afterSeq }
    }

    /** Latest frame if it is fresher than [maxAgeMs], else waits up to [timeoutMs] for a new one. */
    fun fresh(maxAgeMs: Long, timeoutMs: Long): Frame? {
        val cur = synchronized(lock) { current }
        if (cur != null && System.currentTimeMillis() - cur.time <= maxAgeMs) return cur
        return await(cur?.seq ?: 0L, timeoutMs)
    }

    fun reset() = synchronized(lock) { current = null; seq = 0; lock.notifyAll() }
}
