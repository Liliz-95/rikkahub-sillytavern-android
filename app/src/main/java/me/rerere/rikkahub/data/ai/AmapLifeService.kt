package me.rerere.rikkahub.data.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import me.rerere.rikkahub.utils.SecretCipher
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit

typealias LifePlace = cn.linchuan.life.VerifiedPlace
data class LifeRoute(val distanceMeters: Long, val durationSeconds: Long, val fetchedAt: Long)

/** Official Web API only. No GPS permission, arbitrary URL, model-visible key or implicit network calls. */
class AmapLifeService(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("linchuan_amap_private", Context.MODE_PRIVATE)
    private val http = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).retryOnConnectionFailure(false)
        .followRedirects(false).followSslRedirects(false).build()
    fun configured(): Boolean = preferences.contains("key")
    fun configure(key: String, dailyLimit: Int = 200, monthlyLimit: Int = 3000) {
        require(dailyLimit in 0..100000 && monthlyLimit in 0..1000000)
        val editor = preferences.edit().putInt("daily_limit", dailyLimit).putInt("monthly_limit", monthlyLimit)
        if (key.isBlank()) editor.remove("key") else editor.putString("key", SecretCipher.encrypt(key.trim()))
        check(editor.commit())
    }
    fun usage(): String {
        val day = LocalDate.now(ZoneOffset.UTC).toString()
        return "今日 ${preferences.getInt("usage:$day", 0)} / ${preferences.getInt("daily_limit", 200)}，本月 ${preferences.getInt("usage:${day.take(7)}", 0)} / ${preferences.getInt("monthly_limit", 3000)}（UTC结算）"
    }
    suspend fun search(query: String, region: String): List<LifePlace> {
        require(query.isNotBlank() && query.length <= 100 && region.isNotBlank())
        return places(call("/v5/place/text", mapOf("keywords" to query, "region" to region, "city_limit" to "true", "page_size" to "5")))
    }
    suspend fun detail(id: String): List<LifePlace> = places(call("/v5/place/detail", mapOf("id" to id)))
    suspend fun photos(id: String): List<String> {
        val result=call("/v5/place/detail",mapOf("id" to id,"show_fields" to "photos"))
        return (result["pois"] as? JsonArray).orEmpty().flatMap { poi ->
            (poi.jsonObject["photos"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.get("url")?.jsonPrimitive?.contentOrNull }
        }.take(10)
    }
    suspend fun geocode(address: String, city: String): JsonObject =
        call("/v3/geocode/geo", mapOf("address" to address, "city" to city))
    suspend fun reverse(longitude: Double, latitude: Double): JsonObject =
        call("/v3/geocode/regeo", mapOf("location" to coordinates(longitude, latitude)))
    suspend fun route(from: LifePlace, to: LifePlace, mode: String, city: String): LifeRoute {
        val path = when (mode) {
            "walking" -> "/v3/direction/walking"
            "driving" -> "/v3/direction/driving"
            "transit" -> "/v3/direction/transit/integrated"
            else -> error("不支持的交通方式")
        }
        val result = call(path, mapOf("origin" to coordinates(from.longitude, from.latitude),
            "destination" to coordinates(to.longitude, to.latitude), "city" to city, "cityd" to city), ttl = 3600000)
        val route = result["route"]?.jsonObject ?: error("路线数据缺失")
        val candidate = (route[if (mode == "transit") "transits" else "paths"] as? JsonArray)
            ?.firstOrNull()?.jsonObject ?: error("无可用路线")
        val distance = candidate["distance"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: error("距离未知")
        val duration = candidate["duration"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: error("时长未知")
        require(distance in 0..20000000 && duration in 0..TimeUnit.DAYS.toSeconds(7))
        return LifeRoute(distance, duration, result["_linchuan_fetched_at"]?.jsonPrimitive?.longOrNull ?: 0)
    }
    private suspend fun call(path: String, params: Map<String, String>, ttl: Long = 86400000): JsonObject = withContext(Dispatchers.IO) {
        val secret = preferences.getString("key", null) ?: error("高德未配置，地图相关功能已暂停")
        val identity = path + params.toSortedMap().toString() + secret
        val hash = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
        val now = System.currentTimeMillis()
        val savedAt = preferences.getLong("time:$hash", 0)
        if (now >= savedAt && now - savedAt < ttl) preferences.getString("cache:$hash", null)?.let {
            return@withContext Json.parseToJsonElement(it).jsonObject
        }
        synchronized(lock) {
            val day = LocalDate.now(ZoneOffset.UTC).toString()
            val month = day.take(7)
            val daily = preferences.getInt("usage:$day", 0)
            val monthly = preferences.getInt("usage:$month", 0)
            check(daily < preferences.getInt("daily_limit", 200) && monthly < preferences.getInt("monthly_limit", 3000)) { "高德调用预算不足" }
            check(preferences.edit().putInt("usage:$day", daily + 1).putInt("usage:$month", monthly + 1).commit())
        }
        val url = "https://restapi.amap.com".toHttpUrl().newBuilder().encodedPath(path)
        params.forEach { (name, value) -> url.addQueryParameter(name, value) }
        url.addQueryParameter("key", SecretCipher.decrypt(secret)).addQueryParameter("output", "json")
        val response = try {
            http.newCall(Request.Builder().url(url.build()).build()).execute().use { result ->
                check(result.isSuccessful) { "高德服务暂不可用" }
                Json.parseToJsonElement(result.body.string()).jsonObject
            }
        } catch (_: java.io.IOException) { error("高德网络请求失败，未自动重试") }
        check(response["status"]?.jsonPrimitive?.contentOrNull == "1") { "高德拒绝请求，请检查 Key 类型、权限及配额" }
        val saved = JsonObject(response + ("_linchuan_fetched_at" to JsonPrimitive(now)))
        preferences.edit().putString("cache:$hash", saved.toString()).putLong("time:$hash", now).apply()
        saved
    }
    companion object {
        private val lock = Any()
        fun coordinates(longitude: Double, latitude: Double): String {
            require(longitude.isFinite() && latitude.isFinite() && longitude in -180.0..180.0 && latitude in -90.0..90.0)
            return String.format(java.util.Locale.US, "%.6f,%.6f", longitude, latitude)
        }
        fun places(response: JsonObject): List<LifePlace> = (response["pois"] as? JsonArray).orEmpty().map { element ->
            val poi = element.jsonObject
            fun text(key: String) = (poi[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val position = text("location").split(',')
            require(position.size == 2)
            val longitude = position[0].toDouble()
            val latitude = position[1].toDouble()
            coordinates(longitude, latitude)
            LifePlace(text("id"), text("name"), text("address"), longitude, latitude)
        }
    }
}
