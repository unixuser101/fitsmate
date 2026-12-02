package app.fitsmate.core

import java.io.InputStream

/** One entry in a directory on the telescope. [path] is absolute, using `/` separators. */
data class RemoteEntry(
    val path: String,
    val isDirectory: Boolean,
    val size: Long,
    val modifiedMillis: Long?,
) {
    val name: String get() = path.substringAfterLast('/')
}

/**
 * Read access to the telescope's storage. Implementations are not thread safe; callers
 * serialize access (FTP is a single stateful control connection).
 */
interface ScopeClient : AutoCloseable {
    fun list(path: String): List<RemoteEntry>

    /** Streams a file. The stream must be closed before the next call on this client. */
    fun <T> read(path: String, block: (InputStream) -> T): T
}

fun joinPath(parent: String, child: String): String =
    if (parent.endsWith("/")) parent + child else "$parent/$child"
