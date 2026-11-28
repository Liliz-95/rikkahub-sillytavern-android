package me.rerere.rikkahub.data.ai

import okhttp3.Interceptor
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.*
import okio.Buffer

/** Counts actual local HTTP exchanges, not inferred provider-side channel retries. Never stores a request body. */
object LifeTransportAudit {
    class Trace {
        val attempts=AtomicInteger()
        @Volatile var attemptId: String?=null
        @Volatile var status: Int?=null
        @Volatile var headersAt: Long?=null
        @Volatile var wireLimit: String="未取得"
        fun summary()="本机HTTP次数="+attempts.get()+"；尝试ID="+attemptId.orEmpty()+"；响应头HTTP="+(status ?: "未知")+"；参数="+wireLimit
    }
    private val traces=ConcurrentHashMap<String,Trace>()
    fun begin(runId: String)=Trace().also { traces[lifeCorrelationId(runId)]=it }
    fun end(runId: String,trace: Trace) { traces.remove(lifeCorrelationId(runId),trace) }
    fun client(base: okhttp3.OkHttpClient)=base.newBuilder()
        .dispatcher(okhttp3.Dispatcher().apply { maxRequests=2;maxRequestsPerHost=2 })
        .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
        .callTimeout(2,java.util.concurrent.TimeUnit.MINUTES)
        .addInterceptor { chain ->
            val request=chain.request();val body=request.body
            val guarded=if(body==null)request else request.newBuilder().method(request.method,object: okhttp3.RequestBody() {
                override fun contentType()=body.contentType()
                override fun contentLength()=body.contentLength()
                override fun isOneShot()=true
                override fun writeTo(sink: okio.BufferedSink)=body.writeTo(sink)
            }).build()
            chain.proceed(guarded)
        }.addNetworkInterceptor(interceptor).build()
    val interceptor=Interceptor { chain ->
        val original=chain.request();val trace=original.header("X-Linchuan-Run-ID")?.let { traces[it] }
        if(trace==null)chain.proceed(original) else {
            val attempt=java.util.UUID.randomUUID().toString()
            trace.attempts.incrementAndGet();trace.attemptId=attempt
            val body=original.body
            if(body!=null && !body.isDuplex() && body.contentType()?.subtype=="json" && body.contentLength() in 0L..262144L) {
                trace.wireLimit=runCatching {
                    val buffer=Buffer();body.writeTo(buffer)
                    val root=Json.parseToJsonElement(buffer.readUtf8()).jsonObject
                    val key=listOf("max_tokens","max_completion_tokens","max_output_tokens").firstOrNull { root[it] is JsonPrimitive }
                    if(key!=null)key+"="+(root[key] as JsonPrimitive).intOrNull else "供应商专用参数"
                }.getOrDefault("不可读取")
            }
            chain.proceed(original.newBuilder().header("X-Linchuan-Attempt-ID",attempt).build()).also {
                trace.status=it.code;trace.headersAt=System.currentTimeMillis()
            }
        }
    }
}
