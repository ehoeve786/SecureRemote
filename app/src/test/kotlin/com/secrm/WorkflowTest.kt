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
}
