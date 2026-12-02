package app.fitsmate.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.fitsmate.core.FtpScopeClient
import app.fitsmate.core.RemoteEntry
import app.fitsmate.core.Session
import app.fitsmate.core.ShotsInfo
import app.fitsmate.data.FitsImage
import app.fitsmate.data.ScopeRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

sealed interface Screen {
    data object Connect : Screen
    data object Sessions : Screen
    data class SessionDetail(val session: Session) : Screen
    data class Preview(val session: Session, val entry: RemoteEntry) : Screen
}

data class UiState(
    val screen: Screen = Screen.Connect,
    val host: String = FtpScopeClient.DEFAULT_HOST,
    val busy: Boolean = false,
    val error: String? = null,
    val sessions: List<Session> = emptyList(),
    val filter: String = "All",
    val nightMode: Boolean = false,
)

class ScopeViewModel(app: Application) : AndroidViewModel(app) {
    val repo = ScopeRepository(app)
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    fun setHost(host: String) = _state.update { it.copy(host = host.trim()) }
    fun setFilter(filter: String) = _state.update { it.copy(filter = filter) }
    fun toggleNight() = _state.update { it.copy(nightMode = !it.nightMode) }
    fun dismissError() = _state.update { it.copy(error = null) }

    fun connect() = task {
        repo.connect(_state.value.host)
        val sessions = repo.scan()
        _state.update { it.copy(sessions = sessions, screen = Screen.Sessions) }
    }

    fun refresh() = task {
        val sessions = repo.scan()
        _state.update { it.copy(sessions = sessions) }
    }

    fun open(screen: Screen) = _state.update { it.copy(screen = screen) }

    fun back(): Boolean {
        val next = when (val s = _state.value.screen) {
            is Screen.Preview -> Screen.SessionDetail(s.session)
            is Screen.SessionDetail -> Screen.Sessions
            Screen.Sessions -> { viewModelScope.launch { repo.disconnect() }; Screen.Connect }
            Screen.Connect -> return false
        }
        _state.update { it.copy(screen = next) }
        return true
    }

    suspend fun cached(entry: RemoteEntry): File = repo.cached(entry)
    suspend fun fits(entry: RemoteEntry): FitsImage = repo.fitsPreview(entry)
    suspend fun shotsInfo(session: Session): ShotsInfo? = repo.shotsInfo(session)

    private fun task(block: suspend () -> Unit) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null) }
            try {
                block()
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: e.toString()) }
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    override fun onCleared() {
        // viewModelScope is already cancelled here, so close the FTP session on a plain thread.
        Thread { kotlinx.coroutines.runBlocking { repo.disconnect() } }.start()
    }
}
