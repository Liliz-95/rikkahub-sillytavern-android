package me.rerere.ai.provider

import okhttp3.Headers
import java.io.IOException
import java.util.Locale

enum class ProviderRejection(val detail: String) {
    REASONING_REJECTED("供应商不支持当前推理参数；选择自动兼容或其明确支持的档位。"),
    HTTP_BAD_REQUEST("供应商拒绝请求参数。"),
    HTTP_UNAUTHORIZED("供应商认证失败，请检查配置。"),
    HTTP_FORBIDDEN("供应商拒绝访问，请检查权限与模型可用性。"),
    HTTP_RATE_LIMIT("供应商限流或配额不足，未自动重试。"),
    HTTP_TIMEOUT("供应商返回请求超时，结果和费用可能未确认。"),
    HTTP_CONTEXT_LIMIT("供应商拒绝上下文或载荷长度。"),
    HTTP_PROVIDER_FAILURE("供应商服务失败，未自动重试。"),
    HTTP_REQUEST_REJECTED("供应商拒绝请求，未自动重试。")
}

/** Typed metadata lets background diagnostics retain HTTP status/identity without storing response text. */
class ProviderHttpException(val statusCode: Int, val requestId: String?, val rejection: ProviderRejection,
    message: String) : IOException(message) {
    companion object {
        fun from(status: Int, headers: Headers, body: String, privateContent: Boolean): ProviderHttpException {
            val text = body.lowercase(Locale.ROOT)
            val rejection = when {
                status in setOf(400, 422) && ("reasoning" in text || "thinking" in text) &&
                    ("not supported" in text || "unsupported" in text || "invalid" in text) -> ProviderRejection.REASONING_REJECTED
                status in setOf(400, 413, 422) && ("context_length" in text || "context length" in text || "too many tokens" in text || status == 413) -> ProviderRejection.HTTP_CONTEXT_LIMIT
                status == 400 || status == 422 -> ProviderRejection.HTTP_BAD_REQUEST
                status == 401 -> ProviderRejection.HTTP_UNAUTHORIZED
                status == 403 -> ProviderRejection.HTTP_FORBIDDEN
                status == 408 || status == 504 -> ProviderRejection.HTTP_TIMEOUT
                status == 429 -> ProviderRejection.HTTP_RATE_LIMIT
                status in 500..599 -> ProviderRejection.HTTP_PROVIDER_FAILURE
                else -> ProviderRejection.HTTP_REQUEST_REJECTED
            }
            val id = headers["x-request-id"] ?: headers["request-id"] ?: headers["x-correlation-id"]
            val message = if (privateContent) "HTTP $status: ${rejection.name}" else "Failed to get response: $status $body"
            return ProviderHttpException(status, id?.take(200), rejection, message)
        }
    }
}
