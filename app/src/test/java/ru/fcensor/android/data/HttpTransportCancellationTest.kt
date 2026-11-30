package ru.fcensor.android.data

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class HttpTransportCancellationTest {
    @Test
    fun changingQueryCanCancelThePreviousHttpRequestWithoutPublishingItsResult() = runBlocking {
        val connection = BlockingResponseConnection()
        val transport = UrlConnectionTransport { connection }
        var published = false
        val request = launch(start = CoroutineStart.UNDISPATCHED) {
            transport.executeAsync("https://fixture.invalid/search")
            published = true
        }

        assertTrue("HTTP request did not start", connection.started.await(3, TimeUnit.SECONDS))
        request.cancelAndJoin()

        assertTrue(connection.disconnected)
        assertTrue(request.isCancelled)
        assertFalse(published)
    }

    private class BlockingResponseConnection : HttpURLConnection(URL("https://fixture.invalid/search")) {
        val started = CountDownLatch(1)
        private val released = CountDownLatch(1)
        @Volatile var disconnected = false
            private set

        override fun getResponseCode(): Int {
            started.countDown()
            released.await(5, TimeUnit.SECONDS)
            throw IOException("Fixture connection closed")
        }

        override fun disconnect() { disconnected = true; released.countDown() }
        override fun usingProxy(): Boolean = false
        override fun connect() = Unit
    }
}
