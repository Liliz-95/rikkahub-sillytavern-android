package me.rerere.common.http

import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class RequestCancellationTest {
    private class TestCall : Call by OkHttpClient().newCall(Request.Builder().url("https://example.invalid/test").build()) {
        lateinit var callback: Callback
        var cancelled = false
        var onCancel: () -> Unit = {}
        override fun request() = Request.Builder().url("https://example.invalid/test").build()
        override fun enqueue(responseCallback: Callback) { callback = responseCallback }
        override fun cancel() { cancelled = true; onCancel() }
        override fun isCanceled() = cancelled
        override fun isExecuted() = ::callback.isInitialized
        override fun timeout() = Timeout.NONE
        override fun clone(): Call = TestCall()
        override fun execute(): Response = error("Only async calls expected")
        fun response(body: ResponseBody) = Response.Builder().request(request()).protocol(Protocol.HTTP_1_1)
            .code(200).message("OK").body(body).build()
    }

    @Test fun cancellationBeforeHeadersCancelsUnderlyingCall() = runBlocking {
        val call = TestCall()
        val job = launch(start = CoroutineStart.UNDISPATCHED) { call.await() }
        job.cancelAndJoin()
        assertTrue(call.cancelled)
        // A late response after cancellation is closed by await's cancellation cleanup.
        call.callback.onResponse(call, call.response("late".toResponseBody()))
    }

    @Test fun cancellationDuringBodyReadCancelsCallAndClosesResponse() = runBlocking {
        val call = TestCall()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var closed = false
        call.onCancel = { release.countDown() }
        val source = object : Source {
            override fun read(sink: Buffer, byteCount: Long): Long {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                return -1
            }
            override fun close() { closed = true }
            override fun timeout() = Timeout.NONE
        }.buffer()
        val body = object : ResponseBody() {
            override fun contentType(): MediaType? = null
            override fun contentLength() = -1L
            override fun source() = source
        }
        val job = launch(start = CoroutineStart.UNDISPATCHED) { call.awaitText() }
        val reader = thread(isDaemon = true) { call.callback.onResponse(call, call.response(body)) }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            job.cancelAndJoin()
            reader.join(5000)
            assertFalse(reader.isAlive)
            assertTrue(call.cancelled)
            assertTrue(closed)
        } finally { release.countDown() }
    }

    @Test fun fullResponseCompletesWithoutCancellingSuccessfulCall() = runBlocking {
        val call = TestCall()
        val pending = async(start = CoroutineStart.UNDISPATCHED) { call.awaitText() }
        call.callback.onResponse(call, call.response("complete result".toResponseBody()))
        assertEquals("complete result", pending.await().body)
        assertFalse(call.cancelled)
    }
}
