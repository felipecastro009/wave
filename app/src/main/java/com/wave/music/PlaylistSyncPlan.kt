package com.wave.music

/**
 * What one playlist sync does with the evidence it has: the two snapshots against the shared base,
 * and the choice a person made in the conflict screen, if any.
 *
 * The choice is not a hint. "Please use the account's version" is a request to import it, so it wins
 * over the comparison — including when both sides changed, which is exactly the state that produced
 * the dialog. Reading it as anything else applies the choice backwards: the account loses the tracks
 * that only it had, which is the opposite of what was asked.
 */
internal enum class PlaylistSyncAction {
    /** Nothing differs on either side; only the stored base needs refreshing. */
    NOTHING,

    /** The account wins: its playlist is imported over the local copy. */
    PULL,

    /** The local copy wins: its tracks and name are written to the account. */
    PUSH,

    /** Both sides moved and nobody chose; the screen has to ask. */
    CONFLICT
}

/** The value the conflict screen stores when it asks for the account's version. */
internal const val PLAYLIST_FORCE_REMOTE = "remote"

/** The value the conflict screen stores when it asks for the local version. */
internal const val PLAYLIST_FORCE_LOCAL = "local"

/**
 * A queued conflict decision, together with the account state it was made against.
 *
 * The choice alone was not answerable: "use my version" is a destructive authorization, and the app
 * kept it indefinitely. When the account moved while the app was suspended, offline or retrying, the
 * next attempt applied a decision about a playlist that no longer existed in that shape and deleted
 * what had been added since. A bare choice is kept for rows written by a version that did not record
 * one; it is treated as stale as soon as an attempt starts, which costs a dialog and never a track.
 */
/** The account as it stood when a decision was taken: what the person was deciding about. */
internal data class ChoiceReference(
    val title: String?,
    val entries: List<Pair<String, String>>
)

internal data class PlaylistChoice(
    val kind: String,
    val reference: ChoiceReference?
) {
    /**
     * True when the account no longer matches the state this decision was made about.
     *
     * No reference means unknown, and unknown is stale: a missing read must never be read as "the
     * account has not changed". Treating it that way let a decision survive a failed read and delete
     * whatever had been added in the meantime.
     */
    fun isStale(currentTitle: String?, current: List<Pair<String, String>>): Boolean {
        val seen = reference ?: return true
        if (seen.entries != current) return true
        return seen.title != null && currentTitle != null && seen.title != currentTitle
    }
}

// The separator is a unit separator: no video id or occurrence id can contain it, so a malformed
// row fails to parse instead of splitting into something that looks valid.
private const val CHOICE_SEPARATOR = '\u001F'

/**
 * Marks a row that carries the account state of a conflict that is waiting for an answer. It is not
 * a decision, so nothing acts on it; it exists so the answer is measured against the same state the
 * question was asked about, instead of a fresh read taken after the person clicked.
 */
internal const val CHOICE_PENDING = "pending"

internal fun encodeChoice(kind: String, reference: ChoiceReference?): String {
    if (reference == null) return kind
    // An id that collides with the separators cannot be encoded honestly; dropping the reference
    // makes the decision stale, which asks again, which is the answer that cannot lose a track.
    // The title is part of the format too. Left unchecked, a title carrying the separator made the
    // row four parts long, which `decodeChoice` rejects — so the question was written with a
    // yardstick nobody could read back, and the dialog opened with every answer dead.
    val encodable = reference.title?.none { it == CHOICE_SEPARATOR } ?: true
    val entriesOk = reference.entries.none { (video, set) ->
        video.isEmpty() || set.isEmpty() || video.any { it in ",:" || it == CHOICE_SEPARATOR } ||
            set.any { it == ',' || it == CHOICE_SEPARATOR }
    }
    if (!encodable || !entriesOk) return kind
    if (!encodable) return kind
    val body = reference.entries.joinToString(",") { (video, set) -> "$video:$set" }
    return listOf(kind, reference.title.orEmpty(), body).joinToString(CHOICE_SEPARATOR.toString())
}

/**
 * The reference a question may be written with, or null when it cannot be written honestly.
 *
 * The dialog reads the reference back out of the row, so the test is a round trip: a reference the
 * encoder has to drop becomes a `CONFLICT` row with no readable yardstick, and the dialog then opens
 * with every button disabled. Callers that raise a question use this instead of trusting the
 * reference they happened to have.
 */
internal fun encodableReference(reference: ChoiceReference): ChoiceReference? =
    decodeChoice(encodeChoice(CHOICE_PENDING, reference))?.reference

