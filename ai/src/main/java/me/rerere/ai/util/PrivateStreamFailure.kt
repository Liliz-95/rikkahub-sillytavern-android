package me.rerere.ai.util

import me.rerere.ai.provider.ProviderHttpException
import okhttp3.Response
import java.io.IOException

/** Preserve rejection metadata for private background calls without printing response bodies. */
internal fun privateStreamFailure(cause: Throwable?, response: Response?): Throwable {
    if (response != null && !response.isSuccessful) {
        val body = runCatching { response.body.string() }.getOrDefault("")
        return ProviderHttpException.from(response.code, response.headers, body, privateContent = true)
    }
    return cause ?: IOException("Private provider stream ended without a complete response")
}
