package me.rerere.rikkahub.data.ai

import cn.linchuan.life.*
import kotlinx.coroutines.*
import me.rerere.ai.provider.*
import me.rerere.ai.provider.providers.openai.OpenAIProvider
import me.rerere.ai.agent.withRetry
import me.rerere.ai.agent.RetryPolicy
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class LifeBackgroundTransportTest {
    private fun consume(socket: java.net.Socket) {
        val input=socket.getInputStream();val header=java.io.ByteArrayOutputStream()
        while(!header.toString("ISO-8859-1").endsWith("\r\n\r\n")) { val b=input.read();check(b>=0);header.write(b);check(header.size()<65536) }
        val size=Regex("(?i)content-length: ([0-9]+)").find(header.toString("ISO-8859-1"))?.groupValues?.get(1)?.toInt() ?: 0
        input.readNBytes(size)
    }
    private fun envelope(id: String): LifeProviderEnvelope = LifeRequest(LifeMode.FAST_DAY,"m","fixed diagnostic","LINCHUAN_OK",128)
        .providerEnvelope(Model(modelId="fixture"),LifeRun(id,"role","day","FAST_DAY",0,0,760,purpose="DIAGNOSTIC"))
    private fun client(base: OkHttpClient=OkHttpClient())=LifeTransportAudit.client(base)
    @Test fun delayedNonStreamingBodyOutlivesClosedUiAndPreservesReportedUsage() = runBlocking {
        val server=ServerSocket(0);val headers=CountDownLatch(1);val count=AtomicInteger()
        val body="""{"id":"fixture","model":"fixture","choices":[{"message":{"role":"assistant","content":"LINCHUAN_OK"},"finish_reason":"stop"}],"usage":{"prompt_tokens":36,"completion_tokens":269,"total_tokens":305,"completion_tokens_details":{"reasoning_tokens":200}}}"""
        val responder=thread(isDaemon=true) { server.accept().use { socket ->
            consume(socket);count.incrementAndGet()
            val output=socket.getOutputStream();output.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "+body.toByteArray().size+"\r\nConnection: close\r\n\r\n").toByteArray());output.flush();headers.countDown()
            Thread.sleep(8500);output.write(body.toByteArray());output.flush()
        } }
        val worker=CoroutineScope(SupervisorJob()+Dispatchers.IO);val ui=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        val trace=LifeTransportAudit.begin("delayed")
        try {
            val frontend=OkHttpClient();val background=client(frontend)
            val env=envelope("delayed");val pending=worker.async { OpenAIProvider(background).generateText(ProviderSetting.OpenAI(baseUrl="http://127.0.0.1:"+server.localPort,apiKey="fixture"),env.messages,env.params) }
            assertTrue(headers.await(5,TimeUnit.SECONDS));ui.cancel();frontend.dispatcher.cancelAll()
            val result=withTimeout(14000) { pending.await() }
            assertEquals(269,result.usage!!.completionTokens)
            assertEquals("max_tokens=128",trace.wireLimit)
            assertEquals(1,count.get());assertEquals(1,trace.attempts.get());assertEquals(200,trace.status)
        } finally { worker.cancel();ui.cancel();LifeTransportAudit.end("delayed",trace);server.close();responder.join(1000) }
    }
    @Test fun provider503WithRetryAfterZeroIsOneLocalHttpAttemptUnderNativeRetryPolicy() = runBlocking {
        val server=ServerSocket(0).apply { soTimeout=2500 };val count=AtomicInteger()
        val responder=thread(isDaemon=true) { try { while(true) server.accept().use { socket ->
            consume(socket);count.incrementAndGet();socket.getOutputStream().write("HTTP/1.1 503 Unavailable\r\nRetry-After: 0\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}".toByteArray())
        } } catch(_: SocketTimeoutException) {} catch(_: java.net.SocketException) {} }
        val trace=LifeTransportAudit.begin("503")
        try {
            val env=envelope("503")
            try { withRetry(RetryPolicy.NETWORK.copy(initialDelay=kotlin.time.Duration.ZERO)) {
                OpenAIProvider(client()).generateText(ProviderSetting.OpenAI(baseUrl="http://127.0.0.1:"+server.localPort,apiKey="fixture"),env.messages,env.params)
            };fail("expected provider refusal") } catch(e: ProviderHttpException) { assertEquals(503,e.statusCode) }
            assertEquals(1,count.get());assertEquals(1,trace.attempts.get());assertNotNull(trace.attemptId)
        } finally { LifeTransportAudit.end("503",trace);server.close();responder.join(1000) }
    }
}
