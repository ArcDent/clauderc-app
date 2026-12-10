package clauderc.app.ui.components

import clauderc.app.protocol.CacheTtl
import clauderc.app.protocol.SessionCache
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CacheTickTest {
    @Test fun wakesOnceWhenRemainingDropsJustUnderSixtySeconds() {
        val epoch = 0L
        val exp = 120_000L

        // At 0s (2m left): next minute tick at 60s precedes under-minute point at 60_001ms.
        assertEquals(60_000L, nextCacheTickDelayMillis(listOf(exp), now = 0L, epoch = epoch))
        // At 60s (exact 60s left, still showing 1 分钟): wakes 1ms later so it transitions to 不到 1 分钟.
        assertEquals(1L, nextCacheTickDelayMillis(listOf(exp), now = 60_000L, epoch = epoch))
        // Once under 60s (59_999ms left): no extra sub-minute wake, sleeps until exact expiry.
        assertEquals(59_999L, nextCacheTickDelayMillis(listOf(exp), now = 60_001L, epoch = epoch))
        // At expiry: no more wakes.
        assertNull(nextCacheTickDelayMillis(listOf(exp), now = 120_000L, epoch = epoch))
    }

    @Test fun alignedCountdownVisitsUnderOneMinuteWithOnlyOneExtraWake() {
        val epoch = 1_000_000L
        val exp = epoch + 120_000L
        val cache = SessionCache(Instant.ofEpochMilli(exp), CacheTtl.OneHour)
        var now = epoch
        val labels = mutableListOf<String>()
        var wakes = 0

        while (true) {
            val tick = now - Math.floorMod(now - epoch, 60_000L)
            labels += keepAliveLeftPrefix(cache, CacheClock(now, tick)) + keepAliveLeftValue(cache, CacheClock(now, tick))
            val wait = nextCacheTickDelayMillis(listOf(exp), now, epoch) ?: break
            now += wait
            wakes++
        }

        assertEquals(listOf("缓存还剩 2 分钟", "缓存还剩 1 分钟", "缓存还剩不到 1 分钟", "缓存已过期"), labels)
        assertEquals(3, wakes)
    }

    @Test fun unalignedAndMultipleCachesPickEarliestWakePoint() {
        val epoch = 0L
        // 1m 5s left at now=60_000: under-minute wake is 5_001ms away (at 65_001ms).
        assertEquals(5_001L, nextCacheTickDelayMillis(listOf(125_000L), now = 60_000L, epoch = epoch))
        // Among an expired cache, an under-minute threshold at 65_001ms, and an expiry at 63_000ms, expiry wins.
        assertEquals(3_000L, nextCacheTickDelayMillis(listOf(50_000L, 125_000L, 63_000L), now = 60_000L, epoch = epoch))
    }
}
