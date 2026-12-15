package com.example.engine

import java.util.concurrent.atomic.AtomicLong

class SpeedMeter {
    private val windowBytes = AtomicLong(0L)
    @Volatile
    private var lastSampleTimeMs: Long = System.currentTimeMillis()
    @Volatile
    private var smoothedSpeed: Long = 0L

    fun recordBytes(count: Long) {
        if (count > 0L) windowBytes.addAndGet(count)
    }

    @Synchronized
    fun sampleSpeedBytesPerSec(): Long {
        val now = System.currentTimeMillis()
        val elapsedMs = (now - lastSampleTimeMs).coerceAtLeast(100L)
        val bytes = windowBytes.getAndSet(0L)
        val instant = (bytes * 1000L) / elapsedMs
        smoothedSpeed = if (smoothedSpeed == 0L) instant else ((smoothedSpeed * 4 + instant * 6) / 10)
        lastSampleTimeMs = now
        return smoothedSpeed
    }

    fun reset() {
        windowBytes.set(0L)
        smoothedSpeed = 0L
        lastSampleTimeMs = System.currentTimeMillis()
    }
}

class GlobalBandwidthLimiter {
    @Volatile
    var enabled: Boolean = false
    @Volatile
    var bytesPerSecond: Long = 4L * 1024L * 1024L

    private var availableTokens: Double = 0.0
    private var lastRefillNs: Long = System.nanoTime()

    fun acquire(requestedBytes: Int) {
        if (!enabled || bytesPerSecond <= 0L || requestedBytes <= 0) return
        var sleepMs = 0L
        synchronized(this) {
            val now = System.nanoTime()
            val elapsedSec = ((now - lastRefillNs).coerceAtLeast(0L)) / 1_000_000_000.0
            lastRefillNs = now
            val maxBurst = bytesPerSecond.toDouble()
            availableTokens = (availableTokens + elapsedSec * bytesPerSecond.toDouble()).coerceAtMost(maxBurst)
            availableTokens -= requestedBytes.toDouble()
            if (availableTokens < 0.0) {
                sleepMs = ((-availableTokens / bytesPerSecond.toDouble()) * 1000.0).toLong().coerceIn(1L, 500L)
            }
        }
        if (sleepMs > 0L) {
            Thread.sleep(sleepMs)
        }
    }
}
