package com.example.download

/**
 * Resume validation for direct MP4 transfers, ported from AnyFilm_Fix's DirectFileTransfer
 * (simplified for AnyFilm's single-range use case).
 *
 * The validator inspects a ranged (206) response against the state stored in the checkpoint
 * sidecar and decides whether the resume is safe to continue.
 */
object DirectResumeValidator {

    /** Thrown when the server's resume evidence does not match what we stored. */
    class ResumeNotSafe(message: String) : Exception(message)

    private val rangePattern = Regex("bytes (\\d+)-(\\d+)/(\\d+)")
    private val rangeUnknownTotal = Regex("bytes (\\d+)-(\\d+)/\\*")

    /**
     * Validator token: prefer a quoted ETag, else a non-blank Last-Modified.
     * Mirrors DirectFileTransfer.validator().
     */
    fun validatorToken(etag: String?, lastModified: String?): String {
        if (!etag.isNullOrBlank()) return etag
        if (!lastModified.isNullOrBlank()) return lastModified
        return ""
    }

    sealed class Verdict {
        /** Safe to append the 206 body at the expected offset. */
        data class Continue(val rangeStart: Long, val rangeEnd: Long) : Verdict()

        /** Resume evidence invalid → caller must delete the part file and restart from zero. */
        data class Restart(val reason: String) : Verdict()
    }

    /**
     * Validate a 206 response for a resume at [expectedOffset].
     *
     * Rules (from the task spec):
     *  - Content-Range "bytes S-E/T": require S == expectedOffset.
     *  - ETag/Last-Modified mismatch vs stored token → restart.
     *  - Unknown total (-1 or '*') accepted as long as S == expectedOffset.
     *  - Malformed Content-Range → restart.
     */
    fun validate206(
        contentRange: String?,
        etag: String?,
        lastModified: String?,
        expectedOffset: Long,
        storedValidator: String
    ): Verdict {
        if (contentRange.isNullOrBlank()) {
            return Verdict.Restart("Missing Content-Range on 206 response")
        }
        val match = rangePattern.matchEntire(contentRange.trim())
        val matchUnknown = rangeUnknownTotal.matchEntire(contentRange.trim())
        if (match == null && matchUnknown == null) {
            return Verdict.Restart("Unparseable Content-Range '$contentRange'")
        }
        val start = (match ?: matchUnknown)!!.groupValues[1].toLong()
        val end = (match ?: matchUnknown)!!.groupValues[2].toLong()
        if (start != expectedOffset) {
            return Verdict.Restart("Content-Range start $start != expected offset $expectedOffset")
        }
        if (end < start) {
            return Verdict.Restart("Content-Range end $end < start $start")
        }
        val current = validatorToken(etag, lastModified)
        if (storedValidator.isNotBlank() && current.isNotBlank() && current != storedValidator) {
            return Verdict.Restart("Resource changed on server (ETag/Last-Modified mismatch)")
        }
        return Verdict.Continue(start, end)
    }
}
