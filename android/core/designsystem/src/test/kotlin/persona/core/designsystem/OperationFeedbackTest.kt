package persona.core.designsystem

import persona.core.contracts.api.ConnectionState
import persona.core.domain.FailureAction
import persona.core.hub.HubError
import persona.core.hub.HubFailure
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OperationFeedbackTest {
    @Test fun knowledgeCodesOverrideServerWordingAndKeepDiagnosticsOutOfFeedback() {
        for ((code, resource, action) in listOf(
            Triple("kb_disabled", R.string.designsystem_knowledge_disabled, FailureAction.None),
            Triple("kb_unavailable", R.string.designsystem_knowledge_unavailable, FailureAction.Retry),
            Triple("kb_read_only", R.string.designsystem_knowledge_read_only, FailureAction.None),
        )) {
            val error = HubFailure(HubError.Server, "Request failed: private diagnostic", status = 503, code = code,
                retryable = true, requestId = "request-1")
            val feedback = operationFeedback(error)
            assertEquals(UiText.Res(resource), feedback.text)
            assertEquals(feedback.text, failureReasonText(error))
            assertEquals(action, feedback.action)
            assertFalse(feedback.offline)
            assertNull(feedback.hubWords)
            assertTrue(failureDetail(error).contains("Request: request-1"))
        }
        val internal = HubFailure(HubError.Server, "private internal exception", status = 503, code = "internal", requestId = "request-1")
        assertEquals(operationFeedback(internal).text, failureReasonText(internal))
        assertFalse(failureDetail(internal).contains("private internal exception"))
        assertTrue(failureDetail(internal).contains("HTTP 503"))
    }

    @Test fun launcherRetryCapabilityLossUsesWebWordingWithoutLeakingTheInternalError() {
        val error = persona.core.contracts.api.LauncherRetryUnsupportedException()
        val feedback = operationFeedback(error)

        assertEquals(UiText.Res(R.string.designsystem_retry_launcher_unsupported), feedback.text)
        assertEquals(FailureAction.None, feedback.action)
        assertEquals(feedback.text, failureReasonText(error))
    }

    @Test fun codeOverridesWordingAndOfflineNoticesAreLimitedPerKind() = runTest {
        val input = HubFailure(HubError.Server, "超时失败", code = "input_draft", delivered = "none", retryable = true)
        val changed = HubFailure(HubError.Server, "完全不同的文字", code = "input_draft", delivered = "none", retryable = true)
        assertEquals(operationFeedback(input), operationFeedback(changed))
        assertEquals(FailureAction.OpenTerminal, operationFeedback(input).action)
        assertEquals(FailureAction.None, operationFeedback(HubFailure(HubError.Server, retryable = false)).action)
        var now = 0L
        val gate = FeedbackGate({ ConnectionState.WaitingForNetwork }, { now }, localize = { it.toString() })
        val observed = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { gate.messages.toList(observed) }
        val offline = HubFailure(HubError.NoNetwork)
        gate.failure(offline, true)
        runCurrent()
        gate.failure(input, true)
        runCurrent()
        gate.failure(offline, true)
        gate.failure(changed, true)
        runCurrent()
        assertEquals(2, observed.size)
        now = 4_000
        gate.failure(offline, true)
        runCurrent()
        assertEquals(3, observed.size)
        gate.failure(CancellationException(), true)
        gate.failure(input, false)
        runCurrent()
        assertEquals(3, observed.size)
    }

    /** A 502 node_unreachable is the computer, not the hub (docs/assistant/onboarding.md 4.4); the hub's own words are kept. */
    @Test fun codedRefusalsNameTheStep() {
        // The hub does not word node_unreachable: its error is transport detail, never shown.
        val offline = HubFailure(HubError.Server, "rpc: connection closed", status = 502, code = "node_unreachable", retryable = true)
        val feedback = operationFeedback(offline)
        assertEquals(FailureAction.WakeComputer, feedback.action)
        assertEquals(UiText.Res(R.string.designsystem_feedback_computer_offline), feedback.text)
        assertNull(feedback.hubWords)
        val restarting = operationFeedback(HubFailure(HubError.Server, "assistant offline", status = 503, code = "assistant_offline", retryable = true))
        assertEquals(UiText.Res(R.string.designsystem_feedback_assistant_restarting), restarting.text)
        assertNull(restarting.hubWords)
        // The ones it words (apierr.codeActions) keep its sentence, in the request's language.
        val missing = operationFeedback(HubFailure(HubError.Server, "Claude Code is not installed on Laptop.", status = 409, code = "claude_missing", retryable = false))
        assertEquals("Claude Code is not installed on Laptop.", missing.hubWords)
        assertEquals(UiText.Res(R.string.designsystem_feedback_claude_missing), missing.text)
        assertEquals(ReadinessActionId.WakeComputer, feedback.action.readinessAction())
        val noMachine = operationFeedback(HubFailure(HubError.Server, "HTTP 409", status = 409, code = "no_machine", retryable = false))
        assertEquals(FailureAction.AddComputer, noMachine.action)
        assertEquals(R.string.designsystem_readiness_action_add_computer, noMachine.actionLabelRes)
        assertEquals(UiText.Res(R.string.designsystem_feedback_no_machine), noMachine.text)
        assertNull(noMachine.hubWords)
    }

    /** A provider outside the computer's scope: the hub's own sentence names the provider and the computer, so it is shown. */
    @Test fun aProviderOutOfScopeShowsTheHubsWords() {
        val words = "“jv_gw” is not set to run on Laptop."
        val feedback = operationFeedback(HubFailure(HubError.Server, words, status = 409, code = "launcher_out_of_scope", retryable = false))
        assertEquals(UiText.Plain(words), feedback.text)
        assertEquals(FailureAction.EditProvider, feedback.action)
        // Without words (an older hub, a bare status) the app says it.
        val bare = operationFeedback(HubFailure(HubError.Server, "HTTP 409", status = 409, code = "launcher_own_service", retryable = false))
        assertEquals(UiText.Res(R.string.designsystem_feedback_provider_out_of_scope), bare.text)
    }

    @Test fun hubUserMessageOverridesGeneric5xxAndKeepsStatusAndRequestIdAsDetails() {
        val um = "Studio couldn’t complete this request. Check the Agent or terminal on Studio, then try again."
        val withReq = HubFailure(
            HubError.Server, "Request failed", status = 502, code = "internal", retryable = true,
            requestId = "84907326", userMessage = um, machineName = "Studio",
        )
        val feedback = operationFeedback(withReq)
        assertEquals(UiText.Plain("$um (HTTP 502, 84907326)"), feedback.text)
        assertEquals(UiText.Plain("$um (HTTP 502, 84907326)"), failureReasonText(withReq))
        assertEquals(FailureAction.Retry, feedback.action)
        assertTrue(failureDetail(withReq).contains(um))
        assertTrue(failureDetail(withReq).contains("HTTP 502"))
        assertTrue(failureDetail(withReq).contains("Request: 84907326"))

        val noReq = HubFailure(
            HubError.Server, "rpc: closed", status = 503, code = "node_unreachable", retryable = true,
            delivered = "none", userMessage = "Studio is offline.", machineName = "Studio",
        )
        val offlineFeedback = operationFeedback(noReq)
        assertEquals(UiText.Plain("Studio is offline. (HTTP 503)"), offlineFeedback.text)
        assertEquals(FailureAction.WakeComputer, offlineFeedback.action)

        val reconnectingMsg = "The connection to Studio just dropped and is reconnecting, so this request wasn’t sent. Wait a few seconds and try again."
        val reconnecting = HubFailure(
            HubError.Server, "reconnecting", status = 503, code = "node_reconnecting", retryable = true,
            delivered = "none", requestId = "84907326", userMessage = reconnectingMsg, machineName = "Studio",
        )
        val reconnectingFeedback = operationFeedback(reconnecting)
        assertEquals(UiText.Plain("$reconnectingMsg (HTTP 503, 84907326)"), reconnectingFeedback.text)
        assertEquals(FailureAction.Retry, reconnectingFeedback.action)

        val mode409 = HubFailure(
            HubError.Server, "This agent isn’t running.", status = 409, code = "modes_not_running",
            retryable = false, delivered = "none",
            userMessage = "This Agent on Studio has exited. Resume it first, then switch its permission mode.",
            machineName = "Studio",
        )
        assertEquals(
            UiText.Plain("This Agent on Studio has exited. Resume it first, then switch its permission mode."),
            operationFeedback(mode409).text,
        )
    }

    @Test fun planOverlapKeepsLocalizedHubWords() {
        val words = "This work is already covered by “Fix parser edge cases”."
        val failure = HubFailure(
            HubError.Server,
            words,
            status = 409,
            code = "plan_overlap",
            retryable = false,
            todoId = "todo_existing_1",
            todoTitle = "Fix parser edge cases",
            todoUrl = "https://hub.example.com/todos/todo_existing_1",
        )
        val feedback = operationFeedback(failure)
        assertEquals(UiText.Plain(words), feedback.text)
        assertEquals(FailureAction.None, feedback.action)
    }
}
