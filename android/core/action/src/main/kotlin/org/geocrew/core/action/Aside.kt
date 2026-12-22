package org.geocrew.core.action

/**
 * Runs work that waits on something slow, such as a server, with the action
 * registry's lock let go meanwhile ([ActionRegistry.aside]): only from an
 * action's run. [DIRECT] just runs it, for code that holds no lock.
 */
interface Aside {
    fun <T> aside(block: () -> T): T

    /**
     * Ends the undo histories [scopes] now, not with the action's result: for
     * an action that goes aside after it, when the user may begin new ones.
     */
    fun endUndo(scopes: Collection<String>) {}

    companion object {
        val DIRECT: Aside = object : Aside {
            override fun <T> aside(block: () -> T): T = block()
        }
    }
}
