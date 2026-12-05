package com.spw.ai.assistant

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

/** 复用 SPW 自带的 JAudioTagger；不更改标签版本，不以数据库更新代替文件写入。 */
internal object SpwMetadataBridge {
    private val genreCatalog by lazy {
        val cls = Class.forName(SpwHostSymbols.GENRE_CATALOG_CLASS)
        val getter = cls.getMethod(SpwHostSymbols.GENRE_TAGS_METHOD)
        (cls.getMethod(SpwHostSymbols.GENRE_VALUES_METHOD).invoke(null) as Array<*>).mapNotNull { entry ->
            val tags = (getter.invoke(entry) as List<*>).map { it as String }
            tags.firstOrNull()?.let { HostMetadataGenre(it, tags) }
        }.also { check(it.isNotEmpty()) { "SPW 流派目录为空。" } }
    }
    fun genres(): Result<List<HostMetadataGenre>> = runCatching { genreCatalog }

    private val audioIo by lazy { Class.forName(SpwHostSymbols.TAG_AUDIO_IO_CLASS) }
    private val audioFile by lazy { Class.forName(SpwHostSymbols.TAG_AUDIO_FILE_CLASS) }
    private val tagClass by lazy { Class.forName(SpwHostSymbols.TAG_CLASS) }
    private val keyClass by lazy { Class.forName(SpwHostSymbols.TAG_FIELD_KEY_CLASS) }

    fun readCover(track: SavedPlaylistTrack): Result<HostTrackCover> = runCatching {
        val metadata = read(track).getOrThrow()
        val tag = audioFile.getMethod(SpwHostSymbols.TAG_GET_METHOD).invoke(open(localPath(track)))
        val hashes = artworkBytes(tag).map(AuraCoverTools::digest)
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
        val audio = open(path)
        val tag = audioFile.getMethod(SpwHostSymbols.TAG_CREATE_METHOD).invoke(audio)
        val artworkClass = Class.forName(SpwHostSymbols.TAG_ARTWORK_CLASS)
        val image = Class.forName(SpwHostSymbols.TAG_STANDARD_ARTWORK_CLASS).getConstructor().newInstance()
        artworkClass.getMethod(SpwHostSymbols.TAG_ARTWORK_DATA_SETTER, ByteArray::class.java).invoke(image, asset.bytes)
        artworkClass.getMethod(SpwHostSymbols.TAG_ARTWORK_MIME_SETTER, String::class.java).invoke(image, asset.mime)
        artworkClass.getMethod(SpwHostSymbols.TAG_ARTWORK_TYPE_SETTER, Int::class.javaPrimitiveType).invoke(image, 3)
        tagClass.getMethod(SpwHostSymbols.TAG_ARTWORK_DELETE_METHOD).invoke(tag)
        tagClass.getMethod(SpwHostSymbols.TAG_SET_METHOD, artworkClass).invoke(tag, image)
        if (readCover(expected.metadata.track).getOrThrow() != expected)
            return@runCatching HostMetadataWriteOutcome(false, "提交前音频文件已变化，未写入。")
        if (!metadataWriteAccessAvailable(path))
            return@runCatching HostMetadataWriteOutcome(false, "提交前文件被占用或不可写，未写入。")
        audioFile.getMethod(SpwHostSymbols.TAG_COMMIT_METHOD).invoke(audio)
        val after = readCover(expected.metadata.track).getOrThrow()
        check(after.hashes == listOf(asset.sha256) && after.metadata.fields == expected.metadata.fields) { "写后封面或文字标签核验未通过。" }
        HostMetadataWriteOutcome(true, "封面已写入并重新读取核实，文字标签保留。")
    }

    private fun artworkBytes(tag: Any?): List<ByteArray> {
        if (tag == null) return emptyList()
        val artworkClass = Class.forName(SpwHostSymbols.TAG_ARTWORK_CLASS)
        return (tagClass.getMethod(SpwHostSymbols.TAG_ARTWORK_LIST_METHOD).invoke(tag) as List<*>).map {
            artworkClass.getMethod(SpwHostSymbols.TAG_ARTWORK_DATA_METHOD).invoke(it) as ByteArray
        }
    }

    fun read(track: SavedPlaylistTrack): Result<HostTrackMetadata> = runCatching {
        val path = localPath(track)
        val stamp = attributes(path)
        val audio = open(path)
        val tag = audioFile.getMethod(SpwHostSymbols.TAG_GET_METHOD).invoke(audio)
        val data = snapshot(track, tag, stamp)
        check(stamp == attributes(path)) { "读取期间文件已变化，请重新查询。" }
        data
    }

