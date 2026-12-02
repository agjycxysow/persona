package persona.core.contracts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import persona.core.contracts.generated.TodoLineKey
import persona.core.contracts.generated.TodoListSection
import persona.core.contracts.generated.TodoPhase
import persona.core.contracts.generated.TodoReason

class TodoViewContractTest {
    @Test
    fun todoDecodesViewRestoredAtSomedayUntilAndPageCounts() {
        assertEquals("todo_view", TODO_VIEW_FEATURE)
        val payload = """
            {
              "todos": [
                {
                  "id": "todo_1",
                  "title": "Confirm train tickets",
                  "restored_at": "2026-11-10T09:00:00Z",
                  "someday_until": "2026-11-20T00:00:00Z",
                  "view": {
                    "phase": "needs_you",
                    "section": "can_wait",
                    "reason": "can_wait",
                    "line": {
                      "key": "decision_default",
                      "args": {
                        "text": "Pick hotel",
                        "recommend": "Hanami",
                        "default_at": "2026-11-13T09:00:00Z"
                      }
                    },
                    "since": "2026-11-10T08:00:00Z",
                    "next_change_at": "2026-11-12T08:00:00Z",
                    "rank": 2,
                    "can_wait": true,
                    "steps": { "done": 1, "total": 3 }
                  }
                }
              ],
              "counts": {
                "open": 5,
                "needs_you": 1,
                "in_progress": 2,
                "sections": {
                  "needs_you": 1,
                  "can_wait": 1,
                  "working": 1,
                  "waiting": 1,
                  "todo": 1,
                  "just_finished": 0,
                  "someday": 0,
                  "done": 0
                }
              },
              "has_more": false
            }
        """.trimIndent()
        val page = JsonCodec.decodeFromString(TodosPageResponse.serializer(), payload)
        val todo = page.todos.single()
        assertEquals("2026-11-10T09:00:00Z", todo.restoredAt)
        assertEquals("2026-11-20T00:00:00Z", todo.somedayUntil)
        val view = requireNotNull(todo.view)
        assertEquals(TodoPhase.NeedsYou, view.phase)
        assertEquals(TodoListSection.CanWait, view.section)
        assertEquals(TodoReason.CanWait, view.reason)
        assertEquals(TodoLineKey.DecisionDefault, TodoLineKey.of(view.line!!.key))
        assertEquals(2, view.rank)
        assertTrue(view.canWait == true)
        assertEquals(1, view.steps?.done)
        assertEquals(3, view.steps?.total)
        val counts = requireNotNull(page.counts)
        assertEquals(5, counts.open)
        assertEquals(1, counts.needsYou)
        assertEquals(2, counts.inProgress)
        assertEquals(1, counts.sections[TodoListSection.CanWait])
    }

    @Test
    fun legacyTodosPageWithoutViewOrCountsDecodesCleanly() {
        val page = JsonCodec.decodeFromString(
            TodosPageResponse.serializer(),
            """{"todos":[{"id":"old_1","title":"Legacy item"}]}""",
        )
        assertNull(page.counts)
        val todo = page.todos.single()
        assertNull(todo.view)
        assertNull(todo.restoredAt)
        assertNull(todo.somedayUntil)
    }
}
