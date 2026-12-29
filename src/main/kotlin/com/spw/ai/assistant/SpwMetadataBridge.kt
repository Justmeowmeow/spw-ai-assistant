package com.spw.ai.assistant

import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.lang.reflect.InvocationTargetException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes

internal data class NebulaEditOp(
    val op: Int,
    val intArg: Int = 0,
    val arg0: ByteArray = ByteArray(0),
    val arg1: ByteArray = ByteArray(0),
    val arg2: ByteArray = ByteArray(0)
)

/** 复用 SPW 1.21.0 自带的 Nebula 原生标签引擎；不更改标签版本，不以数据库更新代替文件写入。 */
internal object SpwMetadataBridge {
    private const val QUERY_ALL_PROPERTIES = 16
    internal const val EDIT_OP_SET_PROPERTY = 1
    internal const val EDIT_OP_DELETE_PROPERTY = 2
    internal const val EDIT_OP_ADD_PICTURE = 3
    internal const val EDIT_OP_CLEAR_PICTURES = 4
    private const val PICTURE_ROLE_FRONT_COVER = 3

    private val genreCatalog by lazy {
        val cls = Class.forName(SpwHostSymbols.GENRE_CATALOG_CLASS)
        val getter = cls.getMethod(SpwHostSymbols.GENRE_TAGS_METHOD)
        (cls.getMethod(SpwHostSymbols.GENRE_VALUES_METHOD).invoke(null) as Array<*>).mapNotNull { entry ->
            val tags = (getter.invoke(entry) as List<*>).map { it as String }
            tags.firstOrNull()?.let { HostMetadataGenre(it, tags) }
        }.also { check(it.isNotEmpty()) { "SPW 流派目录为空。" } }
    }
    fun genres(): Result<List<HostMetadataGenre>> = runCatching { genreCatalog }

    private val desktopNebulaInitialized by lazy {
        unwrapReflective {
            Class.forName(SpwHostSymbols.NEBULA_DESKTOP_KT_CLASS)
                .getMethod(SpwHostSymbols.NEBULA_DESKTOP_GETTER)
                .invoke(null)
                ?: error("无法初始化 SPW Nebula 标签引擎。")
        }
    }
    private val nebulaClass by lazy { Class.forName(SpwHostSymbols.NEBULA_CLASS) }
    private val audioFileClass by lazy { Class.forName(SpwHostSymbols.NEBULA_AUDIO_FILE_CLASS) }
    private val selectorClass by lazy { Class.forName(SpwHostSymbols.NEBULA_ARTWORK_SELECTOR_CLASS) }
    private val coverSelector by lazy {
        selectorClass.getField(SpwHostSymbols.NEBULA_ARTWORK_SELECTOR_COVER_FIELD).get(null)
            ?: error("无法获取 Nebula 封面选择器。")
    }
    private val jniClass by lazy { Class.forName(SpwHostSymbols.NEBULA_JNI_CLASS) }
    private val readerClass by lazy { Class.forName(SpwHostSymbols.NEBULA_READER_CLASS) }
    private val jniQueryMethod by lazy {
        jniClass.getMethod(
            SpwHostSymbols.NEBULA_JNI_QUERY_METHOD,
            ByteArray::class.java,
            Long::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            ByteArray::class.java,
            Int::class.javaPrimitiveType
        )
    }
    private val jniEditMethod by lazy {
        jniClass.getMethod(
            SpwHostSymbols.NEBULA_JNI_EDIT_METHOD,
            ByteArray::class.java,
            Long::class.javaPrimitiveType,
            IntArray::class.java,
            Array<ByteArray>::class.java,
            OutputStream::class.java
        )
    }
    private val openAudioMethod by lazy {
        nebulaClass.getMethod(SpwHostSymbols.NEBULA_OPEN_METHOD, String::class.java)
    }
    private val readArtworkMethod by lazy {
        audioFileClass.getMethod(SpwHostSymbols.NEBULA_AUDIO_READ_ARTWORK_METHOD, selectorClass)
    }
    private val readerCtor by lazy { readerClass.getConstructor(ByteArray::class.java) }
    private val readerPropertiesMethod by lazy {
        readerClass.getMethod(SpwHostSymbols.NEBULA_READER_PROPERTIES_METHOD)
    }
    private val readerWriteStatsMethod by lazy {
        readerClass.getMethod(SpwHostSymbols.NEBULA_READER_WRITE_STATS_METHOD)
    }

