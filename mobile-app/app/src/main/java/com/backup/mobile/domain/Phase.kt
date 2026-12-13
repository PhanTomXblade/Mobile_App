package com.backup.mobile.domain

/**
 * User-visible transfer phases (spec Rev 1.2 pp. 3, 14).
 * UPLOADED_CHECKING means upload finished but nothing is verified: never show it as success.
 */
enum class Phase(val label: String, val terminal: Boolean = false) {
    QUEUED("Queued"),
    UPLOADING("Sending"),
    CHECKING_SAVED_FILE("Checking saved file on PC"),
    COMMITTING("Saving"),
    SAVED("Backed up", terminal = true),
    ALREADY_BACKED_UP("Already backed up", terminal = true),
    PAUSED("Paused"),
    WAITING_FOR_PC("Waiting for PC"),
    FAILED("Needs attention", terminal = true),
    CANCELLED("Cancelled", terminal = true);

    /** Only these phases count as a completed backup. */
    val isBackedUp: Boolean get() = this == SAVED || this == ALREADY_BACKED_UP

    /** Phases from which the queue may continue work. */
    val isActive: Boolean get() = this == UPLOADING || this == CHECKING_SAVED_FILE || this == COMMITTING

    /** Next phase on the happy path; null when terminal or not auto-advancing. */
    fun next(): Phase? = when (this) {
        QUEUED -> UPLOADING
        UPLOADING -> CHECKING_SAVED_FILE
        CHECKING_SAVED_FILE -> COMMITTING
        COMMITTING -> SAVED
        else -> null
    }
}
