package app.fitsmate.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.fitsmate.core.CopyPlan
import app.fitsmate.core.FtpScopeClient
import app.fitsmate.core.RemoteEntry
import app.fitsmate.core.Session
import app.fitsmate.core.ShotsInfo
import app.fitsmate.data.CopyProgress
import app.fitsmate.data.CopyResult
import app.fitsmate.data.FitsImage
import app.fitsmate.data.ScopeRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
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

data class CopyState(
    val progress: CopyProgress? = null,
    val result: CopyResult? = null,
    val cancelled: Boolean = false,
    val destinationName: String = "",
)

data class UiState(
    val screen: Screen = Screen.Connect,
    val host: String = FtpScopeClient.DEFAULT_HOST,
    val busy: Boolean = false,
    val error: String? = null,
    val sessions: List<Session> = emptyList(),
    val filter: String = ScopeViewModel.DEFAULT_FILTER,
    val nightMode: Boolean = false,
    val selected: Set<String> = emptySet(),
    val includeThumbnails: Boolean = true,
    val stackedOnly: Boolean = false,
    val transfer: CopyState? = null,
) {
    val selectedSessions: List<Session> get() = sessions.filter { it.path in selected }
    val plan: CopyPlan get() = CopyPlan.of(selectedSessions, includeThumbnails = includeThumbnails, skipLightFrames = stackedOnly)
    val copying: Boolean get() = transfer != null && transfer.result == null && !transfer.cancelled
}

class ScopeViewModel(app: Application) : AndroidViewModel(app) {
    val repo = ScopeRepository(app)
    private val prefs = app.getSharedPreferences("fitsmate", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(UiState(includeThumbnails = prefs.getBoolean("thumbs", true), stackedOnly = prefs.getBoolean("stackedOnly", false)))
    val state: StateFlow<UiState> = _state.asStateFlow()
    private var copyJob: Job? = null

    fun setHost(host: String) = _state.update { it.copy(host = host.trim()) }
    fun setFilter(filter: String) = _state.update { it.copy(filter = filter) }
    fun toggleNight() = _state.update { it.copy(nightMode = !it.nightMode) }
    fun dismissError() = _state.update { it.copy(error = null) }

    fun toggleSelected(session: Session) = _state.update {
        it.copy(selected = if (session.path in it.selected) it.selected - session.path else it.selected + session.path)
    }
    fun selectAll(sessions: List<Session>) = _state.update { it.copy(selected = it.selected + sessions.map { s -> s.path }) }
    fun clearSelection() = _state.update { it.copy(selected = emptySet()) }
    fun setIncludeThumbnails(on: Boolean) {
        prefs.edit().putBoolean("thumbs", on).apply()
        _state.update { it.copy(includeThumbnails = on) }
    }

    fun setStackedOnly(on: Boolean) {
        prefs.edit().putBoolean("stackedOnly", on).apply()
        _state.update { it.copy(stackedOnly = on) }
    }

    /** The last folder the user copied to, if FitsMate still has permission for it. */
    fun savedDestination(): Uri? {
        val uri = prefs.getString("dest", null)?.let(Uri::parse) ?: return null
        val ok = getApplication<Application>().contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
        return uri.takeIf { ok }
    }

    fun destinationName(uri: Uri): String =
        DocumentFile.fromTreeUri(getApplication(), uri)?.name ?: uri.lastPathSegment ?: uri.toString()

    fun copySelected(destination: Uri) {
        val app = getApplication<Application>()
        runCatching {
            app.contentResolver.takePersistableUriPermission(
                destination, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        prefs.edit().putString("dest", destination.toString()).apply()
        val plan = _state.value.plan
        if (plan.items.isEmpty()) return
        _state.update { it.copy(transfer = CopyState(destinationName = destinationName(destination))) }
        copyJob = viewModelScope.launch {
            try {
                val result = repo.copy(plan, destination) { p ->
                    _state.update { st -> st.copy(transfer = st.transfer?.copy(progress = p)) }
                }
                _state.update { it.copy(transfer = it.transfer?.copy(result = result), selected = if (result.failed.isEmpty()) emptySet() else it.selected) }
            } catch (e: CancellationException) {
                _state.update { it.copy(transfer = it.transfer?.copy(cancelled = true)) }
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(transfer = null, error = "Copy stopped: ${e.message}") }
            }
        }
    }

    fun cancelCopy() {
        copyJob?.cancel()
        _state.update { it.copy(transfer = it.transfer?.copy(cancelled = true)) }
    }

    fun dismissCopy() = _state.update { it.copy(transfer = null) }

    fun connect() = task {
        repo.connect(_state.value.host)
        val sessions = repo.scan()
        _state.update { it.copy(sessions = sessions, screen = Screen.Sessions, selected = emptySet()) }
    }

    fun refresh() = task {
        val sessions = repo.scan()
        _state.update { st -> st.copy(sessions = sessions, selected = st.selected.filter { p -> sessions.any { it.path == p } }.toSet()) }
    }

    fun open(screen: Screen) = _state.update { it.copy(screen = screen) }

    fun back(): Boolean {
        val s = _state.value
        if (s.screen == Screen.Sessions && s.selected.isNotEmpty()) { clearSelection(); return true }
        val next = when (val sc = s.screen) {
            is Screen.Preview -> Screen.SessionDetail(sc.session)
            is Screen.SessionDetail -> Screen.Sessions
            Screen.Sessions -> {
                if (s.copying) return true
                viewModelScope.launch { repo.disconnect() }; Screen.Connect
            }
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
            } catch (e: CancellationException) {
                throw e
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

    companion object {
        const val DEFAULT_FILTER = "Lights"
    }
}
