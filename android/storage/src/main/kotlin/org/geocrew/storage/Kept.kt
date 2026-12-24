package org.geocrew.storage

/**
 * What a tool may take of a team's online project (protocol v1 4.9, ADR 0018):
 * the layer it makes is this phone's own and stays, so for the length of the
 * tool ([within]) all that it reads ([savedFeatures]) is without the rows this
 * member may not keep a copy of ([Project.notKept]). A tool that makes no layer,
 * only figures to look at, takes them all.
 */
internal object Kept {
    private class Work(val project: Project) {
        /** Of each layer read, how many teammates' features were left out. */
        val leftOut = HashMap<String, Int>()
    }

    private val on = ThreadLocal<Work>()

    /** Runs [work], a tool on [project] that makes a layer when [only] is true, and gives with what it came to how many teammates' features it was not given. */
    fun <T> within(project: Project, only: Boolean, work: () -> T): Pair<T, Int> {
        if (!only) return work() to 0
        val now = Work(project)
        on.set(now)
        try {
            return work() to now.leftOut.values.sum()
        } finally {
            on.remove()
        }
    }

    /**
     * The fids [fids] of [layer] of [project] that the tool at work may take:
     * all of them outside [within]. Refused, saying it is the team that does
     * not let them stay, when none may ([NothingToMeasure]).
     */
    fun of(project: Project, layer: String, fids: Set<Long>): Set<Long> {
        val work = on.get()?.takeIf { it.project === project } ?: return fids
        if (fids.isEmpty()) return fids
        val notKept = project.notKept(layer) ?: throw NothingToMeasure("the team lets no phone keep $layer", AnalysisActions.NOT_KEPT)
        val taken = fids - notKept
        if (taken.isEmpty()) throw NothingToMeasure("each of those features of $layer is a teammate's", AnalysisActions.TEAMMATES)
        work.leftOut[layer] = fids.size - taken.size
        return taken
    }
}
