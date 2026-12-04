package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONObject

enum class MetadataField(val key: String, val label: String) {
    TITLE("title", "标题"),
    ARTIST("artist", "艺术家"),
    ALBUM("album", "专辑"),
    ALBUM_ARTIST("album_artist", "专辑艺术家"),
    GENRE("genre", "曲风"),
    YEAR("year", "年份"),
    TRACK_NUMBER("track_number", "音轨号"),
    TRACK_TOTAL("track_total", "音轨总数"),
    DISC_NUMBER("disc_number", "碟号"),
    DISC_TOTAL("disc_total", "碟总数"),
    COMMENT("comment", "备注")
}

/** 实际文件标签与读时文件身份；不把曲库的显示回退值当成文件原值。 */
data class HostTrackMetadata(
    val track: SavedPlaylistTrack,
    val fields: Map<MetadataField, List<String>>,
    val fileSize: Long,
    val modifiedTime: String,
    val fileKey: String
)

data class HostMetadataWriteOutcome(val updated: Boolean, val message: String)

internal data class MetadataEdit(val index: Int, val fields: Map<MetadataField, String>)

data class HostMetadataGenre(val value: String, val aliases: List<String>)
data class MetadataFieldChange(val field: MetadataField, val before: List<String>, val after: String)
data class MetadataTrackPreview(
    val index: Int, val title: String, val artist: String, val path: String,
    val changes: List<MetadataFieldChange>
)

enum class MetadataWriteStatus(val label: String) {
    VERIFIED("已核实"), FAILED("写入失败"), UNKNOWN("结果待核实"), NOT_EXECUTED("未执行")
}

data class MetadataTrackResult(val index: Int, val status: MetadataWriteStatus, val message: String)
data class MetadataBatchResult(val tracks: List<MetadataTrackResult>, val refreshMessage: String = "")

internal fun metadataResultJson(result: MetadataBatchResult): JSONObject = JSONObject()
    .put("tracks", JSONArray().apply {
        result.tracks.forEach { put(JSONObject().put("index", it.index).put("status", it.status.name).put("message", it.message)) }
    }).put("refresh_message", result.refreshMessage)

internal fun parseMetadataResult(obj: JSONObject?): MetadataBatchResult? {
    if (obj == null) return null
    val tracks = obj.getJSONArray("tracks")
    return MetadataBatchResult((0 until tracks.length()).map { i ->
        val track = tracks.getJSONObject(i)
        MetadataTrackResult(track.getInt("index"), MetadataWriteStatus.valueOf(track.getString("status")), track.getString("message"))
    }, obj.optString("refresh_message", ""))
}

internal fun metadataDisplayValue(values: List<String>): String =
    values.filter { it.isNotEmpty() }.joinToString("、").ifEmpty { "未填写" }

internal fun metadataPreviewJson(preview: List<MetadataTrackPreview>): JSONArray = JSONArray().apply {
    preview.forEach { track -> put(JSONObject().put("index", track.index).put("title", track.title)
        .put("artist", track.artist).put("path", track.path).put("changes", JSONArray().apply {
            track.changes.forEach { change -> put(JSONObject().put("field", change.field.key)
                .put("before", JSONArray(change.before)).put("after", change.after)) }
        })) }
}

internal fun parseMetadataPreview(array: JSONArray?): List<MetadataTrackPreview> = buildList {
    if (array == null) return@buildList
    for (i in 0 until array.length()) {
        val track = array.getJSONObject(i)
        val changes = track.getJSONArray("changes")
        add(MetadataTrackPreview(track.getInt("index"), track.getString("title"), track.getString("artist"),
            track.getString("path"), buildList {
                for (j in 0 until changes.length()) {
                    val change = changes.getJSONObject(j)
                    val field = MetadataField.entries.singleOrNull { it.key == change.getString("field") } ?: continue
                    val before = change.getJSONArray("before")
                    add(MetadataFieldChange(field, (0 until before.length()).map { before.getString(it) }, change.getString("after")))
                }
            }))
    }
}

/** 参数、预览与批量结果留在业务层，文件格式和宿主标签库留在桥接层。 */
internal object AuraMetadataTools {
    const val MAX_TRACKS = 20