    fun readCover(track: SavedPlaylistTrack): Result<HostTrackCover> = runCatching {
        val path = localPath(track)
        val metadata = read(track).getOrThrow()
        val coverBytes = readCoverBytes(path)
        val hashes = if (coverBytes == null) emptyList() else listOf(AuraCoverTools.digest(coverBytes))
        check(read(track).getOrThrow() == metadata) { "读取封面期间文件已变化。" }
        HostTrackCover(metadata, hashes)
    }

    fun writeCover(expected: HostTrackCover, asset: CoverAsset): Result<HostMetadataWriteOutcome> = runCatching {
        val path = localPath(expected.metadata.track)
        if (!metadataWriteAccessAvailable(path))
            return@runCatching HostMetadataWriteOutcome(false, "文件被占用或不可写，未写入；请释放占用后重新预览。")
        if (readCover(expected.metadata.track).getOrThrow() != expected)
            return@runCatching HostMetadataWriteOutcome(false, "音频或封面已变化，未写入。")
        if (expected.hashes == listOf(asset.sha256)) return@runCatching HostMetadataWriteOutcome(true, "封面已相同，无需写入。")
        val ops = listOf(
            NebulaEditOp(EDIT_OP_CLEAR_PICTURES),
            NebulaEditOp(
                op = EDIT_OP_ADD_PICTURE,
                intArg = PICTURE_ROLE_FRONT_COVER,
                arg0 = asset.mime.toByteArray(Charsets.UTF_8),
                arg1 = asset.bytes,
                arg2 = ByteArray(0)
            )
        )
        if (readCover(expected.metadata.track).getOrThrow() != expected)
            return@runCatching HostMetadataWriteOutcome(false, "提交前音频文件已变化，未写入。")
        if (!metadataWriteAccessAvailable(path))
            return@runCatching HostMetadataWriteOutcome(false, "提交前文件被占用或不可写，未写入。")
        executeNebulaEdit(path, ops)
        val after = readCover(expected.metadata.track).getOrThrow()
        check(after.hashes == listOf(asset.sha256) && after.metadata.fields == expected.metadata.fields) { "写后封面或文字标签核验未通过。" }
        HostMetadataWriteOutcome(true, "封面已写入并重新读取核实，文字标签保留。")
    }

    fun read(track: SavedPlaylistTrack): Result<HostTrackMetadata> = runCatching {
        val path = localPath(track)
        val stamp = attributes(path)
        val rawProps = readRawProperties(path)
        val data = HostTrackMetadata(track, extractMetadataFields(rawProps), stamp.first, stamp.second, stamp.third)
        check(stamp == attributes(path)) { "读取期间文件已变化，请重新查询。" }
        data
    }

    fun write(expected: HostTrackMetadata, patch: Map<MetadataField, String>): Result<HostMetadataWriteOutcome> = runCatching {
        require(patch.isNotEmpty()) { "未提供需要编辑的字段。" }
        val path = localPath(expected.track)
        if (!metadataWriteAccessAvailable(path))
            return@runCatching HostMetadataWriteOutcome(false, "文件被占用或不可写，未写入；请释放占用后重新预览。")
        val stamp = attributes(path)
        val rawProps = readRawProperties(path)
        val current = HostTrackMetadata(expected.track, extractMetadataFields(rawProps), stamp.first, stamp.second, stamp.third)
        if (current != expected || stamp != attributes(path))
            return@runCatching HostMetadataWriteOutcome(false, "文件或标签已变化，未写入；剩余文件未执行，请重新预览。")
        if (!Files.isWritable(path))
            return@runCatching HostMetadataWriteOutcome(false, "文件不可写，未写入；剩余文件未执行，请检查文件权限。")
        if (patch.all { (field, value) -> matches(expected, field, value) })
            return@runCatching HostMetadataWriteOutcome(true, "指定字段已是目标值，无需写入。")
        val ops = buildMetadataEditOps(path.toString(), rawProps, expected, patch)
        if (ops.isEmpty())
            return@runCatching HostMetadataWriteOutcome(true, "指定字段已是目标值，无需写入。")
        if (stamp != attributes(path))
            return@runCatching HostMetadataWriteOutcome(false, "提交前文件已变化，未写入；剩余文件未执行，请重新预览。")
        if (!metadataWriteAccessAvailable(path))
            return@runCatching HostMetadataWriteOutcome(false, "提交前文件被占用或不可写，未写入。")
        executeNebulaEdit(path, ops)
        val after = read(expected.track).getOrThrow()
        check(patch.all { (field, value) -> matches(after, field, value) }) {
            "写后标签与预期不一致，请核实文件。"
        }
        check(MetadataField.entries.filter { it !in patch }.all { after.fields[it] == expected.fields[it] }) {
            "未指定字段的写后值发生变化，请核实文件。"
        }
        HostMetadataWriteOutcome(true, "文件标签已写入并重新读取核实。")
    }

