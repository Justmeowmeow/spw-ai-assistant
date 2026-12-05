package com.spw.ai.assistant

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

/** 仅缓存成员发现；主题值与 Composer 仍由当前组合读取。失败的查找不进入缓存。 */
internal object HostThemeMembers {
    private val types = ConcurrentHashMap<String, Class<*>>()
    private data class MethodKey(val name: String, val parameters: List<Class<*>>)
    private class Members {
        val methods = ConcurrentHashMap<MethodKey, Method>()
        val fields = ConcurrentHashMap<String, Field>()
    }
    private val members = object : ClassValue<Members>() {
        override fun computeValue(type: Class<*>) = Members()
    }
    fun type(name: String): Class<*> = types.computeIfAbsent(name) { Class.forName(it) }
    fun method(type: Class<*>, name: String, parameters: Array<out Class<*>>): Method =
        members.get(type).methods.computeIfAbsent(MethodKey(name, parameters.toList())) {
            type.getMethod(name, *parameters)
        }
    fun field(type: Class<*>, name: String): Field =
        members.get(type).fields.computeIfAbsent(name) { type.getField(it) }
}

internal fun Class<*>.hostThemeMethod(name: String, vararg parameters: Class<*>?): Method =
    HostThemeMembers.method(this, name, parameters.map { requireNotNull(it) }.toTypedArray())
internal fun Class<*>.hostThemeField(name: String): Field = HostThemeMembers.field(this, name)
