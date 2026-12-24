package org.geocrew.android.walk.team

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import kotlin.concurrent.thread
import org.geocrew.android.R
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.junit.Test

/** The team's server at another address (ADR 0014), on a real one: from the team's page, a wrong address told, the right one taken and synced with. */
class ServerMoveWalk : Walk() {
    @Test
    fun theServerMoved() {
        val sample = Sample(look.chinese)
        Mate.inTeamOf(this, sample)
        val old = URI(server)
        // The same server, met at another address: what is said here goes on to it.
        val here = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!here.isClosed) {
                val from = runCatching { here.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        Socket(old.host, old.port).use { to ->
                            thread(isDaemon = true) { runCatching { from.getInputStream().copyTo(to.getOutputStream()); to.shutdownOutput() } }
                            to.getInputStream().copyTo(from.getOutputStream())
                        }
                    }
                    runCatching { from.close() }
                }
            }
        }
        try {
            open(sample.project)
            tap(R.string.map_menu)
            tap(R.string.project_section)
            tap(R.string.team_section)
            tap(R.string.team_server_moved_hint)
            shot("asked")
            // Nothing answers there.
            type(R.string.team_server_address, "http://127.0.0.1:9")
            shot("typing")
            tap(R.string.team_server_moved_action)
            see(R.string.team_server_moved_offline, seconds = 40)
            shot("wrong")
            type(R.string.team_server_address, "http://127.0.0.1:${here.localPort}")
            tap(R.string.team_server_moved_action)
            see("http://127.0.0.1:${here.localPort}", seconds = 40)
            gone(R.string.team_server_moved_title)
            shot("moved")
        } finally {
            here.close()
        }
    }
}
