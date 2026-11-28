package me.rerere.search

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.TimeUnit

/** Scoped background adapter: native keys/roulette, no shared tools, retries, answers or raw documents. */
data class BackgroundSearchSource(val title: String,val url: String,val summary: String)
data class BackgroundImageSource(val url: String,val originalPage: String)
data class BackgroundSearchResult(val sources: List<BackgroundSearchSource>,val images: List<BackgroundImageSource>,val requestId: String?,val credits: Int?)
object BackgroundPublicNetwork {
    fun url(value: String): Boolean = runCatching { val u=URI(value); val h=u.host ?: return false
        u.scheme=="https" && u.userInfo==null && (u.port==-1 || u.port==443) && h.contains('.') && !h.endsWith(".local") && !h.endsWith(".internal") && !h.matches(Regex("[0-9.]+"))
    }.getOrDefault(false)
    val dns = Dns { host -> Dns.SYSTEM.lookup(host).also { values -> require(values.isNotEmpty() && values.all { a ->
        val bytes=a.address; val first=bytes[0].toInt() and 255; val second=bytes.getOrNull(1)?.toInt()?.and(255) ?: 0
        !a.isAnyLocalAddress && !a.isLoopbackAddress && !a.isLinkLocalAddress && !a.isSiteLocalAddress && !a.isMulticastAddress &&
            !(bytes.size==4 && (first==0 || first==100 && second in 64..127 || first==198 && second in 18..19 || first>=224)) &&
            !(bytes.size==16 && first in 252..253)
    }) { "BACKGROUND_PRIVATE_ADDRESS" } } }
    fun client(timeout: Int)=OkHttpClient.Builder().dns(dns).callTimeout(timeout.toLong(),TimeUnit.SECONDS)
        .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
    fun bytes(body: okhttp3.ResponseBody,limit: Int): ByteArray {
        require(body.contentLength()<=limit)
        val output=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192)
        body.byteStream().use { input -> while(true) { val n=input.read(buffer);if(n<0)break;require(output.size()+n<=limit);output.write(buffer,0,n) } }
        return output.toByteArray()
    }
}
object BackgroundTavily {
    suspend fun search(query: String,options: SearchServiceOptions.TavilyOptions,baseUrl: String,
        images: Boolean,language: String,country: String,safe: Boolean,timeout: Int): BackgroundSearchResult = withContext(Dispatchers.IO) {
        require(BackgroundPublicNetwork.url(baseUrl) && query.length in 2..120)
        val body=buildJsonObject { put("query",query);put("search_depth","basic");put("max_results",5)
            put("include_answer",false);put("include_raw_content",false);put("include_images",images)
            put("include_image_descriptions",false);put("include_usage",true);put("auto_parameters",false)
            put("language",language);put("safe_search",safe);if(country.isNotBlank())put("country",country) }
        val key=SearchService.keyRoulette.next(options.apiKey,options.id.toString())
        val req=Request.Builder().url(baseUrl.trimEnd('/')+"/search").header("Authorization","Bearer "+key)
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        BackgroundPublicNetwork.client(timeout).newCall(req).await().use { response ->
            check(response.isSuccessful) { "SEARCH_HTTP_"+response.code }
            parse(BackgroundPublicNetwork.bytes(response.body,1048576).decodeToString(),images)
        }
    }
    fun parse(contents: String,images: Boolean): BackgroundSearchResult {
            val root=Json.parseToJsonElement(contents).jsonObject
            fun JsonObject.text(k: String)=(this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val results=(root["results"] as? JsonArray).orEmpty().take(5).map { it.jsonObject }
            val sources=results.filter { BackgroundPublicNetwork.url(it.text("url")) }.map { BackgroundSearchSource(it.text("title").take(200),it.text("url"),it.text("content").take(1000)) }
            // Only per-result images have an established original page. Top-level URLs are not invented citations.
            val photos=if(!images)emptyList() else results.flatMap { result ->
                val page=result.text("url")
                (result["images"] as? JsonArray).orEmpty().mapNotNull { element ->
                    val url=if(element is JsonObject)element.text("url") else (element as? JsonPrimitive)?.contentOrNull.orEmpty()
                    if(BackgroundPublicNetwork.url(url) && BackgroundPublicNetwork.url(page))BackgroundImageSource(url,page) else null
                }
            }.take(10)
            return BackgroundSearchResult(sources,photos,root.text("request_id").take(200).ifBlank { null },(root["usage"] as? JsonObject)?.get("credits")?.jsonPrimitive?.doubleOrNull?.let { kotlin.math.ceil(it).toInt().coerceAtLeast(0) })
    }
}