    fun write(expected: HostTrackMetadata, patch: Map<MetadataField, String>): Result<HostMetadataWriteOutcome> = runCatching {
        require(patch.isNotEmpty()) { "未提供需要编辑的字段。" }
        val path = localPath(expected.track)
        if (!metadataWriteAccessAvailable(path))
            return@runCatching HostMetadataWriteOutcome(false, "文件被占用或不可写，未写入；请释放占用后重新预览。")
        val stamp = attributes(path)
        val audio = open(path)
        val original = audioFile.getMethod(SpwHostSymbols.TAG_GET_METHOD).invoke(audio)
        if (snapshot(expected.track, original, stamp) != expected || stamp != attributes(path))
            return@runCatching HostMetadataWriteOutcome(false, "文件或标签已变化，未写入；剩余文件未执行，请重新预览。")
        if (!Files.isWritable(path))
            return@runCatching HostMetadataWriteOutcome(false, "文件不可写，未写入；剩余文件未执行，请检查文件权限。")
        if (patch.all { (field, value) -> matches(expected, field, value) })
            return@runCatching HostMetadataWriteOutcome(true, "指定字段已是目标值，无需写入。")
        val tag = original ?: audioFile.getMethod(SpwHostSymbols.TAG_CREATE_METHOD).invoke(audio)
        patch.forEach { (field, value) ->
            if (value.isEmpty()) tagClass.getMethod(SpwHostSymbols.TAG_DELETE_METHOD, keyClass).invoke(tag, key(field))
            else tagClass.getMethod(SpwHostSymbols.TAG_SET_METHOD, keyClass, Array<String>::class.java)
                .invoke(tag, key(field), arrayOf(value))
        }
        if (stamp != attributes(path))
            return@runCatching HostMetadataWriteOutcome(false, "提交前文件已变化，未写入；剩余文件未执行，请重新预览。")
        if (!metadataWriteAccessAvailable(path))
            return@runCatching HostMetadataWriteOutcome(false, "提交前文件被占用或不可写，未写入。")
        audioFile.getMethod(SpwHostSymbols.TAG_COMMIT_METHOD).invoke(audio)
        val after = read(expected.track).getOrThrow()
        check(patch.all { (field, value) -> matches(after, field, value) }) {
            "写后标签与预期不一致，请核实文件。"
        }
        check(MetadataField.entries.filter { it !in patch }.all { after.fields[it] == expected.fields[it] }) {
            "未指定字段的写后值发生变化，请核实文件。"
        }
        HostMetadataWriteOutcome(true, "文件标签已写入并重新读取核实。")
    }

    private fun matches(data: HostTrackMetadata, field: MetadataField, value: String): Boolean {
        val actual = data.fields[field].orEmpty().filter { it.isNotEmpty() }
        // ID3 的 TRCK/TPOS 共用“序号/总数”；保留总数时用 0 占位表示序号未设置。
        val total = when (field) {
            MetadataField.TRACK_NUMBER -> MetadataField.TRACK_TOTAL
            MetadataField.DISC_NUMBER -> MetadataField.DISC_TOTAL
            else -> null
        }
        val numberPlaceholder = data.track.path.endsWith(".mp3", ignoreCase = true) && total != null &&
            data.fields[total].orEmpty().any { (it.toIntOrNull() ?: 0) > 0 } && actual == listOf("0")
        return if (value.isEmpty()) actual.isEmpty() || numberPlaceholder else actual == listOf(value)
    }

    private fun open(path: Path): Any = audioIo.getMethod(SpwHostSymbols.TAG_READ_METHOD, java.io.File::class.java)
        .invoke(null, path.toFile()) ?: error("宿主未返回音频文件。")

    private fun key(field: MetadataField): Any {
        val name = when (field) {
            MetadataField.TITLE -> SpwHostSymbols.TAG_FIELD_TITLE
            MetadataField.ARTIST -> SpwHostSymbols.TAG_FIELD_ARTIST
            MetadataField.ALBUM -> SpwHostSymbols.TAG_FIELD_ALBUM
            MetadataField.ALBUM_ARTIST -> SpwHostSymbols.TAG_FIELD_ALBUM_ARTIST
            MetadataField.GENRE -> SpwHostSymbols.TAG_FIELD_GENRE
            MetadataField.YEAR -> SpwHostSymbols.TAG_FIELD_YEAR
            MetadataField.TRACK_NUMBER -> SpwHostSymbols.TAG_FIELD_TRACK
            MetadataField.TRACK_TOTAL -> SpwHostSymbols.TAG_FIELD_TRACK_TOTAL
            MetadataField.DISC_NUMBER -> SpwHostSymbols.TAG_FIELD_DISC
            MetadataField.DISC_TOTAL -> SpwHostSymbols.TAG_FIELD_DISC_TOTAL
            MetadataField.COMMENT -> SpwHostSymbols.TAG_FIELD_COMMENT
        }
        return keyClass.getField(name).get(null)
    }

    private fun snapshot(track: SavedPlaylistTrack, tag: Any?, stamp: Triple<Long, String, String>): HostTrackMetadata {
        val fields = MetadataField.entries.associateWith { field ->
            if (tag == null) emptyList() else {
                val raw = tagClass.getMethod(SpwHostSymbols.TAG_ALL_METHOD, keyClass).invoke(tag, key(field)) as List<*>
                raw.map { it as String }
            }
        }
        return HostTrackMetadata(track, fields, stamp.first, stamp.second, stamp.third)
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
