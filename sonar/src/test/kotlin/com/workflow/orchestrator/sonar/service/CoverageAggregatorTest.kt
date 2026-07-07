package com.workflow.orchestrator.sonar.service

import com.workflow.orchestrator.sonar.model.FileCoverageData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Pins [CoverageAggregator] to SonarQube's lines-to-cover-weighted aggregation
 * (audit sonar:F-16). The former straight arithmetic mean over per-file coverage
 * materially misreported projects with many small fully-covered files.
 */
class CoverageAggregatorTest {

    private fun file(
        path: String,
        line: Double,
        branch: Double = 0.0,
        linesToCover: Int? = null,
        newCoverage: Double? = null,
        newBranchCoverage: Double? = null,
        newLinesToCover: Int? = null,
    ) = FileCoverageData(
        filePath = path,
        lineCoverage = line,
        branchCoverage = branch,
        uncoveredLines = 0,
        uncoveredConditions = 0,
        lineStatuses = emptyMap(),
        linesToCover = linesToCover,
        newCoverage = newCoverage,
        newBranchCoverage = newBranchCoverage,
        newLinesToCover = newLinesToCover,
        projectKey = "proj",
    )

    @Test
    fun `overall line coverage is weighted by lines-to-cover`() {
        // Straight mean would be 50%; weighted by lines-to-cover the big uncovered file dominates.
        val files = listOf(
            file("Small.kt", line = 100.0, linesToCover = 10),
            file("Big.kt", line = 0.0, linesToCover = 90),
        )
        val metrics = CoverageAggregator.overall(files)
        assertEquals(10.0, metrics.lineCoverage, 1e-9)
    }

    @Test
    fun `overall branch coverage is weighted by lines-to-cover`() {
        val files = listOf(
            file("Small.kt", line = 100.0, branch = 100.0, linesToCover = 10),
            file("Big.kt", line = 0.0, branch = 50.0, linesToCover = 90),
        )
        val metrics = CoverageAggregator.overall(files)
        // (100*10 + 50*90) / 100 = 55
        assertEquals(55.0, metrics.branchCoverage, 1e-9)
    }

    @Test
    fun `overall falls back to unweighted mean when no lines-to-cover present`() {
        val files = listOf(
            file("A.kt", line = 80.0, branch = 40.0),
            file("B.kt", line = 20.0, branch = 60.0),
        )
        val metrics = CoverageAggregator.overall(files)
        assertEquals(50.0, metrics.lineCoverage, 1e-9)
        assertEquals(50.0, metrics.branchCoverage, 1e-9)
    }

    @Test
    fun `empty input yields zero`() {
        val metrics = CoverageAggregator.overall(emptyList())
        assertEquals(0.0, metrics.lineCoverage, 1e-9)
        assertEquals(0.0, metrics.branchCoverage, 1e-9)
    }

    @Test
    fun `files with zero lines-to-cover drop out of the weighting`() {
        val files = listOf(
            file("Covered.kt", line = 100.0, linesToCover = 50),
            file("NoExecutableLines.kt", line = 0.0, linesToCover = 0),
        )
        // The 0-lines-to-cover file must not drag the aggregate down to 50%.
        assertEquals(100.0, CoverageAggregator.overall(files).lineCoverage, 1e-9)
    }

    @Test
    fun `new-code coverage is weighted by new-lines-to-cover`() {
        val files = listOf(
            file("A.kt", line = 0.0, newCoverage = 100.0, newLinesToCover = 5),
            file("B.kt", line = 0.0, newCoverage = 0.0, newLinesToCover = 15),
        )
        // (100*5 + 0*15) / 20 = 25
        assertEquals(25.0, CoverageAggregator.newCode(files).lineCoverage, 1e-9)
    }

    @Test
    fun `new-code coverage ignores files whose new-coverage value is absent`() {
        val files = listOf(
            file("A.kt", line = 0.0, newCoverage = 80.0, newLinesToCover = 10),
            // newLinesToCover present but newCoverage null — must not count as 0% and halve the result.
            file("B.kt", line = 0.0, newCoverage = null, newLinesToCover = 10),
        )
        assertEquals(80.0, CoverageAggregator.newCode(files).lineCoverage, 1e-9)
    }
}