    internal fun extractMetadataFields(rawProps: Map<String, List<String>>): Map<MetadataField, List<String>> {
        val normalized = normalizePropertyMap(rawProps)
        val (trackNumbers, trackTotals) = parseNumberTotalPair(
            normalized["TRACKNUMBER"].orEmpty(),
            normalized["TRACKTOTAL"].orEmpty().ifEmpty { normalized["TOTALTRACKS"].orEmpty() }
        )
        val (discNumbers, discTotals) = parseNumberTotalPair(
            normalized["DISCNUMBER"].orEmpty(),
            normalized["DISCTOTAL"].orEmpty().ifEmpty { normalized["TOTALDISCS"].orEmpty() }
        )
        val albumArtists = normalized["ALBUMARTIST"].orEmpty().ifEmpty { normalized["ALBUM ARTIST"].orEmpty() }
        val years = normalized["DATE"].orEmpty().filter { it.isNotEmpty() }.ifEmpty { normalized["YEAR"].orEmpty() }
        return mapOf(
            MetadataField.TITLE to normalized["TITLE"].orEmpty(),
            MetadataField.ARTIST to normalized["ARTIST"].orEmpty(),
            MetadataField.ALBUM to normalized["ALBUM"].orEmpty(),
            MetadataField.ALBUM_ARTIST to albumArtists,
            MetadataField.GENRE to normalized["GENRE"].orEmpty(),
            MetadataField.YEAR to years,
            MetadataField.TRACK_NUMBER to trackNumbers,
            MetadataField.TRACK_TOTAL to trackTotals,
            MetadataField.DISC_NUMBER to discNumbers,
            MetadataField.DISC_TOTAL to discTotals,
            MetadataField.COMMENT to normalized["COMMENT"].orEmpty()
        )
    }

    internal fun buildMetadataEditOps(
        pathStr: String,
        rawProps: Map<String, List<String>>,
        expected: HostTrackMetadata,
        patch: Map<MetadataField, String>
    ): List<NebulaEditOp> {
        val normalized = normalizePropertyMap(rawProps)
        val ops = mutableListOf<NebulaEditOp>()
        fun setOrDelete(key: String, value: String) {
            ops += if (value.isEmpty()) deleteOp(key) else setOp(key, value)
        }

        patch.forEach { (field, value) ->
            when (field) {
                MetadataField.TITLE -> setOrDelete("TITLE", value)
                MetadataField.ARTIST -> setOrDelete("ARTIST", value)
                MetadataField.ALBUM -> setOrDelete("ALBUM", value)
                MetadataField.GENRE -> setOrDelete("GENRE", value)
                MetadataField.COMMENT -> setOrDelete("COMMENT", value)
                MetadataField.ALBUM_ARTIST -> {
                    setOrDelete("ALBUMARTIST", value)
                    if ("ALBUM ARTIST" in normalized) ops += deleteOp("ALBUM ARTIST")
                }
                MetadataField.YEAR -> {
                    setOrDelete("DATE", value)
                    // SPW 的 NebulaTagReader 优先读取 YEAR 再回退 DATE，清除旧 YEAR 避免界面显示旧年份。
                    if ("YEAR" in normalized) ops += deleteOp("YEAR")
                }
                MetadataField.TRACK_NUMBER, MetadataField.TRACK_TOTAL,
                MetadataField.DISC_NUMBER, MetadataField.DISC_TOTAL -> Unit
            }
        }

        val combinedFormat = pathStr.endsWith(".mp3", ignoreCase = true) ||
            pathStr.endsWith(".m4a", ignoreCase = true) ||
            pathStr.endsWith(".mp4", ignoreCase = true)

        if (MetadataField.TRACK_NUMBER in patch || MetadataField.TRACK_TOTAL in patch) {
            val newNum = (patch[MetadataField.TRACK_NUMBER] ?: expected.fields[MetadataField.TRACK_NUMBER]?.firstOrNull().orEmpty()).trim()
            val newTotal = (patch[MetadataField.TRACK_TOTAL] ?: expected.fields[MetadataField.TRACK_TOTAL]?.firstOrNull().orEmpty()).trim()
            appendPairOps(ops, normalized, combinedFormat, "TRACKNUMBER", "TRACKTOTAL", "TOTALTRACKS", newNum, newTotal)
        }

        if (MetadataField.DISC_NUMBER in patch || MetadataField.DISC_TOTAL in patch) {
            val newNum = (patch[MetadataField.DISC_NUMBER] ?: expected.fields[MetadataField.DISC_NUMBER]?.firstOrNull().orEmpty()).trim()
            val newTotal = (patch[MetadataField.DISC_TOTAL] ?: expected.fields[MetadataField.DISC_TOTAL]?.firstOrNull().orEmpty()).trim()
            appendPairOps(ops, normalized, combinedFormat, "DISCNUMBER", "DISCTOTAL", "TOTALDISCS", newNum, newTotal)
        }

        return ops
    }

