package app.myspoti.host.android

import org.junit.Assert.assertTrue
import org.junit.Test

class LastExitTest {
    @Test
    fun nativeTombstoneKeepsSignalAndLibraryNames() {
        val bytes = "abort message: process terminated\u0000signal 11 (SIGSEGV)\u0000#00 pc 1234 libexample.so\u0000".toByteArray()

        val lines = LastExit.tombstoneLines(bytes)

        assertTrue(lines.any { "SIGSEGV" in it })
        assertTrue(lines.any { "libexample.so" in it })
    }
}
