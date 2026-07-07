package com.workflow.orchestrator.agent.session

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

class SessionLockTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `acquire succeeds on first attempt`() {
        val sessionDir = File(tempDir.toFile(), "session-1").also { it.mkdirs() }
        val lock = SessionLock.tryAcquire(sessionDir)
        assertNotNull(lock)
        lock!!.release()
    }

    @Test
    fun `second acquire on same dir fails`() {
        val sessionDir = File(tempDir.toFile(), "session-1").also { it.mkdirs() }
        val lock1 = SessionLock.tryAcquire(sessionDir)
        assertNotNull(lock1)
        val lock2 = SessionLock.tryAcquire(sessionDir)
        assertNull(lock2)
        lock1!!.release()
    }

    @Test
    fun `after release, can re-acquire`() {
        val sessionDir = File(tempDir.toFile(), "session-1").also { it.mkdirs() }
        val lock1 = SessionLock.tryAcquire(sessionDir)!!
        lock1.release()
        val lock2 = SessionLock.tryAcquire(sessionDir)
        assertNotNull(lock2)
        lock2!!.release()
    }

    @Test
    fun `isHeld is false for a leftover lock file that no process holds`() {
        val sessionDir = File(tempDir.toFile(), "session-leftover").also { it.mkdirs() }
        // A clean run leaves the .lock file behind: release() frees the OS lock but
        // does not delete the file. This is the leftover-file case that used to mask
        // the session from interrupted-session detection.
        SessionLock.tryAcquire(sessionDir)!!.release()
        assertTrue(File(sessionDir, ".lock").exists(), "release() must leave the .lock file on disk")
        assertFalse(SessionLock.isHeld(sessionDir), "an unheld leftover .lock file is NOT a live session")
    }

    @Test
    fun `isHeld is true while a lock is actively held`() {
        val sessionDir = File(tempDir.toFile(), "session-held").also { it.mkdirs() }
        val lock = SessionLock.tryAcquire(sessionDir)!!
        try {
            assertTrue(SessionLock.isHeld(sessionDir), "a held lock is a live session")
        } finally {
            lock.release()
        }
    }

    @Test
    fun `isHeld is false when no lock file exists`() {
        val sessionDir = File(tempDir.toFile(), "session-none").also { it.mkdirs() }
        assertFalse(SessionLock.isHeld(sessionDir))
        // The probe must not fabricate a .lock file for a session that never had one.
        assertFalse(File(sessionDir, ".lock").exists(), "probing a lock-less session must not create a .lock file")
    }
}
