package com.ipcamera.security

import java.util.concurrent.ConcurrentHashMap

/** Per-IP brute-force protection: 5 failures => lockout, doubling each time up to 15 min. */
class RateLimiter(
    private val maxFailures: Int = 5,
    private val baseLockMs: Long = 60_000,
    private val maxLockMs: Long = 15 * 60_000
) {
    private class Entry(var fails: Int = 0, var strikes: Int = 0, var lockUntil: Long = 0)

    private val entries = ConcurrentHashMap<String, Entry>()

    fun retryAfterMs(ip: String): Long {
        val e = entries[ip] ?: return 0
        return synchronized(e) { (e.lockUntil - System.currentTimeMillis()).coerceAtLeast(0) }
    }

    fun recordFailure(ip: String) {
        if (entries.size > 10_000) entries.clear() // memory bound under scanning
        val e = entries.getOrPut(ip) { Entry() }
        synchronized(e) {
            e.fails++
            if (e.fails >= maxFailures) {
                e.fails = 0
                e.lockUntil = System.currentTimeMillis() + (baseLockMs shl e.strikes.coerceAtMost(10)).coerceAtMost(maxLockMs)
                e.strikes++
            }
        }
    }

    fun recordSuccess(ip: String) { entries.remove(ip) }
}
