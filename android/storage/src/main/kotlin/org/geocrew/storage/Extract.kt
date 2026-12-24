package org.geocrew.storage

import org.geocrew.core.project.LongWork

/**
 * Adds to [project] a new layer [name], made like [layer] (fields with their
 * ranges and options, geometry type, CRS, style): the saved features of
 * [layer] that its filter lets through and that meet [condition] and are
 * among [fids], each where given, with their values and photos
 * ([Project.copyFeatures]). [layer] stays as it is, and may have unsaved
 * edits: the features go as they were saved.
 *
 * In a team's online project only what this member may keep goes ([Kept]).
 *
 * Refused, with nothing made: a filter ([BadFilter]) or a condition
 * ([BadCondition]) that cannot be used, and nothing to take
 * ([NothingToMeasure], with a code for each reason).
 */
internal fun extractLayer(project: Project, layer: String, condition: String?, fids: Set<Long>?, name: String): Made {
    LongWork.check()
    val shown = LayerFilters.savedFids(project, layer)
    LongWork.check()
    if (shown.isEmpty()) {
        if (project.count(layer) > 0) throw NothingToMeasure("the filter of $layer lets no feature through", AnalysisActions.FILTERED_OUT)
        throw NothingToMeasure("$layer has no saved feature", AnalysisActions.NONE_SAVED)
    }
    val picked = if (fids == null) shown else shown.intersect(fids)
    // Those picked by hand are of the layer: what is not in its file was never saved.
    if (picked.isEmpty()) throw NothingToMeasure("none of those features of $layer is saved", AnalysisActions.NONE_SAVED)
    val meeting = if (condition == null) picked else picked.intersect(LayerFilters.meeting(project, layer, condition))
    if (meeting.isEmpty()) throw NothingToMeasure("no feature of $layer meets the condition", AnalysisActions.NONE_MEET)
    return Made(project.copyFeatures(layer, Kept.of(project, layer, meeting), project.freeLayerName(name)))
}
