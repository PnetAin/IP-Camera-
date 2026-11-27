package com.ipcamera

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import androidx.camera.core.ImageProxy
import java.io.ByteArrayOutputStream

/**
 * YUV_420_888 -> JPEG without Bitmaps. The NV21 buffer and output stream are reused
 * across frames, so steady-state allocation is just the final JPEG copy (~70 KB).
 * Not thread-safe: call only from the single analyzer thread.
 */
class JpegEncoder {
    private var nv21 = ByteArray(0)
    private val out = ByteArrayOutputStream(128 * 1024)

    fun encode(image: ImageProxy, quality: Int): ByteArray {
        val w = image.width
        val h = image.height
        val size = w * h * 3 / 2
        if (nv21.size != size) nv21 = ByteArray(size)
        toNv21(image, w, h)
        out.reset()
        YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), quality, out)
        return out.toByteArray()
    }

    private var rowU = ByteArray(0)
    private var rowV = ByteArray(0)

    private fun toNv21(image: ImageProxy, w: Int, h: Int) {
        val (yP, uP, vP) = image.planes
        // Y: bulk copy per row (pixelStride is always 1 for Y), dropping row padding.
        val yBuf = yP.buffer
        if (yP.rowStride == w) {
            yBuf.position(0); yBuf.get(nv21, 0, w * h)
        } else {
            for (row in 0 until h) { yBuf.position(row * yP.rowStride); yBuf.get(nv21, row * w, w) }
        }
        // VU: bulk-read each chroma row into reused arrays, then interleave from arrays
        // (per-byte ByteBuffer.get() is far slower than array indexing on ART).
        val uBuf = uP.buffer
        val vBuf = vP.buffer
        val ps = vP.pixelStride
        val rowLen = (w / 2 - 1) * ps + 1
        if (rowU.size < rowLen) { rowU = ByteArray(rowLen); rowV = ByteArray(rowLen) }
        var pos = w * h
        for (row in 0 until h / 2) {
            uBuf.position(row * uP.rowStride); uBuf.get(rowU, 0, rowLen)
            vBuf.position(row * vP.rowStride); vBuf.get(rowV, 0, rowLen)
            var i = 0
            for (col in 0 until w / 2) {
                nv21[pos++] = rowV[i]
                nv21[pos++] = rowU[i]
                i += ps
            }
        }
    }
}
