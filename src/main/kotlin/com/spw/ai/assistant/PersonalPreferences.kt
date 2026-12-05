package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.nio.file.Path

/** 用户明确保存的偏好，与模型预设和会话历史分开；读取不创建文件。 */
internal class PersonalPreferences private constructor(private val document: VersionedJsonDocument) {
    private val lock = Any()
    @Volatile private var cached: List<String> = emptyList()

    fun snapshot(): List<String> = cached.toList()
    fun warning(): String? = document.warning()

    fun load(): List<String> = synchronized(lock) {
        val rules = when (val loaded = document.load()) {
            JsonLoadResult.Missing -> emptyList()
            is JsonLoadResult.Loaded -> {
                val array = loaded.value.getJSONArray("rules")
                (0 until array.length()).map { array.getString(it) }
            }
            else -> throw InvalidToolCall(document.warning() ?: "个人偏好无法读取，请检查本地文件。")
        }
        rules.toList().also { cached = it }
    }

    fun replace(expected: List<String>, requested: List<String>): List<String> = synchronized(lock) {
        val rules = normalize(requested)
        if (load() != expected) throw InvalidToolCall("个人偏好已变化，请重新打开偏好页或查询后再修改。")
        document.write(JSONObject().put("schemaVersion", 1).put("rules", JSONArray(rules)))
        rules.toList().also { cached = it }
    }

    fun prepare(args: JSONObject): PreparedToolCall {
        val before = load()
        val action = args.getString("action")
        if (action == "list") return PreparedToolCall("查看个人偏好", false, null, { null }, execute = {
            DirectToolResult(true, JSONObject().put("rules", JSONArray(load())).toString())
        })
        val rule = args.optString("rule").trim()
        if (rule.isBlank()) throw InvalidToolCall("请提供用户明确要求记住或忘记的完整规则。")
        val after = when (action) {
            "remember" -> normalize(before + rule)
            "forget" -> {
                if (rule !in before) throw InvalidToolCall("没有找到完全一致的偏好，请先查询后使用原文。")
                before - rule
            }
            else -> throw InvalidToolCall("不支持的个人偏好操作。")
        }
        if (before == after) return PreparedToolCall("个人偏好未变化", false, null, { null }, execute = {
            DirectToolResult(true, "这条偏好已经保存，无需重复添加。")
        })
        val pending = PendingHostAction(toolName = "personal_preferences",
            title = if (action == "remember") "记住个人偏好" else "忘记个人偏好",
            summary = "${if (action == "remember") "记住" else "移除"}：$rule\n跨会话与模型预设共用，确认后生效。",
            argsJson = args.toString())
        return PreparedToolCall(pending.title, false, pending,
            { if (load() == before) null else "个人偏好已变化，原预览失效，请重新查询。" }, execute = {
                replace(before, after)
                DirectToolResult(true, "个人偏好已更新，将用于之后的对话。")
            })
    }

    companion object {
        fun normalize(rules: List<String>): List<String> {
            val normalized = rules.map(String::trim).filter(String::isNotEmpty).distinct()
            if (normalized.size > 50 || normalized.sumOf(String::length) > 8000 || normalized.any {
                    it.length > 500 || it.any { c -> c.isISOControl() }
                }) throw InvalidToolCall("最多保存 50 条偏好，每条 500 字、合计 8000 字；请每行填写一条，不含控制字符。")
            return normalized
        }

        fun file(path: Path, access: JsonFileAccess = NioJsonFileAccess): PersonalPreferences =
            PersonalPreferences(VersionedJsonDocument(path, 1, access) { obj ->
                val rules = obj.optJSONArray("rules")
                rules != null && rules.length() <= 50 && (0 until rules.length()).all { rules.opt(it) is String } &&
                    try { normalize((0 until rules.length()).map { rules.getString(it) }).size == rules.length() }
                    catch (_: InvalidToolCall) { false }
            })

        /** 离线注册表夹具默认不访问用户目录；插件入口显式注入持久化实例。 */
        fun inMemory(): PersonalPreferences = file(Path.of("personal_preferences.json"), object : JsonFileAccess {
            private var content: String? = null
            override fun read(path: Path): String? = content
            override fun writeAtomic(path: Path, content: String) { this.content = content }
        })
    }
}