    fun parseEdits(args: JSONObject): List<MetadataEdit> {
        val edits = args.getJSONArray("edits")
        if (edits.length() !in 1..MAX_TRACKS) invalid("每次编辑需要 1–$MAX_TRACKS 首歌曲，请分批提交。")
        val result = (0 until edits.length()).map { position ->
            val edit = edits.getJSONObject(position)
            if (edit.keySet().any { it !in setOf("track_index", "fields") }) invalid("edits 包含不支持的参数。")
            val index = edit.opt("track_index")
            if (index !is Number || index.toDouble() % 1.0 != 0.0 || index.toDouble() !in 1.0..Int.MAX_VALUE.toDouble())
                invalid("track_index 必须是当前查询中的正整数曲库编号。")
            val fields = edit.optJSONObject("fields") ?: invalid("每首歌必须提供 fields 对象。")
            if (fields.isEmpty) invalid("fields 不能为空；未提供的字段保持原样，清空请显式传空字符串。")
            val patch = fields.keySet().associate { key ->
                val field = MetadataField.entries.singleOrNull { it.key == key } ?: invalid("不支持编辑字段 $key。")
                val value = fields.get(key)
                if (value !is String) invalid("$key 必须是字符串；清空请传空字符串，不能使用 null。")
                val limit = if (field == MetadataField.COMMENT) 4096 else 512
                if (value.length > limit || value.any { it.code == 0 || (it.isISOControl() && it !in "\n\r\t") })
                    invalid("$key 超过长度上限或含有不支持的控制字符。")
                if (value.isNotEmpty()) when (field) {
                    MetadataField.YEAR -> if (!value.matches(Regex("[0-9]{4}")) || value == "0000") invalid("年份请使用四位数字，如 2025。")
                    MetadataField.TRACK_NUMBER, MetadataField.TRACK_TOTAL, MetadataField.DISC_NUMBER, MetadataField.DISC_TOTAL ->
                        if (!value.matches(Regex("[1-9][0-9]{0,3}"))) invalid("${field.label}请使用 1–9999 的数字字符串；序号与总数分别填写。")
                    else -> if (value.isBlank()) invalid("$key 不能只含空白；清空请传空字符串。")
                }
                field to value
            }
            MetadataEdit(index.toInt(), patch)
        }
        if (result.map { it.index }.distinct().size != result.size) invalid("同一首歌不能在一次编辑中重复出现，请合并字段。")
        return result
    }

    fun read(host: AuraHostActions, entries: List<TrackEntry>): DirectToolResult {
        var failed = false
        val message = entries.joinToString("\n\n") { entry ->
            val track = SavedPlaylistTrack.fromMediaItem(entry.item)
            host.readTrackMetadata(track).fold(onSuccess = { data ->
                buildString {
                    appendLine("#${entry.index} 《${track.title}》 · ${JSONObject.quote(track.path)}（文件标签，多值以数组保留）")
                    MetadataField.entries.forEach { field -> appendLine("${field.key}：${JSONArray(data.fields[field].orEmpty())}") }
                }.trimEnd()
            }, onFailure = {
                if (it is Error) throw it
                AuraLog.warn("读取文件标签失败（${it.javaClass.simpleName}）")
                failed = true
                "#${entry.index} 《${track.title}》：无法读取文件标签，请检查文件是否为受支持的本地音频及读取权限。"
            })
        }
        return DirectToolResult(!failed, message)
    }

    fun prepare(host: AuraHostActions, snapshot: LibrarySnapshot, edits: List<MetadataEdit>): MetadataEditPlan {
        val genres = if (edits.any { it.fields[MetadataField.GENRE]?.isNotEmpty() == true })
            host.readMetadataGenres().getOrElse {
                if (it is Error) throw it
                AuraLog.warn("读取原生流派目录失败（${it.javaClass.simpleName}）")
                invalid("无法读取 SPW 原生流派目录，未生成编辑；请稍后重新查询。")
            } else emptyList()
        val normalized = edits.map { edit ->
            val genre = edit.fields[MetadataField.GENRE]
            if (genre.isNullOrEmpty()) edit else edit.copy(fields = edit.fields + (MetadataField.GENRE to normalizeGenre(genre, genres)))
        }
        val targets = normalized.map { edit ->
            val track = snapshot.select(listOf(edit.index)).tracks.single()
            val before = host.readTrackMetadata(track).getOrElse {
                if (it is Error) throw it
                AuraLog.warn("准备标签编辑失败（${it.javaClass.simpleName}）")
                invalid("无法读取 #${edit.index} 的文件标签，未生成写入预览；请检查文件格式与读取权限。")
            }
            before to edit
        }
        return MetadataEditPlan(host, targets)
    }

    fun normalizeGenre(value: String, genres: List<HostMetadataGenre>): String = value.split('/').map { part ->
        val text = part.trim()
        genres.singleOrNull { genre -> (genre.aliases + genre.value).any { it.equals(text, ignoreCase = true) } }?.value
            ?: invalid("流派「$text」不在 SPW 原生目录中。请先调用 get_metadata_genres，使用返回的 value；不要自行翻译或创造分类。")
    }.distinct().joinToString("/")