/**
 * Reads a stored choice. Returns null for anything this build cannot read exactly as written, which
 * sends the playlist back to the merge — asking again is the safe answer.
 */
internal fun decodeChoice(raw: String?): PlaylistChoice? {
    if (raw == null) return null
    val parts = raw.split(CHOICE_SEPARATOR)
    val kind = parts[0]
    if (kind != PLAYLIST_FORCE_LOCAL && kind != PLAYLIST_FORCE_REMOTE && kind != CHOICE_PENDING) return null
    if (parts.size == 1) return PlaylistChoice(kind, null)
    // Anything other than the exact shape this build writes is not trusted: a row from a future or
    // corrupted build must not be read as a decision worth acting on.
    if (parts.size != 3) return null
    val title = parts[1].takeIf { it.isNotBlank() }
    val body = parts[2]
    val entries = if (body.isEmpty()) emptyList() else body.split(",").map { entry ->
        val colon = entry.indexOf(':')
        if (colon <= 0 || colon == entry.lastIndex) return null
        val video = entry.substring(0, colon)
        val set = entry.substring(colon + 1)
        if (video.isBlank() || set.isBlank()) return null
        video to set
    }
    return PlaylistChoice(kind, ChoiceReference(title, entries))
}

/** The reference a conflict stored when it was raised, if the row still carries one. */
internal fun conflictReference(raw: String?): ChoiceReference? =
    decodeChoice(raw)?.takeIf { it.kind == CHOICE_PENDING }?.reference

internal fun playlistSyncAction(
    force: String?,
    localChanged: Boolean,
    remoteChanged: Boolean
): PlaylistSyncAction = when {
    force == PLAYLIST_FORCE_REMOTE ->
        if (localChanged || remoteChanged) PlaylistSyncAction.PULL else PlaylistSyncAction.NOTHING
    force == PLAYLIST_FORCE_LOCAL ->
        if (localChanged || remoteChanged) PlaylistSyncAction.PUSH else PlaylistSyncAction.NOTHING
    localChanged && remoteChanged -> PlaylistSyncAction.CONFLICT
    remoteChanged -> PlaylistSyncAction.PULL
    localChanged -> PlaylistSyncAction.PUSH
    else -> PlaylistSyncAction.NOTHING
}

/**
 * The action for one attempt, after the one restriction that is not about choosing sides.
 *
 * [nothingToPush] says a push would send an empty playlist: every entry is a file on this device and
 * the account copy never held ours, so a push would empty it. That is a limit on **what the push may
 * send**, and the most it can do is refuse the push — turn a PUSH into NOTHING.
 *
 * It used to be answered with PULL whenever the account had a change, which is the opposite side. A
 * playlist that holds only local files cannot reach PUSH here except through an explicit "keep my
 * version" (without a stored choice, PUSH already means the account did not change), so the old
 * branch existed only to invert that answer: the person chose their own copy and got the account's
 * written over it.
 */
internal fun playlistActionFor(
    nothingToPush: Boolean,
    sameContents: Boolean,
    force: String?,
    localChanged: Boolean,
    remoteChanged: Boolean
): PlaylistSyncAction {
    if (sameContents) return PlaylistSyncAction.NOTHING
    val planned = playlistSyncAction(force, localChanged, remoteChanged)
    if (nothingToPush && planned == PlaylistSyncAction.PUSH) return PlaylistSyncAction.NOTHING
    return planned
}

/**
 * Whether the two sides already hold the same playlist.
 *
 * The base is what says which side moved, and a base can be missing: the row that held it is
 * deleted the moment a sync succeeds, and a create that was written but not confirmed leaves both
 * bases empty while both sides already carry the same tracks. Reading that as "both changed" asked
 * the person to resolve a disagreement that does not exist — and the only way out was to pick a side
 * in it. Equal contents are not a conflict, whatever the base remembers.
 */
internal fun playlistContentsMatch(
    localVideoIds: List<String>,
    remoteVideoIds: List<String>,
    localName: String?,
    remoteName: String?
): Boolean {
    if (localVideoIds != remoteVideoIds) return false
    return remoteName == null || localName == null || remoteName == localName
}

/**
 * Why a retry did or did not start.
 *
 * A single boolean made every refusal read as the interrupted create — the one case where "delete
 * or unlink" is the answer — and handed that advice to a disabled sync or a playlist of another
 * account, where it describes nothing.
 */
internal enum class PlaylistRetryResult {
    /** A durable sync row is queued and will run. */
    QUEUED,

