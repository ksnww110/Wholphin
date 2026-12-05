package com.github.damontecres.wholphin.services

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import timber.log.Timber
import java.io.IOException

/** The video client starts with the credentials already present in the media or subtitle URL. */
internal class MediaRedirectInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        var request = chain.request()
        val initialUrl = request.url
        val credentials = mutableSetOf<String>()
        repeat(MAX_REDIRECTS + 1) { hop ->
            if (request.url.sharesOrigin(initialUrl) || initialUrl.upgradesTo(request.url)) {
                request.url.queryParameterNames
                    .filter { it.lowercase() in JELLYFIN_QUERY_CREDENTIALS }
                    .flatMap(request.url::queryParameterValues)
                    .filterNotNull()
                    .filterTo(credentials) { it.isNotEmpty() }
            }
            val response = chain.proceed(request)
            if (response.code !in REDIRECT_CODES || request.method !in MEDIA_METHODS) return response
            val target = response.header("Location")?.let(request.url::resolve)
            Timber.d("Media redirect status=%s hop=%s targetProtocol=%s", response.code, hop + 1, target?.scheme)
            if (target == null) return response
            if (request.url.isHttps && !target.isHttps) return response
            if (hop == MAX_REDIRECTS) {
                response.close()
                throw IOException("Too many media redirects")
            }

            if (request.url.sharesOrigin(target)) {
                request = request.newBuilder().url(target).build()
            } else {
                // Preserve the third-party Location's own signing parameters. Reject credentials
                // copied from the previous request, including into a different parameter or path.
                val sameHostUpgrade = request.url.upgradesTo(target)
                val targetParts =
                    target.pathSegments + target.queryParameterNames +
                        (0 until target.querySize).map { target.queryParameterValue(it).orEmpty() } +
                        listOf(target.host, target.username, target.password, target.fragment.orEmpty())
                if (!sameHostUpgrade && credentials.any { credential -> targetParts.any { credential in it } }) return response
                request =
                    Request
                        .Builder()
                        .url(target)
                        .method(request.method, null)
                        .apply {
                            FORWARDED_HEADERS.forEach { name ->
                                request.headers(name).forEach { addHeader(name, it) }
                            }
                        }.build()
            }
            response.close()
        }
        error("Unreachable redirect state")
    }

    private fun HttpUrl.sharesOrigin(other: HttpUrl) = scheme == other.scheme && host == other.host && port == other.port

    private fun HttpUrl.upgradesTo(other: HttpUrl) = !isHttps && other.isHttps && host == other.host && port == 80 && other.port == 443

    private companion object {
        const val MAX_REDIRECTS = 20
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        val MEDIA_METHODS = setOf("GET", "HEAD")
        val JELLYFIN_QUERY_CREDENTIALS = setOf("api_key", "apikey", "access_token", "accesstoken")
        val FORWARDED_HEADERS = listOf("Range", "Accept", "Accept-Encoding", "User-Agent")
    }
}
