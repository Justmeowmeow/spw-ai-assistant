// SPDX-FileCopyrightText: 2026 salt-workshop contributors
// SPDX-License-Identifier: GPL-3.0-only
// Adapted 2026-12-04 from SPW-Tag-Workbench afde95fd7cd136a6fc9ddb1216645ab4c4c0c2d2.
// Changes: synchronous injectable transport, metadata/artwork URL queries, all artists,
// native genre validation, explicit match evidence; no inferred album artist or writes.
package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/** 查询只产出带出处的候选；是否采用、修改哪些字段仍经现有编辑预览与确认。 */
internal class MetadataSourceClient(
    private val request: (String, String?, Map<String, String>) -> JSONObject = ::requestMetadataJson
) {
    companion object {
        val sources = linkedMapOf("itunes" to "iTunes", "netease" to "网易云音乐")
        fun validateSources(args: JSONObject) {
            val values = args.optJSONArray("sources") ?: return
            if (values.length() !in 1..sources.size) throw InvalidToolCall("sources 请选择 1–${sources.size} 个元数据源。")
            if ((0 until values.length()).any { values.getString(it) !in sources })
                throw InvalidToolCall("不支持的元数据源，请使用 ${sources.keys.joinToString("、")}。")
        }
    }

    fun search(entry: TrackEntry, args: JSONObject, genres: List<HostMetadataGenre>, onStatus: (String) -> Unit): DirectToolResult {
        val selected = args.optJSONArray("sources")?.let { values ->
            (0 until values.length()).map { values.getString(it) }.distinct()
        } ?: sources.keys.toList()
        val limit = args.optInt("limit", 5)
        val track = entry.item
        val keyword = listOf(track.title, track.artist).filter { it.isNotBlank() }.joinToString(" ").trim()
        if (keyword.isEmpty()) return DirectToolResult(false, "歌曲缺少标题和艺术家，请先修正搜索信息。")
        val errors = JSONObject()
        val counts = JSONObject()
        val candidates = mutableListOf<JSONObject>()
        var responded = 0
        for (id in selected) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("元数据查询已取消")
            onStatus("正在查询${sources.getValue(id)}的元数据…")
            try {
                val items = when (id) {
                    "itunes" -> {
                        val json = request("https://itunes.apple.com/search?term=${encode(keyword)}&media=music&entity=song&limit=25", null, emptyMap())
                        if (!json.has("results")) throw JSONException("missing results")
                        json.getJSONArray("results").objects().mapNotNull(::itunesCandidate)
                    }
                    "netease" -> {
                        val json = request("https://music.163.com/api/cloudsearch/pc",
                            "s=${encode(keyword)}&type=1&offset=0&limit=25",
                            mapOf("Referer" to "https://music.163.com/", "Cookie" to "appver=2.0.2"))
                        if (json.optInt("code") != 200) throw IOException("service rejected")
                        val songs = json.optJSONObject("result")?.optJSONArray("songs")
                        if (songs == null && json.optJSONObject("result")?.optInt("songCount", -1) != 0)
                            throw JSONException("missing songs")
                        songs?.objects().orEmpty().mapNotNull(::neteaseCandidate)
                    }
                    else -> error("未实现的元数据源：$id")
                }
                responded++
                counts.put(id, items.size)
                candidates += items.map { candidate ->
                    val fields = candidate.getJSONObject("fields")
                    val rawGenre = candidate.optString("source_genre")
                    if (rawGenre.isNotBlank()) {
                        val native = genres.singleOrNull { (it.aliases + it.value).any { alias -> alias.equals(rawGenre, true) } }
                        if (native != null) fields.put("genre", native.value)
                    }
                    val titleMatch = normalized(fields.optString("title")) == normalized(track.title)
                    val artistMatch = track.artist.isNotBlank() && normalized(fields.optString("artist")) == normalized(track.artist)
                    val albumMatch = track.album.isNotBlank() && normalized(fields.optString("album")) == normalized(track.album)
                    val duration = candidate.optLong("duration_ms")
                    val delta = if (duration > 0 && track.duration > 0) abs(duration - track.duration) else null
                    candidate.put("source", id).put("source_label", sources.getValue(id))
                        .put("match", JSONObject().put("title_exact", titleMatch).put("artist_exact", artistMatch)
                            .put("album_exact", albumMatch).put("duration_difference_ms", delta ?: JSONObject.NULL))
                        .put("needs_review", !titleMatch || !artistMatch || !albumMatch || (delta != null && delta > 3000))
                }
            } catch (error: IOException) {
                if (Thread.currentThread().isInterrupted || error is InterruptedIOException && error !is java.net.SocketTimeoutException) throw error
                AuraLog.warn("元数据源 $id 查询失败（${error.javaClass.simpleName}）")
                errors.put(id, "网络或服务不可用，本次未取得结果")
            } catch (error: JSONException) {
                AuraLog.warn("元数据源 $id 响应无效（${error.javaClass.simpleName}）")
                errors.put(id, "服务响应格式异常，本次未取得结果")
            }
        }
        val sorted = candidates.sortedWith(compareByDescending<JSONObject> { it.getJSONObject("match").getBoolean("title_exact") }
            .thenByDescending { it.getJSONObject("match").getBoolean("artist_exact") }
            .thenByDescending { it.getJSONObject("match").getBoolean("album_exact") }
            .thenBy { it.getJSONObject("match").optLong("duration_difference_ms", Long.MAX_VALUE) })
            .take(limit)
        return DirectToolResult(responded > 0, JSONObject().put("track_index", entry.index)
            .put("candidates", JSONArray(sorted)).put("source_errors", errors).put("queried_sources", JSONArray(selected))
            .put("source_counts", counts)
            .put("note", "仅为在线候选，尚未修改文件。核对标题、艺术家、专辑、版本与时长；保留 Live/混音等版本信息，不按排名自动采用。源流派未被 SPW 原生目录识别时只在 source_genre 展示，不得直接写入。确定字段后用 edit_track_metadata 预览并确认原 action_id；没有的字段不要补造。")
            .toString(2))
    }

    internal fun itunesCandidate(item: JSONObject): JSONObject? {
        if (item.optString("trackName").isBlank()) return null
        val fields = JSONObject().put("title", item.getString("trackName"))
        putText(fields, "artist", item.optString("artistName"))
        putText(fields, "album", item.optString("collectionName"))
        val year = parseYear(item.optString("releaseDate"))
        if (year in 1..9999) fields.put("year", year.toString().padStart(4, '0'))
        mapOf("trackNumber" to "track_number", "trackCount" to "track_total", "discNumber" to "disc_number", "discCount" to "disc_total")
            .forEach { (remote, local) -> item.optInt(remote).takeIf { it in 1..9999 }?.let { fields.put(local, it.toString()) } }
        return JSONObject().put("source_id", item.opt("trackId")?.toString().orEmpty()).put("fields", fields)
            .put("artwork_url", item.optString("artworkUrl100").replace("100x100bb", "1000x1000bb"))
            .put("duration_ms", item.optLong("trackTimeMillis")).put("source_genre", item.optString("primaryGenreName"))
    }

    internal fun neteaseCandidate(item: JSONObject): JSONObject? {
        if (item.optString("name").isBlank() || !item.has("id")) return null
        val fields = JSONObject().put("title", item.getString("name"))
        val artists = item.optJSONArray("ar") ?: item.optJSONArray("artists")
        putText(fields, "artist", artists?.objects().orEmpty().map { it.optString("name") }.filter { it.isNotBlank() }.joinToString("/"))
        val album = item.optJSONObject("al") ?: item.optJSONObject("album")
        putText(fields, "album", album?.optString("name").orEmpty())
        return JSONObject().put("source_id", item.get("id").toString()).put("fields", fields)
            .put("artwork_url", album?.optString("picUrl").orEmpty())
            .put("duration_ms", item.optLong("dt", item.optLong("duration")))
    }

    internal fun parseYear(raw: String): Int {
        val text = raw.trim()
        if (text.length >= 5 && text[4] in "-/") return text.take(4).toIntOrNull() ?: 0
        val parts = text.substringBefore(' ').split('/')
        return if (parts.size == 3) parts[2].take(4).toIntOrNull() ?: 0 else 0
    }

    private fun normalized(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT).trim().replace(Regex("\\s+"), " ")
    private fun putText(fields: JSONObject, key: String, value: String) { if (value.isNotBlank()) fields.put(key, value) }
    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
}

private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8)

private fun requestMetadataJson(url: String, form: String?, headers: Map<String, String>): JSONObject {
    val conn = URI.create(url).toURL().openConnection() as HttpURLConnection
    try {
        conn.connectTimeout = 5000
        conn.readTimeout = 8000
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("User-Agent", BuildInfo.USER_AGENT)
        conn.setRequestProperty("Accept", "application/json")
        headers.forEach { (key, value) -> conn.setRequestProperty(key, value) }
        if (form != null) {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
            conn.outputStream.use { it.write(form.toByteArray(Charsets.UTF_8)) }
        }
        if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
        val bytes = conn.inputStream.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedIOException("元数据查询已取消")
                val count = input.read(buffer)
                if (count == -1) break
                if (output.size() + count > 2 * 1024 * 1024) throw IOException("元数据响应过大")
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        return JSONObject(bytes.toString(Charsets.UTF_8))
    } finally { conn.disconnect() }
}