    /** There is no link to retry, so the screen has nothing to show. */
    NOTHING_TO_DO,

    /** The app was killed while creating this playlist; the account may already have it. */
    UNCERTAIN_CREATE,

    /** This account, session or preference cannot sync the playlist right now. */
    UNAVAILABLE
}

/**
 * Whether an enqueue must leave the row already in the queue alone.
 *
 * A queued choice — "use the account's version", "use mine" — outranks the automatic pass the worker
 * runs before draining, which is what stops a fresh unforced sync from asking the question again or
 * pushing after the answer was to import. It does not outrank the person: a local edit made after the
 * choice is newer than it, and preserving the choice there would delete exactly what was just added.
 */
internal fun keepsQueuedChoice(automatic: Boolean, force: String?, queuedValue: String?): Boolean =
    automatic && force == null && queuedValue != null

/**
 * What happened to a track the picker added to a playlist the sync engine owns.
 *
 * The write belongs to the engine, not to the screen: it has to happen under the same lock the
 * engine replaces playlists with, or the engine can read the new entry, apply a queued decision and
 * delete it while the sheet still reports "added".
 */
/**
 * What happened to a local edit that had to go through the engine.
 *
 * Every edit of a mirrored playlist — add, remove, reorder, undo — has to be the same kind of
 * event: seen by the engine either before or after a replacement, never inside one. Each of them
 * was fixed one at a time, and each time the next one turned out to still insert first and warn the
 * engine afterwards.
 */
internal enum class PlaylistMutation {
    /** The edit ran inside the engine's lock and the sync was queued. */
    RAN,

    /** No link for this playlist in this account: the caller owns the plain local path. */
    NOT_LINKED,

    /** Held back after an interrupted write; the engine refuses to write to the account. */
    HELD,

    /** A saved or read-only copy, which the app keeps in step and the person cannot edit. */
    READ_ONLY,

    /**
     * The edit was applied locally and could not be recorded. Not a refusal by the engine: the
     * write failed here. Reported apart because a screen that says "not now" over a failed save is
     * telling the person the opposite of what happened.
     */
    FAILED
}

internal enum class PlaylistEntryAddition {
    ADDED,

    /** The playlist is held back after an interrupted write; nothing was queued. */
    HELD,

    /** A saved or read-only copy: the app keeps it in step, so it cannot be edited by hand. */
    READ_ONLY,

    /** No link for this playlist in this account; the caller takes the plain local path. */
    NOT_LINKED,

    /** The write itself failed. Nothing was added. */
    FAILED
}

/**
 * Whether the account changed the playlist between the read the push decision was made on and the
 * read the push is about to act on.
 *
 * Both directions matter, and watching only one is how each of them went wrong. An entry that
 * appeared in between has no local twin, so the removals computed against this read delete it —
 * some other client's addition, erased by a machine that never saw it. An entry that disappeared
 * reads as a local track that is missing from the account, so the additions put it back — undoing a
 * removal someone else made on purpose. Handing the turn back to the merge costs one pass, and the
 * merge is the only place that knows how to ask.
 */
internal fun remoteChangedSince(
    baseline: List<PlaylistMerge.RemoteEntry>,
    current: List<PlaylistMerge.RemoteEntry>
): Boolean = baseline != current

/**
 * Whether the account holds something this push did not put there.
 *
 * The check that guarded the start of a push compared the account with the baseline; the writes
 * themselves were never re-checked. Another client removing a track while our removal was in flight
 * therefore left the re-read short, `additions` read the missing track as one of ours, and the push
 * put it back — a machine undoing an edit nobody asked it to touch.
 *
 * Identity, not order: an add lands wherever the service decides to put it, and the move step exists
 * to fix the order afterwards. A rename made by someone else counts as a change too.
 *
 * @param expectedSetIds the occurrences the account should hold once our write landed.
 * @param actualSetIds what the account holds on the re-read.
 * @param actualTitle the title on the re-read, or null when the page carried no header.
 * @param baselineTitle the title the push started from.
 */
internal fun accountMovedBeyondOurWrite(
    expectedSetIds: Set<String>,
    actualSetIds: Set<String>,
    actualTitle: String?,
    baselineTitle: String?
// A baseline read with no header says nothing about the name, so it cannot disagree with one:
    // comparing against it made every push abort while the account simply had a title to show.
): Boolean = expectedSetIds != actualSetIds ||
    (actualTitle != null && baselineTitle != null && actualTitle != baselineTitle)
