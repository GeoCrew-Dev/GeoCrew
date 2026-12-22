package org.geocrew.storage

import java.io.OutputStream
import org.geocrew.core.action.Aside
import org.geocrew.core.sync.Reply
import org.geocrew.core.sync.Transport

/**
 * The project an action started with was closed, or another opened, or it left
 * its team, while the action waited on the server: the action stops, and
 * touches nothing of it any more.
 */
class ProjectClosed : RuntimeException("the project was closed, or left its team, while the phone waited for the server")

/**
 * [inner] with each request sent aside of the action registry's lock
 * ([Aside]), so other actions run while the phone waits on the server. Once
 * the answer is in and the lock is back, [back] is called: it throws
 * [ProjectClosed] when the project is no longer the one open or no longer the
 * team's, also when the request itself failed. For sync.now, sync.file and the chat; joining,
 * sharing, leaving and the like keep the lock.
 */
internal class AsideTransport(private val inner: Transport, private val lock: Aside, private val back: () -> Unit = {}) : Transport {
    override fun send(method: String, path: String, token: String?, body: String?): Reply = call { inner.send(method, path, token, body) }

    override fun sendBytes(method: String, path: String, token: String?, body: ByteArray): Reply = call { inner.sendBytes(method, path, token, body) }

    override fun fetch(path: String, token: String?, from: Long, open: (whole: Boolean) -> OutputStream): Reply = call { inner.fetch(path, token, from, open) }

    private fun <T> call(block: () -> T): T {
        val reply = try {
            lock.aside(block)
        } catch (e: Exception) {
            back()
            throw e
        }
        back()
        return reply
    }
}

/** What [block] gives; null when it fails, unless the project was closed meanwhile: that stops whatever called it. */
internal inline fun <T> unlessClosed(block: () -> T): T? = try {
    block()
} catch (e: ProjectClosed) {
    throw e
} catch (e: Exception) {
    null
}
