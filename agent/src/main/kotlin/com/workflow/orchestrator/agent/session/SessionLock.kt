package com.workflow.orchestrator.agent.session

import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException

class SessionLock private constructor(
    private val lockFile: RandomAccessFile,
    private val lock: FileLock
) {
    fun release() {
        try { lock.release() } catch (_: Exception) {}
        try { lockFile.close() } catch (_: Exception) {}
        // Intentionally does NOT delete the .lock file. On a hard crash the file is left
        // behind anyway (no cleanup runs), so file existence can never be a reliable "is this
        // session live" signal — the OS-held advisory lock is. Callers that need to know
        // whether a live loop owns a session must probe [isHeld], not File.exists().
    }

    companion object {
        private const val LOCK_FILE_NAME = ".lock"

        fun tryAcquire(sessionDir: File): SessionLock? {
            sessionDir.mkdirs()
            val file = File(sessionDir, LOCK_FILE_NAME)
            return try {
                val raf = RandomAccessFile(file, "rw")
                val lock = raf.channel.tryLock()
                if (lock != null) {
                    SessionLock(raf, lock)
                } else {
                    raf.close()
                    null
                }
            } catch (_: Exception) {
                null
            }
        }

        /**
         * True iff a live process currently holds the OS advisory lock on this session's
         * `.lock` file. This is the authoritative "is this session owned by a running loop"
         * signal — unlike file existence, which lingers after a clean release or a crash and
         * so permanently masks a session from interrupted-session detection (S11).
         *
         * A missing `.lock` file is trivially not held, and the probe never creates one (so it
         * is side-effect-free for lock-less sessions). If the file exists but the advisory lock
         * is free (the owning process exited or crashed — the OS releases the lock either way),
         * this returns false, correctly marking the leftover file as a resumable session.
         */
        fun isHeld(sessionDir: File): Boolean {
            val file = File(sessionDir, LOCK_FILE_NAME)
            if (!file.exists()) return false
            return try {
                RandomAccessFile(file, "rw").use { raf ->
                    val lock = raf.channel.tryLock()
                    if (lock != null) {
                        // We acquired it → no live owner. Release and report not-held.
                        lock.release()
                        false
                    } else {
                        // Another process holds an overlapping lock on this file.
                        true
                    }
                }
            } catch (_: OverlappingFileLockException) {
                // This JVM already holds the lock (e.g. our own in-flight resume). Held.
                true
            } catch (_: Exception) {
                false
            }
        }
    }
}
