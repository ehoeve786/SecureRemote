package com.secrm.ui.sftp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PrunePartialsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val day = 24 * 60 * 60_000L
    private val now = 1_800_000_000_000L

    private fun partial(name: String, ageDays: Long, kept: Boolean = false): File {
        val dir = File(tmp.root, "sftp-partial").apply { mkdirs() }
        val f = File(dir, name).apply { writeBytes(ByteArray(10)); setLastModified(now - ageDays * day) }
        if (kept) SftpController.markKept(f)
        return f
    }

    @Test fun aPartialKeptForResumeSurvivesPastSevenDays() {
        val kept = partial("kept", ageDays = 10, kept = true)
        SftpController.prunePartials(tmp.root, now)
        assertTrue(kept.exists())
    }

    @Test fun anAbandonedPartialIsStillRemovedAfterSevenDays() {
        val abandoned = partial("abandoned", ageDays = 8)
        val fresh = partial("fresh", ageDays = 1)
        SftpController.prunePartials(tmp.root, now)
        assertFalse(abandoned.exists())
        assertTrue(fresh.exists())
    }

    @Test fun aKeptPartialGoesAfterThirtyDaysWithItsMarker() {
        val old = partial("old", ageDays = 31, kept = true)
        SftpController.prunePartials(tmp.root, now)
        assertFalse(old.exists())
        assertFalse(File(old.path + ".keep").exists())
    }

    @Test fun discardRemovesThePartialAndItsMarker() {
        val f = partial("done", ageDays = 0, kept = true)
        SftpController.discardPartial(f)
        assertFalse(f.exists())
        assertFalse(File(f.path + ".keep").exists())
    }

    @Test fun aMarkerWithoutItsPartialIsCleanedUp() {
        val f = partial("gone", ageDays = 0, kept = true)
        f.delete()
        SftpController.prunePartials(tmp.root, now)
        assertFalse(File(f.path + ".keep").exists())
    }
}
