package dev.autorasqr.xuimanager.ui.panel

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.autorasqr.xuimanager.domain.model.AppError
import dev.autorasqr.xuimanager.domain.model.PanelWebSession
import dev.autorasqr.xuimanager.domain.repository.ServerRepository
import dev.autorasqr.xuimanager.domain.repository.PanelWebRepository
import dev.autorasqr.xuimanager.ui.common.asAppError
import dev.autorasqr.xuimanager.ui.navigation.PanelRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface PanelUiState {
    data object Loading : PanelUiState
    data class Ready(val session: PanelWebSession) : PanelUiState
    data class Failed(val error: AppError) : PanelUiState
}

@HiltViewModel
class PanelViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repository: PanelWebRepository,
    private val servers: ServerRepository,
) : ViewModel() {

    private val route = savedStateHandle.toRoute<PanelRoute>()
    private val _state = MutableStateFlow<PanelUiState>(PanelUiState.Loading)
    val state: StateFlow<PanelUiState> = _state.asStateFlow()

    // A remote-only node has no local credentials. Never show its master's password.
    val hasLocalProfile get() = route.nodeId == 0
    suspend fun credentials() = if (hasLocalProfile) servers.panelCredentials(route.serverId) else null

    init {
        load()
    }

    /** Signs in again, e.g. after the session expired inside the WebView. */
    fun load() {
        _state.value = PanelUiState.Loading
        viewModelScope.launch {
            _state.value = try {
                val session = if (route.nodeId > 0) repository.openNodeSession(route.serverId, route.nodeId) else repository.openSession(route.serverId)
                PanelUiState.Ready(session)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PanelUiState.Failed(e.asAppError())
            }
        }
    }
}
