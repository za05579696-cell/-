package com.example.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AssistantRuntimeState(
  val isRunning: Boolean = false,
  val lastTargetsCount: Int = 0,
  val lastErrorMessage: String? = null,
)

object AssistantServiceState {
  private val _state = MutableStateFlow(AssistantRuntimeState())
  val state: StateFlow<AssistantRuntimeState> = _state.asStateFlow()

  fun setRunning(running: Boolean) {
    _state.value =
      if (running) {
        _state.value.copy(isRunning = true, lastErrorMessage = null)
      } else {
        AssistantRuntimeState(isRunning = false)
      }
  }

  fun updateAnalysis(targetsCount: Int) {
    _state.value =
      _state.value.copy(
        lastTargetsCount = targetsCount,
        lastErrorMessage = null,
      )
  }

  fun reportTransientError(message: String?) {
    _state.value = _state.value.copy(lastErrorMessage = message)
  }
}
