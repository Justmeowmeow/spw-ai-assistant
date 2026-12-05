// SPDX-License-Identifier: Apache-2.0
package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.text.Normalizer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlin.math.abs

/** 只读候选查询；网络响应先映射成记录，再与本地曲目比较，不产生写入命令。 */
internal class MetadataSourceClient(
    private val request: (String, String?, Map<String, String>) -> JSONObject = ::fetchMusicCatalog
) {
    companion object {
        val sources: Map<String, String> = linkedMapOf("itunes" to "iTunes", "netease" to "网易云音乐")

        fun validateSources(args: JSONObject) {
            if (!args.has("sources")) return
            val selected = args.optJSONArray("sources") ?: throw InvalidToolCall("sources 必须是来源数组。")
            if (selected.length() !in 1..sources.size) throw InvalidToolCall("请选择至少一个受支持的元数据来源。")
            val names = (0 until selected.length()).map { selected.getString(it) }
            if (names.distinct().size != names.size || names.any { it !in sources }) throw InvalidToolCall("元数据来源无效或重复。")
        }
    }

    fun search(entry: TrackEntry, args: JSONObject, genres: List<HostMetadataGenre>, onStatus: (String) -> Unit): DirectToolResult {
        validateSources(args)
        val count = args.optInt("limit", 5)
        if (count !in 1..10) throw InvalidToolCall("候选数量必须在 1–10 之间。")
        val chosen = args.optJSONArray("sources")?.let { values ->
            (0 until values.length()).map { values.getString(it) }
        } ?: sources.keys.toList()
        val query = listOf(entry.item.title, entry.item.artist).filter { it.isNotBlank() }.joinToString(" ")
        if (query.isBlank()) throw InvalidToolCall("歌曲没有可用于查询的标题或艺术家。")

        val candidates = mutableListOf<JSONObject>()
        val errors = JSONObject()
        var successfulSources = 0
        for (source in chosen) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("元数据查询已取消。")
            onStatus("正在查询${sources.getValue(source)}元数据候选...")
            try {
                val records = lookup(source, query, count)
                successfulSources++
                records.forEach { record -> candidates.add(compareCandidate(record, entry, genres)) }
            } catch (_: IOException) {
                errors.put(source, "来源请求失败，请稍后重试或选择其他来源。")
            } catch (_: JSONException) {
                errors.put(source, "来源返回格式异常，未将其当作空结果。")
            }
        }
        return DirectToolResult(successfulSources > 0, JSONObject()
            .put("track_index", entry.index)
            .put("candidates", JSONArray(candidates.sortedBy { it.getBoolean("needs_review") }.take(count)))
            .put("source_errors", errors)
            .put("notice", "候选仅供核对，不会自动采用或写入；修改仍需预览并确认。")
            .toString())
    }

    private fun lookup(source: String, query: String, count: Int): List<CatalogSong> {
        val payload = when (source) {
            "itunes" -> request("https://itunes.apple.com/search?" + formEncode(linkedMapOf(
                "term" to query, "country" to "CN", "media" to "music", "entity" to "song", "limit" to count.toString()
            )), null, emptyMap())
            else -> request("https://music.163.com/api/cloudsearch/pc", formEncode(linkedMapOf(
                "s" to query, "type" to "1", "limit" to count.toString(), "offset" to "0"
            )), mapOf("Referer" to "https://music.163.com/"))
        }
        val rows = if (source == "itunes") payload.getJSONArray("results") else {
            if (payload.getInt("code") != 200) throw IOException("元数据来源拒绝请求。")
            val result = payload.getJSONObject("result")
            if (!result.has("songs") && result.optInt("songCount", -1) == 0) JSONArray() else result.getJSONArray("songs")
        }
        return (0 until minOf(rows.length(), count)).mapNotNull { index ->
            val row = rows.getJSONObject(index)
            if (source == "itunes") appleSong(row) else neteaseSong(row)
        }
    }

    private data class CatalogSong(
        val source: String,
        val id: String,
        val fields: Map<String, String>,
        val durationMs: Long,
        val genre: String = "",
        val artwork: String = "",
        val page: String = ""
    )

    private fun appleSong(row: JSONObject): CatalogSong? {
        val fields = linkedMapOf<String, String>()
        for ((target, wire) in listOf("title" to "trackName", "artist" to "artistName", "album" to "collectionName")) {
            row.optString(wire).takeIf(String::isNotBlank)?.let { fields[target] = it }
        }
        val year = parseYear(row.optString("releaseDate"))
        if (year > 0) fields["year"] = year.toString()
        for ((target, wire) in listOf("track_number" to "trackNumber", "track_total" to "trackCount", "disc_number" to "discNumber", "disc_total" to "discCount")) {
            row.optInt(wire).takeIf { it > 0 }?.let { fields[target] = it.toString() }
        }
        val id = row.opt("trackId")?.takeUnless { it == JSONObject.NULL }?.toString().orEmpty()
        if (id.isBlank() || fields["title"].isNullOrBlank()) return null
        val artwork = catalogArtwork(row.optString("artworkUrl100"))
            .replace(Regex("(?<=/)100x100bb(?=\\.)"), "1000x1000bb")
        return CatalogSong("itunes", id, fields, row.optLong("trackTimeMillis"), row.optString("primaryGenreName"),
            artwork, row.optString("trackViewUrl"))
    }

    private fun neteaseSong(row: JSONObject): CatalogSong? {
        val fields = linkedMapOf<String, String>()
        row.optString("name").takeIf(String::isNotBlank)?.let { fields["title"] = it }
        val artists = row.optJSONArray("ar") ?: row.optJSONArray("artists")
        if (artists != null) {
            val names = (0 until artists.length()).mapNotNull { index ->
                artists.getJSONObject(index).optString("name").takeIf(String::isNotBlank)
            }
            if (names.isNotEmpty()) fields["artist"] = names.joinToString("/")
        }
        val album = row.optJSONObject("al") ?: row.optJSONObject("album")
        album?.optString("name")?.takeIf(String::isNotBlank)?.let { fields["album"] = it }
        val id = row.opt("id")?.takeUnless { it == JSONObject.NULL }?.toString().orEmpty()
        if (id.isBlank() || fields["title"].isNullOrBlank()) return null
        return CatalogSong("netease", id, fields, row.optLong("dt", row.optLong("duration")),
            artwork = catalogArtwork(album?.optString("picUrl").orEmpty()),
            page = "https://music.163.com/song?id=$id")
    }

    private fun compareCandidate(song: CatalogSong, entry: TrackEntry, genres: List<HostMetadataGenre>): JSONObject {
        val fields = JSONObject(song.fields)
        if (song.genre.isNotBlank()) {
            genres.firstOrNull { genre -> genre.aliases.any { sameCatalogText(it, song.genre) } || sameCatalogText(genre.value, song.genre) }
                ?.let { fields.put("genre", it.value) }
        }
        val titleMatches = sameCatalogText(song.fields["title"].orEmpty(), entry.item.title)
        val artistMatches = sameCatalogText(song.fields["artist"].orEmpty(), entry.item.artist)
        val albumMatches = sameCatalogText(song.fields["album"].orEmpty(), entry.item.album)
        val difference = if (song.durationMs > 0 && entry.item.duration > 0) abs(song.durationMs - entry.item.duration) else null
        return JSONObject().put("source", song.source).put("source_id", song.id).put("fields", fields)
            .put("source_genre", song.genre)
            .put("match", JSONObject().put("title_exact", titleMatches).put("artist_exact", artistMatches)
                .put("album_exact", albumMatches).put("duration_difference_ms", difference ?: JSONObject.NULL))
            .put("needs_review", !titleMatches || !artistMatches || !albumMatches || difference == null || difference > 2000)
            .apply {
                if (song.artwork.isNotBlank()) put("artwork_url", song.artwork)
                if (song.page.isNotBlank()) put("source_url", song.page)
            }
    }

    internal fun parseYear(raw: String): Int {
        if (raw.isBlank()) return 0
        val formats: List<() -> Int> = listOf(
            { OffsetDateTime.parse(raw).year },
            { LocalDate.parse(raw).year },
            { LocalDateTime.parse(raw, DateTimeFormatter.ofPattern("MM/dd/uuuu HH:mm:ss", Locale.ROOT)).year }
        )
        for (parse in formats) {
            try {
                return parse().takeIf { it in 1..9999 } ?: 0
            } catch (_: DateTimeParseException) {
                // 仅接受明确格式，不从任意文字中猜年份。
            }
        }
        return 0
    }
}

