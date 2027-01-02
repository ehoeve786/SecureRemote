package com.secrm.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.concurrent.thread

class LiveOutputTest {
    private fun LiveOutput.say(text: String) = sink(red = false).write(text.toByteArray())
    private fun LiveOutput.readAll() = reader().readBytes().toString(Charsets.UTF_8)

    /** Closing the terminal part way and tapping "Tap to watch" shows the output again, from the start. */
    @Test fun aSecondReaderStartsFromTheBeginning() {
        val out = LiveOutput()
        out.say("one\n")
        val first = out.reader()
        assertEquals("one\r\n", ByteArray(5).also { first.read(it) }.toString(Charsets.UTF_8))
        first.close()
        out.say("two\n")
        out.finish()
        assertEquals("one\r\ntwo\r\n", out.readAll())
        assertEquals(-1, first.read())
    }

    @Test fun aReaderWaitsForOutputAndEndsWhenTheCommandDoes() {
        val out = LiveOutput()
        var got = ""
        val t = thread { got = out.readAll() }
        out.say("late")
        out.finish()
        t.join(5_000)
        assertFalse(t.isAlive)
        assertEquals("late", got)
    }

    /** Otherwise each closed terminal leaves a thread waiting until the command next prints. */
    @Test fun closingAReaderEndsAReadThatIsWaiting() {
        val reader = LiveOutput().reader()
        val t = thread { reader.read() }
        while (t.state != Thread.State.WAITING) Thread.sleep(5)
        reader.close()
        t.join(5_000)
        assertFalse(t.isAlive)
    }

    @Test fun onlyTheLatestOutputIsKeptAndTheReaderSaysSo() {
        val out = LiveOutput(maxBytes = 80) // room for two chunks with their overhead
        listOf("aaaa", "bbbb", "cccc").forEach { out.say(it) }
        out.finish()
        val text = out.readAll()
        assertTrue(text, text.endsWith("bbbbcccc") && "dropped" in text && "aaaa" !in text)
    }

    @Test fun errorOutputIsRedAndLineEndsBecomeCrLfOnce() {
        val out = LiveOutput()
        out.sink(red = true).write("bad\n".toByteArray())
        out.say("x\r\ny\n")
        out.finish()
        assertEquals("\u001b[31mbad\r\n\u001b[0mx\r\ny\r\n", out.readAll())
    }
}
