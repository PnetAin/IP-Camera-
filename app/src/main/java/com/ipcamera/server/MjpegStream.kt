package com.ipcamera.server

import java.io.InputStream

/** Endless multipart/x-mixed-replace body; each read blocks until the next camera frame. */
class MjpegStream : InputStream() {
    private var buf = ByteArray(0)
    private var pos = 0
    private var lastSeq = 0L
    private var closed = false

    init { FrameHub.viewers.incrementAndGet() }

    private fun fill(): Boolean {
        while (pos >= buf.size) {
            if (closed || !FrameHub.running) return false
            val f = FrameHub.await(lastSeq, 5_000) ?: continue
            lastSeq = f.seq
            val head = "--$BOUNDARY\r\nContent-Type: image/jpeg\r\nContent-Length: ${f.jpeg.size}\r\n\r\n".toByteArray()
            buf = head + f.jpeg + "\r\n".toByteArray()
            pos = 0
        }
        return true
    }

    override fun read(): Int = if (fill()) buf[pos++].toInt() and 0xff else -1

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (!fill()) return -1
        val n = minOf(len, buf.size - pos)
        System.arraycopy(buf, pos, b, off, n)
        pos += n
        return n
    }

    @Synchronized override fun close() {
        if (!closed) { closed = true; FrameHub.viewers.decrementAndGet() }
    }

    companion object { const val BOUNDARY = "ipcamframe" }
}