    private fun appendPairOps(
        ops: MutableList<NebulaEditOp>,
        normalized: Map<String, List<String>>,
        combinedFormat: Boolean,
        numberKey: String,
        totalKey: String,
        altTotalKey: String,
        newNum: String,
        newTotal: String
    ) {
        if (combinedFormat) {
            if (totalKey in normalized) ops += deleteOp(totalKey)
            if (altTotalKey in normalized) ops += deleteOp(altTotalKey)
            when {
                newNum.isEmpty() && newTotal.isEmpty() -> ops += deleteOp(numberKey)
                newTotal.isEmpty() -> ops += setOp(numberKey, newNum)
                else -> ops += setOp(numberKey, "${newNum.ifEmpty { "0" }}/$newTotal")
            }
        } else {
            if (altTotalKey in normalized) ops += deleteOp(altTotalKey)
            ops += if (newNum.isEmpty()) deleteOp(numberKey) else setOp(numberKey, newNum)
            ops += if (newTotal.isEmpty()) deleteOp(totalKey) else setOp(totalKey, newTotal)
        }
    }

    private fun parseNumberTotalPair(numbers: List<String>, totals: List<String>): Pair<List<String>, List<String>> {
        val cleanTotals = totals.filter { it.isNotEmpty() }
        if (cleanTotals.isNotEmpty()) {
            val cleanNums = numbers.map { it.substringBefore('/').trim() }.filter { it.isNotEmpty() }
            return cleanNums to cleanTotals
        }
        val parsedNums = mutableListOf<String>()
        val parsedTotals = mutableListOf<String>()
        for (raw in numbers) {
            val text = raw.trim()
            if (text.isEmpty()) continue
            val slash = text.indexOf('/')
            if (slash >= 0) {
                val left = text.substring(0, slash).trim()
                val right = text.substring(slash + 1).trim()
                val hasPositiveTotal = right.isNotEmpty() && right != "0"
                if (hasPositiveTotal) parsedTotals += right
                if (left.isNotEmpty() && !(hasPositiveTotal && left == "0")) parsedNums += left
            } else {
                parsedNums += text
            }
        }
        return parsedNums to parsedTotals
    }

    private fun normalizePropertyMap(rawProps: Map<String, List<String>>): Map<String, List<String>> {
        val merged = LinkedHashMap<String, MutableList<String>>(rawProps.size)
        rawProps.forEach { (key, values) ->
            val upper = key.uppercase()
            val bucket = merged.getOrPut(upper) { mutableListOf() }
            bucket.addAll(values)
        }
        return merged
    }

    private fun setOp(key: String, value: String): NebulaEditOp = NebulaEditOp(
        op = EDIT_OP_SET_PROPERTY,
        intArg = 0,
        arg0 = key.toByteArray(Charsets.UTF_8),
        arg1 = value.toByteArray(Charsets.UTF_8),
        arg2 = ByteArray(0)
    )

    private fun deleteOp(key: String): NebulaEditOp = NebulaEditOp(
        op = EDIT_OP_DELETE_PROPERTY,
        intArg = 0,
        arg0 = key.toByteArray(Charsets.UTF_8),
        arg1 = ByteArray(0),
        arg2 = ByteArray(0)
    )

