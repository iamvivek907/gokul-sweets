package com.gokulsweets.restaurant.printing.enums;

/** Defines the supported print job status values. */
public enum PrintJobStatus {

    /** The queued value. */
    QUEUED,
    /** The claimed value. */
    CLAIMED,
    /** The printed value. */
    PRINTED,
    /** The failed value. */
    FAILED,
    /** Preparation ended before this ticket could print. */
    SUPERSEDED
}
