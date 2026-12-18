package com.gokulsweets.restaurant.printing.dto.admin;

import jakarta.validation.constraints.NotNull;

import java.time.LocalDateTime;

/** An operator's paper and spooler check for the exact expired claim they reviewed. */
public record ExpiredPrintClaimResolution(
        @NotNull LocalDateTime claimExpiresAt,
        @NotNull Outcome outcome,
        boolean paperAndSpoolerChecked) {
    /** Verified result after staff inspect the paper and printer queue. */
    public enum Outcome {
        /** Staff found a completed ticket. */
        PRINTED,
        /** Staff verified the ticket did not print and cleared any unfinished copy. */
        RETRY
    }
}
