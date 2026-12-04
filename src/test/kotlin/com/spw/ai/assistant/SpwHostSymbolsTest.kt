package com.spw.ai.assistant

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class SpwHostSymbolsTest {
    enum class Mode { Circle }

    class Renamed {
        fun renamed(): Mode = Mode.Circle
        fun ignored(value: Int): Mode = Mode.Circle
        companion object {
            @JvmStatic fun staticGetter(): Mode = Mode.Circle
        }
    }

    class Ambiguous {
        fun mapped(): Mode = Mode.Circle
        fun another(): Mode = Mode.Circle
    }

    open class Parent { fun inherited(): Mode = Mode.Circle }
    class Child : Parent()
    interface Generic<T> { fun value(): T }
    class QueueEntry<T>(val index: Int, val item: T)
    class Covariant : Generic<Mode> { override fun value(): Mode = Mode.Circle }
    class WrongReturn {
        fun mapped(): String = "wrong"
        fun renamed(): Mode = Mode.Circle
    }

    @Test fun `renamed getter resolves and reuses cached Method`() {
        val first = SpwHostSymbols.readGetter(Renamed::class.java, "old", Mode::class.java)
        assertEquals("renamed", first.name)
        assertSame(first, SpwHostSymbols.readGetter(Renamed::class.java, "old", Mode::class.java))
        assertEquals(Mode.Circle, first.invoke(Renamed()))
    }

    @Test fun `known mapping wins but ambiguous fallback fails`() {
        assertEquals("mapped", SpwHostSymbols.readGetter(Ambiguous::class.java, "mapped", Mode::class.java).name)
        assertFailsWith<NoSuchMethodException> {
            SpwHostSymbols.readGetter(Ambiguous::class.java, "old", Mode::class.java)
        }
    }

    @Test fun `missing return type fails and wrong mapped type is not invoked`() {
        assertFailsWith<NoSuchMethodException> {
            SpwHostSymbols.readGetter(Renamed::class.java, "old", String::class.java)
        }
        assertEquals("renamed", SpwHostSymbols.readGetter(WrongReturn::class.java, "mapped", Mode::class.java).name)
    }

    @Test fun `inherited public getter works and compiler bridge is excluded`() {
        val inherited = SpwHostSymbols.readGetter(Child::class.java, "old", Mode::class.java)
        assertEquals(Mode.Circle, inherited.invoke(Child()))
        assertEquals("value", SpwHostSymbols.readGetter(Covariant::class.java, "old", Mode::class.java).name)
        assertFailsWith<NoSuchMethodException> {
            SpwHostSymbols.readGetter(Covariant::class.java, "old", Any::class.java)
        }
    }

    @Test fun `different wrapper classes never reuse another class method`() {
        val first = SpwHostSymbols.readGetter(Renamed::class.java, "old", Mode::class.java)
        val second = SpwHostSymbols.readGetter(Child::class.java, "old", Mode::class.java)
        assertEquals(Renamed::class.java, first.declaringClass)
        assertEquals(Parent::class.java, second.declaringClass)
        assertEquals(Mode.Circle, second.invoke(Child()))
    }

    @Test fun `generic queue wrapper resolves erased Object getter without Object methods`() {
        val entry = QueueEntry(3, Mode.Circle)
        val getter = SpwHostSymbols.readGetter(entry.javaClass, "getItem", Any::class.java)
        assertEquals(Mode.Circle, getter.invoke(entry))
        assertSame(getter, SpwHostSymbols.readGetter(entry.javaClass, "old", Any::class.java))
        assertFailsWith<NoSuchMethodException> {
            SpwHostSymbols.readGetter(entry.javaClass, "getItem", Mode::class.java)
        }
    }
}
