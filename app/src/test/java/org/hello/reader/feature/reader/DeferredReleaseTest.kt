package org.hello.reader.feature.reader

import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sharp-zoom decoder owner: the main thread closes it without waiting, and the decoder is
 * released exactly once, never while a decode is running.
 */
class DeferredReleaseTest {

    private class Resource {
        val inUse = AtomicInteger(0)
        val releases = AtomicInteger(0)
        val releasedWhileInUse = AtomicInteger(0)
    }

    private fun owner(r: Resource) = DeferredRelease(r) {
        if (it.inUse.get() != 0) it.releasedWhileInUse.incrementAndGet()
        it.releases.incrementAndGet()
    }

    @Test
    fun closeWithNoUserReleasesAtOnce() {
        val r = Resource()
        owner(r).close()
        assertEquals(1, r.releases.get())
    }

    @Test
    fun closeIsIdempotent() {
        val r = Resource()
        val o = owner(r)
        o.close()
        o.close()
        assertEquals(1, r.releases.get())
    }

    @Test
    fun useAfterCloseReturnsNullWithoutTouchingResource() {
        val r = Resource()
        val o = owner(r)
        o.close()
        var ran = false
        assertNull(o.withResource { ran = true; 7 })
        assertFalse(ran)
        assertEquals(1, r.releases.get())
    }

    @Test
    fun useReturnsBlockResultAndDoesNotRelease() {
        val r = Resource()
        val o = owner(r)
        assertEquals(42, o.withResource { 42 })
        assertEquals(0, r.releases.get())
    }

    @Test
    fun closeDuringUseReturnsAtOnceAndReleasesWhenUseEnds() {
        val r = Resource()
        val o = owner(r)
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val pool = Executors.newSingleThreadExecutor()
        try {
            val result = pool.submit<Int?> {
                o.withResource {
                    it.inUse.incrementAndGet()
                    started.countDown()
                    finish.await(5, TimeUnit.SECONDS)
                    it.inUse.decrementAndGet()
                    5
                }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            // The "main thread" closes while the decode runs: close() must return without waiting.
            o.close()
            assertEquals("released while a decode is running", 0, r.releases.get())
            finish.countDown()
            assertEquals(5, result.get(5, TimeUnit.SECONDS))
            assertEquals(1, r.releases.get())
            assertEquals(0, r.releasedWhileInUse.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun throwingUseStillReleasesAfterClose() {
        val r = Resource()
        val o = owner(r)
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val pool = Executors.newSingleThreadExecutor()
        try {
            val result = pool.submit {
                o.withResource {
                    started.countDown()
                    finish.await(5, TimeUnit.SECONDS)
                    throw IllegalStateException("decode failed")
                }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            o.close()
            finish.countDown()
            runCatching { result.get(5, TimeUnit.SECONDS) }
            assertEquals(1, r.releases.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun concurrentUsersAndCloseReleaseExactlyOnceAndNeverMidUse() {
        repeat(200) {
            val r = Resource()
            val o = owner(r)
            val threads = 4
            val barrier = CyclicBarrier(threads + 1)
            val pool = Executors.newFixedThreadPool(threads)
            try {
                val futures = (0 until threads).map {
                    pool.submit {
                        barrier.await(5, TimeUnit.SECONDS)
                        repeat(50) {
                            o.withResource { res ->
                                res.inUse.incrementAndGet()
                                Thread.yield()
                                res.inUse.decrementAndGet()
                            }
                        }
                    }
                }
                barrier.await(5, TimeUnit.SECONDS)
                o.close()
                futures.forEach { it.get(5, TimeUnit.SECONDS) }
                assertEquals(1, r.releases.get())
                assertEquals(0, r.releasedWhileInUse.get())
            } finally {
                pool.shutdownNow()
            }
        }
    }
}
