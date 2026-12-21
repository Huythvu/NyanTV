package com.nyantv.data

import com.nyantv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

// Deliberately omit generated toString methods for objects containing credentials.
class PairSession(val id: String, val pin: String, val pollKey: String, val verifyUrl: String, val provider: String)
class PairTokens(val access: String, val refresh: String?)

sealed interface PollResult {
    data object Pending : PollResult
    class Done(val tokens: PairTokens) : PollResult
    data object Expired : PollResult
    data object Failed : PollResult
}

internal fun pairingOrigin(value: String): String? {
    val url = value.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.query != null || url.fragment != null || url.encodedPath != "/") return null
    return url.toString().removeSuffix("/")
}

internal fun parsePairSession(origin: String, provider: String, body: JsonObject): PairSession? {
    fun field(name: String) = body[name]?.jsonPrimitive?.contentOrNull.orEmpty()
    val id = field("id")
    val key = field("pollKey")
    val pin = field("pin")
    if (!id.matches(Regex("[a-f0-9]{32}")) || !key.matches(Regex("[a-f0-9]{64}")) ||
        !pin.matches(Regex("[0-9]{6}"))) return null
    return PairSession(id, pin, key, "$origin/pair?id=$id", provider)
}

class PairingClient(baseUrl: String = BuildConfig.PAIR_BASE_URL) {
    val origin = pairingOrigin(baseUrl)
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(18, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()

    private suspend fun post(path: String, key: String? = null, body: String = "{}"): JsonObject =
        withContext(Dispatchers.IO) {
            val request = Request.Builder().url(requireNotNull(origin) + path)
                .post(body.toRequestBody("application/json".toMediaType()))
                .apply { if (key != null) header("Authorization", "Bearer $key") }.build()
            http.newCall(request).execute().use { response ->
                if (response.code == 410) return@use buildJsonObject { put("status", "expired") }
                if (!response.isSuccessful) throw IOException("Pairing HTTP ${response.code}")
                Json.parseToJsonElement(response.body.string()).jsonObject
            }
        }

    suspend fun newSession(provider: String): PairSession? {
        require(provider == "mal" || provider == "anilist")
        val base = origin ?: return null
        return parsePairSession(base, provider, post("/pair/new?provider=$provider"))
    }

    private fun tokens(o: JsonObject): PairTokens {
        val token = o["accessToken"]?.jsonPrimitive?.contentOrNull
        require(!token.isNullOrBlank())
        return PairTokens(token, o["refreshToken"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() })
    }

    suspend fun poll(session: PairSession): PollResult {
        val result = post("/pair/poll?id=${session.id}", session.pollKey)
        return when (result["status"]?.jsonPrimitive?.contentOrNull) {
            "done" -> if (result["provider"]?.jsonPrimitive?.contentOrNull == session.provider)
                PollResult.Done(tokens(result)) else PollResult.Failed
            "expired" -> PollResult.Expired
            "pending" -> PollResult.Pending
            else -> PollResult.Failed
        }
    }

    fun cancel(session: PairSession) {
        val request = Request.Builder().url("$origin/pair?id=${session.id}")
            .header("Authorization", "Bearer ${session.pollKey}").delete().build()
        http.newCall(request).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: IOException) = Unit
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) = response.close()
        })
    }

    suspend fun refreshMal(refresh: String): PairTokens =
        tokens(post("/refresh/mal", body = buildJsonObject { put("refreshToken", refresh) }.toString()))
}
