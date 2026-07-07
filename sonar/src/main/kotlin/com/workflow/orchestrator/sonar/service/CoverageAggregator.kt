package com.workflow.orchestrator.sonar.service

import com.workflow.orchestrator.sonar.model.CoverageMetrics
import com.workflow.orchestrator.sonar.model.FileCoverageData

/**
 * Aggregates per-file coverage into a single project-level [CoverageMetrics].
 *
 * SonarQube weights project coverage by each file's lines-to-cover, so a 5-line file and a
 * 5000-line file do not count equally. This aggregator is the fallback used only when the
 * project-level weighted measure is unavailable ([SonarDataService] prefers `getProjectMeasures`);
 * a straight arithmetic mean here materially misreported coverage on projects with many small
 * fully-covered files (audit sonar:F-16).
 *
 * Branch coverage is weighted by lines-to-cover as a proxy for conditions-to-cover (which the
 * plugin does not fetch) — an approximation, but strictly better than an unweighted mean and
 * consistent with the line weighting.
 */
object CoverageAggregator {

    /** Overall line + branch coverage, weighted by [FileCoverageData.linesToCover]. */
    fun overall(files: Collection<FileCoverageData>): CoverageMetrics =
        weighted(files, weight = { it.linesToCover }, line = { it.lineCoverage }, branch = { it.branchCoverage })

    /** New-code line + branch coverage, weighted by [FileCoverageData.newLinesToCover]. */
    fun newCode(files: Collection<FileCoverageData>): CoverageMetrics =
        weighted(files, weight = { it.newLinesToCover }, line = { it.newCoverage }, branch = { it.newBranchCoverage })

    /**
     * Weighted mean of the [line] and [branch] values, each weighted per file by [weight].
     * A file contributes to a metric only when both its weight (> 0) and that metric value are
     * present, so a null coverage value never counts as 0%. When no file carries a positive
     * weight the result is the unweighted mean of the present values (the pre-sonar:F-16 behavior).
     */
    private inline fun weighted(
        files: Collection<FileCoverageData>,
        weight: (FileCoverageData) -> Int?,
        line: (FileCoverageData) -> Double?,
        branch: (FileCoverageData) -> Double?,
    ): CoverageMetrics {
        if (files.isEmpty()) return CoverageMetrics(0.0, 0.0)

        var lineNumerator = 0.0
        var lineWeight = 0L
        var branchNumerator = 0.0
        var branchWeight = 0L
        for (f in files) {
            val w = (weight(f) ?: 0).coerceAtLeast(0)
            if (w == 0) continue
            line(f)?.let {
                lineNumerator += it * w
                lineWeight += w
            }
            branch(f)?.let {
                branchNumerator += it * w
                branchWeight += w
            }
        }

        if (lineWeight == 0L && branchWeight == 0L) {
            val lines = files.mapNotNull { line(it) }
            val branches = files.mapNotNull { branch(it) }
            return CoverageMetrics(
                if (lines.isEmpty()) 0.0 else lines.average(),
                if (branches.isEmpty()) 0.0 else branches.average(),
            )
        }
        return CoverageMetrics(
            if (lineWeight == 0L) 0.0 else lineNumerator / lineWeight,
            if (branchWeight == 0L) 0.0 else branchNumerator / branchWeight,
        )
    }
}
