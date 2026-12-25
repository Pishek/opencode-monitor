package dev.opencodemonitor

import kotlinx.coroutines.runBlocking
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AirChatTest {
    class Id(val value: String)

    class Row(
        val agentSessionId: Id?,
        val subAgentId: String? = null,
        val archived: Boolean = false,
        private val provider: String = "opencode",
    ) {
        fun `getAgentId-test`() = provider
    }

    @Test
    fun `catalog skips other agents missing IDs archived and ambiguous sessions`() = runBlocking {
        val selected = Row(Id("right"))
        val rows = listOf(
            selected, Row(Id("right"), provider = "codex"), Row(null), Row(Id("")),
            Row(Id("old"), archived = true), Row(Id("duplicate")), Row(Id("duplicate")),
        )
        val opened = mutableListOf<Row>()
        val chats = chatTargets(rows, editor = false) { opened.add(it) }
        assertEquals(setOf("right"), chats.keys)
        assertTrue(opened.isEmpty())
        assertTrue(chats.getValue("right")())
        assertEquals(listOf(selected), opened)
    }

    @Test
    fun `ACP profiles keep OpenCode session IDs in both the catalog and restored tabs`() = runBlocking {
        val main = Row(Id("ses_main"), provider = "acp.dynamic.74657374")
        val child = Row(Id("ses_child"), provider = "acp.dynamic.74657374")
        val other = Row(Id("another-id"), provider = "acp.dynamic.74657374")
        val unrelated = Row(Id("ses_unrelated"), provider = "codex")
        for (editor in listOf(false, true)) {
            val opened = mutableListOf<Row>()
            val chats = chatTargets(listOf(main, child, other, unrelated), editor) { opened.add(it) }
            assertEquals(setOf("ses_main", "ses_child"), chats.keys)
            assertTrue(chats.getValue("ses_child")())
            assertEquals(listOf(child), opened)
            val ambiguous = chatTargets(listOf(main, Row(main.agentSessionId)), editor) { true }
            assertTrue(ambiguous.isEmpty())
        }
    }

    @Test
    fun `a child tab cannot capture clicks for the parent`() = runBlocking {
        val root = Id("root")
        val child = Row(root, subAgentId = "child")
        val invalid = Row(root, subAgentId = "")
        val opened = mutableListOf<Row>()
        val chats = chatTargets(listOf(child, invalid), editor = true) { opened.add(it) }
        assertEquals(setOf("child"), chats.keys)
        assertTrue(chats.getValue("child")())
        assertEquals(listOf(child), opened)
    }

    @Test
    fun `an incompatible Air API disables navigation without swallowing cancellation`() {
        assertNull(airOrNull { chatTargets(listOf(Any()), editor = false) { true } })
        assertNull(airOrNull<Unit> { throw NoClassDefFoundError() })
        assertFailsWith<CancellationException> {
            airOrNull<Unit> { throw InvocationTargetException(CancellationException()) }
        }
    }
}
