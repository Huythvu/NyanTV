package com.nyantv.update

import kotlinx.serialization.json.*

internal const val FEED = "https://api.github.com/repos/Huythvu/NyanTV/releases/latest"
private const val DOWNLOADS = "https://github.com/Huythvu/NyanTV/releases/download"

internal data class Release(
    val version: String,
    val notes: String,
    val url: String,
    val bytes: Long,
    val sha256: String,
)

private fun versionParts(version: String): List<Int> {
    require(version.matches(Regex("""[0-9]+\.[0-9]+\.[0-9]+""")))
    return version.split('.').map { it.toInt() }
}

internal fun isNewer(version: String, current: String): Boolean {
    val installed = versionParts(current)
    val latest = versionParts(version)
    for (i in installed.indices) if (latest[i] != installed[i]) return latest[i] > installed[i]
    return false
}

internal fun parseRelease(body: String): Release {
    val data = Json.parseToJsonElement(body).jsonObject
    require(!data.getValue("draft").jsonPrimitive.boolean && !data.getValue("prerelease").jsonPrimitive.boolean)
    val tag = data.getValue("tag_name").jsonPrimitive.content
    require(tag.startsWith("v"))
    val version = tag.drop(1)
    versionParts(version)
    val asset = data.getValue("assets").jsonArray.map { it.jsonObject }.single {
        it["name"]?.jsonPrimitive?.content == "NyanTV.apk" && it["state"]?.jsonPrimitive?.content == "uploaded"
    }
    val url = asset.getValue("browser_download_url").jsonPrimitive.content
    require(url == "$DOWNLOADS/$tag/NyanTV.apk")
    val bytes = asset.getValue("size").jsonPrimitive.long
    require(bytes in 1..160L * 1024 * 1024)
    val digest = asset.getValue("digest").jsonPrimitive.content
    require(digest.matches(Regex("sha256:[a-f0-9]{64}")))
    val notes = data["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
        .substringBefore("## Installation").removePrefix("## Highlights").trim().take(360)
    return Release(version, notes, url, bytes, digest.substringAfter(':'))
}

internal const val DAY_MS = 24 * 60 * 60 * 1000L

internal fun checkDue(now: Long, last: Long) = last <= 0L || now < last || now - last >= DAY_MS
