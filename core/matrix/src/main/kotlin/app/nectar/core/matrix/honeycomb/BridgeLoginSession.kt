package app.nectar.core.matrix.honeycomb

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * One login to a bridge, step by step, for both apps' screens. Display
 * steps (a QR code, a pairing code) are long polls that run until the
 * bridge moves on.
 */
class BridgeLoginSession(
    private val honeycomb: Honeycomb,
    val bridge: HoneycombBridge,
    val flows: List<LoginFlow>,
    private val scope: CoroutineScope,
    private val onDone: (success: Boolean) -> Unit,
) {
    data class State(val step: LoginStep? = null, val working: Boolean = false, val error: String? = null)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var waiting: Job? = null

    fun start(flow: LoginFlow) = run { show(honeycomb.startLogin(bridge.id, flow.id)) }

    fun submit(values: Map<String, String>) {
        val s = _state.value.step ?: return
        run { show(honeycomb.submit(bridge.id, s, values)) }
    }

    fun cancel() {
        waiting?.cancel()
        val s = _state.value.step
        _state.value = State()
        if (s != null) scope.launch { honeycomb.cancel(bridge.id, s.loginId) }
        onDone(false)
    }

    private fun show(next: LoginStep) {
        if (next.isComplete) {
            _state.value = State()
            onDone(true)
            return
        }
        _state.value = State(step = next)
        if (next.type == LoginStep.TYPE_DISPLAY) {
            waiting?.cancel()
            waiting = scope.launch {
                try {
                    show(honeycomb.wait(bridge.id, next))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _state.update { it.copy(error = e.message ?: "The login stopped") }
                }
            }
        }
    }

    private fun run(block: suspend () -> Unit) {
        _state.update { it.copy(working = true, error = null) }
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: "Something went wrong") }
            } finally {
                _state.update { it.copy(working = false) }
            }
        }
    }
}
