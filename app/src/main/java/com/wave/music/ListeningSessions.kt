package com.wave.music

/**
 * The listening session a moment belongs to, measured by silence.
 *
 * A session is a run of listening with less than [LISTENING_SESSION_GAP_MS] between one entry ending
 * and the next beginning. The gap is measured from the **close**, not from the start: a single
 * forty-minute side is still one sitting, and measuring from the start would cut it in the middle of
 * the album. A change of account scope always opens a new session — two accounts are not one sitting.
 *
 * It is shared because the event and the impression have to name the same session. The impression is
 * written when the queue installs, before any entry begins, and M1 joins "shown" with "started": if
 * the two computed the session on their own they would drift exactly at the boundary — the install
 * that opens a session and the first entry that begins in it.
 */
internal class ListeningSessions {
    private var currentId: String? = null
    private var currentScope = ""
    private var lastClosedAtMs = 0L

    /**
     * The session for this moment, opening a new one when [nowMs] is more than the gap past the last
     * close, or when [accountScope] is not the one the session was opened in.
     *
     * Asking does not extend the session: what keeps it alive is an entry ending, which is what
     * [entryClosed] records. A queue that was installed and never played therefore does not stretch
     * the sitting it was prepared in.
     */
    fun idAt(nowMs: Long, accountScope: String): String {
        val current = currentId
        val expired = current == null || accountScope != currentScope ||
            nowMs - lastClosedAtMs > LISTENING_SESSION_GAP_MS
        if (expired) {
            val opened = "s:$nowMs"
            currentId = opened
            currentScope = accountScope
            lastClosedAtMs = nowMs
            return opened
        }
        return current
    }

    /** An entry ended here: the gap that closes a session is measured from this moment. */
    fun entryClosed(nowMs: Long) {
        lastClosedAtMs = nowMs
    }

    /** The account left: the next moment opens a session even if the same scope comes back. */
    fun reset() {
        currentId = null
        currentScope = ""
        lastClosedAtMs = 0L
    }
}