    private fun invalid(message: String): Nothing = throw InvalidToolCall(message)
}

internal class MetadataEditPlan(
    private val host: AuraHostActions,
    private val targets: List<Pair<HostTrackMetadata, MetadataEdit>>
) {
    val preview: List<MetadataTrackPreview> = targets.map { (before, edit) ->
        MetadataTrackPreview(edit.index, before.track.title, before.track.artist, before.track.path,
            MetadataField.entries.filter { it in edit.fields }.map { field ->
                MetadataFieldChange(field, before.fields[field].orEmpty(), edit.fields.getValue(field))
            })
    }
    val summary: String = buildString {
        appendLine("确认后修改 ${targets.size} 个音频文件；仅改列出的字段，其他标签及封面保留。批量写入不支持跨文件撤销。")
        preview.forEach { track ->
            appendLine("\n#${track.index} 《${track.title}》${track.artist.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()}")
            track.changes.forEach { change ->
                appendLine("${change.field.label}：${metadataDisplayValue(change.before)} → ${change.after.ifEmpty { "清空" }}")
            }
            appendLine("文件：${track.path}")
        }
    }.trimEnd()

    fun validate(): String? = targets.firstNotNullOfOrNull { (before, edit) ->
        val current = host.readTrackMetadata(before.track).getOrElse {
            if (it is Error) throw it
            AuraLog.warn("复核文件标签失败（${it.javaClass.simpleName}）")
            null
        }
        if (current != before) "#${edit.index} 的音频文件或标签已变化、不可读，原编辑预览失效，请重新读取并预览。" else null
    }

    fun execute(library: LibraryService, onStatus: (String) -> Unit): DirectToolResult {
        val messages = mutableListOf<String>()
        val results = mutableListOf<MetadataTrackResult>()
        val attempted = mutableListOf<String>()
        var failed = false
        var unknown = false
        for ((before, edit) in targets) {
            onStatus("正在写入 #${edit.index} 的文件标签…")
            attempted.add(before.track.path)
            val result = host.writeTrackMetadata(before, edit.fields)
            if (result.isFailure) {
                val error = result.exceptionOrNull()!!
                if (error is Error) throw error
                AuraLog.warn("文件标签写入无法确认（${error.javaClass.simpleName}）")
                unknown = true
                val message = "写入结果未知，可能已部分生效。剩余文件未执行；请先重新读取核实，勿自动重试。"
                results.add(MetadataTrackResult(edit.index, MetadataWriteStatus.UNKNOWN, message))
                messages.add("#${edit.index} $message")
                break
            }
            val outcome = result.getOrThrow()
            results.add(MetadataTrackResult(edit.index,
                if (outcome.updated) MetadataWriteStatus.VERIFIED else MetadataWriteStatus.FAILED, outcome.message))
            messages.add("#${edit.index} ${outcome.message}")
            if (!outcome.updated) { failed = true; break }
        }
        targets.drop(results.size).forEach { (_, edit) ->
            results.add(MetadataTrackResult(edit.index, MetadataWriteStatus.NOT_EXECUTED, "前面的歌曲未完成写入，本首未执行。"))
        }
        var refreshMessage = ""
        // 即使 commit 报错也可能落盘，尝试重新读取本次已调用过的文件，不据异常假定回滚。
        val refresh = host.scanSpecificPaths(attempted, rereadExisting = true)
        if (refresh.isFailure) {
            refresh.exceptionOrNull()?.let { if (it is Error) throw it; AuraLog.warn("标签写后曲库刷新失败（${it.javaClass.simpleName}）") }
            refreshMessage = "文件写入结果如上，但 SPW 曲库刷新失败；请重新读取曲库。"
            failed = true
        } else if (refresh.getOrThrow().audioFileCount != attempted.size || refresh.getOrThrow().scannedTrackCount < attempted.size) {
            refreshMessage = "文件写入结果如上，但 SPW 未确认完成全部文件的重新读取，请手动重新读取曲库。"
            failed = true
        } else try {
            library.ensureLoaded(forceRefresh = true)
        } catch (error: Exception) {
            AuraLog.warn("标签写后缓存刷新失败（${error.javaClass.simpleName}）")
            refreshMessage = "SPW 已重新读取文件，但 Aura 曲库缓存刷新失败，旧缓存保留。"
            failed = true
        }
        if (refreshMessage.isNotEmpty()) messages.add(refreshMessage)
        return DirectToolResult(!failed && !unknown, messages.joinToString("\n"), outcomeUnknown = unknown,
            metadataResult = MetadataBatchResult(results, refreshMessage))
    }
}
