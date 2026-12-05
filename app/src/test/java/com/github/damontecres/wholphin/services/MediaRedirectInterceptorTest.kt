package com.github.damontecres.wholphin.services

import com.sun.net.httpserver.HttpServer
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress

class MediaRedirectInterceptorTest {
    @Test
    fun upgradesAndPreservesSeekForEachMediaRedirect() {
        for (code in listOf(301, 302, 303, 307, 308)) {
            val requests = mutableListOf<Request>()
            val client =
                client { request ->
                    requests.add(request)
                    if (requests.size == 1) {
                        response(request, code, "https://media.example/video.mkv?signature=cdn-signature")
                    } else {
                        response(request, 206)
                    }
                }
            val request =
                Request
                    .Builder()
                    .url("http://jellyfin.example/Videos/1/stream?api_key=jellyfin-secret")
                    .header("Range", "bytes=1000-1999")
                    .header("Authorization", "MediaBrowser Token=jellyfin-secret")
                    .header("X-Emby-Token", "jellyfin-secret")
                    .header("X-MediaBrowser-Token", "jellyfin-secret")
                    .header("Cookie", "session=jellyfin-secret")
                    .build()

            client.newCall(request).execute().use { assertEquals(206, it.code) }
            val redirected = requests.last()
            assertEquals("media.example", redirected.url.host)
            assertEquals("bytes=1000-1999", redirected.header("Range"))
            assertEquals("cdn-signature", redirected.url.queryParameter("signature"))
            for (name in listOf("Authorization", "X-Emby-Token", "X-MediaBrowser-Token", "Cookie")) {
                assertNull(redirected.header(name))
            }
            assertNull(redirected.url.queryParameter("api_key"))
        }
    }

    @Test
    fun followsARedirectAndReadsTheRequestedBytesOverHttp() {
        val bytes = "0123456789"
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/start") { response ->
            response.responseHeaders.add("Location", "/video")
            response.sendResponseHeaders(302, -1)
            response.close()
        }
        server.createContext("/video") { response ->
            if (response.requestHeaders.getFirst("Range") == "bytes=2-4") {
                val sample = bytes.substring(2, 5).toByteArray()
                response.responseHeaders.add("Content-Range", "bytes 2-4/10")
                response.sendResponseHeaders(206, sample.size.toLong())
                response.responseBody.use { it.write(sample) }
            } else {
                response.sendResponseHeaders(416, -1)
            }
            response.close()
        }
        server.start()
        try {
            val client =
                OkHttpClient
                    .Builder()
                    .followRedirects(false)
                    .addInterceptor(MediaRedirectInterceptor())
                    .build()
            val request =
                Request
                    .Builder()
                    .url("http://127.0.0.1:${server.address.port}/start")
                    .header("Range", "bytes=2-4")
                    .build()
            client.newCall(request).execute().use {
                assertEquals(206, it.code)
                assertEquals("234", it.body.string())
            }
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun permitsTheSameHostsStandardHttpsUpgrade() {
        val client =
            client { request ->
                if (request.url.isHttps) {
                    assertEquals("secret", request.url.queryParameter("api_key"))
                    assertNull(request.header("Authorization"))
                    response(request, 200)
                } else {
                    response(request, 308, "https://jellyfin.example/video?api_key=secret")
                }
            }
        val request =
            Request
                .Builder()
                .url("http://jellyfin.example/video?api_key=secret")
                .header("Authorization", "MediaBrowser Token=secret")
                .build()
        client.newCall(request).execute().use { assertEquals(200, it.code) }
    }

    @Test
    fun refusesCredentialsCopiedAfterAnIntermediateRedirect() {
        val client =
            client { request ->
                if (request.url.encodedPath == "/video") {
                    response(request, 302, "/intermediate")
                } else {
                    response(request, 302, "https://cdn.example/media?copied=secret")
                }
            }
        val request = Request.Builder().url("https://jellyfin.example/video?api_key=secret").build()
        client.newCall(request).execute().use { assertEquals(302, it.code) }
    }

    @Test
    fun preservesACdnSignatureAcrossAnotherRedirect() {
        val client =
            client { request ->
                when (request.url.host) {
                    "jellyfin.example" -> {
                        response(request, 302, "https://cdn.example/video?api_key=signed")
                    }

                    "cdn.example" -> {
                        response(request, 307, "https://edge.example/file?api_key=signed")
                    }

                    else -> {
                        assertEquals("signed", request.url.queryParameter("api_key"))
                        response(request, 206)
                    }
                }
            }
        val request = Request.Builder().url("https://jellyfin.example/video?api_key=jellyfin-secret").build()
        client.newCall(request).execute().use { assertEquals(206, it.code) }
    }

    @Test
    fun preservesRelativeSameOriginSubtitleRedirect() {
        val requests = mutableListOf<Request>()
        val client =
            client { request ->
                requests.add(request)
                if (requests.size == 1) response(request, 302, "../track.srt?api_key=secret") else response(request, 200)
            }

        val request = Request.Builder().url("https://jellyfin.example/Subtitles/temp/1").build()
        client.newCall(request).execute().use { assertEquals(200, it.code) }
        assertEquals("https://jellyfin.example/Subtitles/track.srt?api_key=secret", requests.last().url.toString())
    }

    @Test
    fun refusesDowngradeAndForwardedQueryCredentials() {
        for (location in listOf("http://jellyfin.example/video.mkv", "https://media.example/video?copied=secret")) {
            var count = 0
            val client =
                client { request ->
                    count++
                    response(request, 302, location)
                }
            val request = Request.Builder().url("https://jellyfin.example/video?api_key=secret").build()
            client.newCall(request).execute().use { assertEquals(302, it.code) }
            assertEquals(1, count)
        }
    }

    @Test
    fun limitsRedirectLoops() {
        val client = client { response(it, 302, it.url.toString()) }
        val request = Request.Builder().url("https://jellyfin.example/video").build()
        assertThrows(IOException::class.java) { client.newCall(request).execute().close() }
    }

    private fun client(reply: (Request) -> Response): OkHttpClient =
        OkHttpClient
            .Builder()
            .followRedirects(false)
            .addInterceptor(MediaRedirectInterceptor())
            .addInterceptor(Interceptor { reply(it.request()) })
            .build()

    private fun response(
        request: Request,
        code: Int,
        location: String? = null,
    ): Response =
        Response
            .Builder()
            .request(request)
            .code(code)
            .protocol(Protocol.HTTP_1_1)
            .message("Test")
            .body("".toResponseBody())
            .apply { location?.let { header("Location", it) } }
            .build()
}