private fun sameCatalogText(left: String, right: String): Boolean {
    fun key(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).trim().replace(Regex("\\s+"), " ")
    return left.isNotBlank() && right.isNotBlank() && key(left) == key(right)
}

private fun catalogArtwork(raw: String): String {
    val uri = try {
        URI(raw)
    } catch (_: java.net.URISyntaxException) {
        return ""
    }
    val host = uri.host?.lowercase(Locale.ROOT) ?: return ""
    val allowed = host.endsWith(".mzstatic.com") || host.endsWith(".music.126.net")
    if (!allowed || uri.scheme !in listOf("http", "https") || uri.userInfo != null || uri.port !in listOf(-1, 443)) return ""
    return URI("https", null, host, -1, uri.path, uri.query, null).toASCIIString()
}

private fun formEncode(values: Map<String, String>): String = values.entries.joinToString("&") { (key, value) ->
    URLEncoder.encode(key, Charsets.UTF_8) + "=" + URLEncoder.encode(value, Charsets.UTF_8)
}

internal fun fetchMusicCatalog(url: String, form: String?, headers: Map<String, String>): JSONObject {
    val connection = URI(url).toURL().openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 8000
        connection.readTimeout = 15000
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("User-Agent", BuildInfo.USER_AGENT)
        connection.setRequestProperty("Accept", "application/json")
        headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
        if (form != null) {
            val bytes = form.toByteArray(Charsets.UTF_8)
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
        }
        if (connection.responseCode != 200) throw IOException("元数据来源请求失败。")
        val maxBytes = 2 * 1024 * 1024
        if (connection.contentLengthLong > maxBytes) throw IOException("元数据响应超限。")
        val bytes = connection.inputStream.use { it.readNBytes(maxBytes + 1) }
        if (bytes.size > maxBytes) throw IOException("元数据响应超限。")
        if (connection.contentLengthLong >= 0 && bytes.size.toLong() != connection.contentLengthLong) throw IOException("元数据响应不完整。")
        if (Thread.currentThread().isInterrupted) throw InterruptedException("元数据查询已取消。")
        return JSONObject(bytes.toString(Charsets.UTF_8))
    } finally {
        connection.disconnect()
    }
}
