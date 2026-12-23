package com.secrm

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** CI rules that are easy to drop by accident. Read from the workflow file itself (Gradle runs app tests in app/). */
class WorkflowTest {
    private val workflow = File("../.github/workflows/build.yml").readText()
    private fun trigger(name: String) = workflow.substringAfter("\n  $name:").substringBefore("\n  workflow_dispatch:")

    @Test fun docsOnlyPushesAndPullRequestsDoNotBuild() {
        // Without this, every docs commit on main republished the APK with a new version number and no app change.
        for (event in listOf("push", "pull_request")) {
            val block = trigger(event).substringBefore("\n  pull_request:")
            assertTrue("$event ignores Markdown", block.contains("paths-ignore") && block.contains("'**/*.md'"))
        }
    }

    @Test fun everyArtifactUploadKeepsItsFilesAtMostThreeDays() {
        // GitHub's default is 90 days, which filled the account's Actions storage quota.
        val uploads = workflow.split("uses: actions/upload-artifact@").drop(1).map { it.substringBefore("\n      - ") }
        assertTrue("the workflow uploads artifacts", uploads.isNotEmpty())
        for (step in uploads) {
            val name = Regex("""name: (\S+)""").find(step)?.groupValues?.get(1)
            val days = Regex("""retention-days: (\d+)""").find(step)?.groupValues?.get(1)?.toInt()
            assertTrue("$name sets retention-days of 3 or less (was $days)", days != null && days <= 3)
        }
    }
}