    private fun readRawProperties(path: Path): Map<String, List<String>> = unwrapReflective {
        desktopNebulaInitialized
        val resp = jniQueryMethod.invoke(
            null,
            path.toString().toByteArray(Charsets.UTF_8),
            0L,
            QUERY_ALL_PROPERTIES,
            ByteArray(0),
            0
        ) as? ByteArray ?: error("Nebula 未返回标签数据。")
        val reader = readerCtor.newInstance(resp)
        @Suppress("UNCHECKED_CAST")
        val rawMap = readerPropertiesMethod.invoke(reader) as? Map<String, List<String>> ?: emptyMap()
        normalizePropertyMap(rawMap)
    }

    private fun readCoverBytes(path: Path): ByteArray? = unwrapReflective {
        desktopNebulaInitialized
        val audioFile = openAudioMethod.invoke(null, path.toString()) as? Closeable
            ?: error("Nebula 未返回音频文件句柄。")
        audioFile.use { handle ->
            readArtworkMethod.invoke(handle, coverSelector) as? ByteArray
        }
    }

    private fun executeNebulaEdit(path: Path, ops: List<NebulaEditOp>) = unwrapReflective {
        desktopNebulaInitialized
        val opsArr = IntArray(ops.size * 2)
        val payloads = Array(ops.size * 3) { ByteArray(0) }
        ops.forEachIndexed { i, edit ->
            opsArr[2 * i] = edit.op
            opsArr[2 * i + 1] = edit.intArg
            payloads[3 * i] = edit.arg0
            payloads[3 * i + 1] = edit.arg1
            payloads[3 * i + 2] = edit.arg2
        }
        val resp = jniEditMethod.invoke(
            null,
            path.toString().toByteArray(Charsets.UTF_8),
            0L,
            opsArr,
            payloads,
            null
        ) as? ByteArray ?: error("Nebula 写回未返回确认响应。")
        val reader = readerCtor.newInstance(resp)
        readerWriteStatsMethod.invoke(reader)
    }

    private fun <T> unwrapReflective(block: () -> T): T = try {
        block()
    } catch (error: InvocationTargetException) {
        val cause = error.targetException ?: error
        if (cause is Error) throw cause
        throw cause
    }

    private fun matches(data: HostTrackMetadata, field: MetadataField, value: String): Boolean {
        val actual = data.fields[field].orEmpty().filter { it.isNotEmpty() }
        // ID3/MP4 的 TRCK/TPOS/trkn/disk 共用“序号/总数”；保留总数时用 0 占位表示序号未设置。
        val total = when (field) {
            MetadataField.TRACK_NUMBER -> MetadataField.TRACK_TOTAL
            MetadataField.DISC_NUMBER -> MetadataField.DISC_TOTAL
            else -> null
        }
        val numberPlaceholder = (data.track.path.endsWith(".mp3", ignoreCase = true) ||
            data.track.path.endsWith(".m4a", ignoreCase = true) ||
            data.track.path.endsWith(".mp4", ignoreCase = true)) && total != null &&
            data.fields[total].orEmpty().any { (it.toIntOrNull() ?: 0) > 0 } && actual == listOf("0")
        return if (value.isEmpty()) actual.isEmpty() || numberPlaceholder else actual == listOf(value)
    }

    private fun attributes(path: Path): Triple<Long, String, String> {
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java)
        require(attrs.isRegularFile) { "只能编辑本地普通音频文件。" }
        return Triple(attrs.size(), attrs.lastModifiedTime().toString(), attrs.fileKey()?.toString().orEmpty())
    }

    private fun localPath(track: SavedPlaylistTrack): Path {
        val raw = PathRules.toDisplayFsPath(track.path)
        // CUE 分轨和网络 Vri 没有独立可写的文件标签，不能退回编辑其父文件。
        require(!raw.contains("://") && !raw.startsWith("//")) { "不支持远程或虚拟音轨的文件标签编辑。" }
        val path = Path.of(raw)
        require(path.isAbsolute && path.fileName.toString().substringAfterLast('.').lowercase() in SUPPORTED_FORMATS) {
            "首版仅支持本地 FLAC、MP3、M4A/MP4、OGG Vorbis 文件。"
        }
        return path
    }

    private val SUPPORTED_FORMATS = setOf("flac", "mp3", "m4a", "mp4", "ogg")
}

/** 不写数据、不持锁；只识别调用前已存在的共享/权限拒绝，commit 失败仍可能结果未知。 */
internal fun metadataWriteAccessAvailable(path: Path): Boolean = try {
    FileChannel.open(path, StandardOpenOption.WRITE).use { }
    true
} catch (_: IOException) {
    false
} catch (_: SecurityException) {
    false
}
