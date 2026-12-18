package com.gokulsweets.restaurant.printing.service;

import com.gokulsweets.restaurant.kot.entity.Kot;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.printing.entity.PrintJob;
import com.gokulsweets.restaurant.printing.entity.PrinterDevice;
import com.gokulsweets.restaurant.printing.enums.PrintJobPurpose;
import com.gokulsweets.restaurant.printing.enums.PrintJobStatus;
import com.gokulsweets.restaurant.printing.enums.PrintJobType;
import com.gokulsweets.restaurant.printing.enums.PrinterStation;
import com.gokulsweets.restaurant.printing.repository.PrintJobRepository;
import com.gokulsweets.restaurant.printing.repository.PrinterDeviceRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

/** Coordinates print job operations. */
@Service
@RequiredArgsConstructor
@Slf4j
public class PrintJobService {

    private static final int DEFAULT_MAX_ATTEMPTS =
            AppConstant.PRINT_JOB_SERVICE_DEFAULT_MAX_ATTEMPTS;

    private final PrintJobRepository printJobRepository;

    private final PrinterDeviceRepository printerDeviceRepository;

    /*
     * =========================================================
     * ENSURE INITIAL KOT PRINT JOB
     * =========================================================
     *
     * Every KOT must have exactly one automatic INITIAL_KOT
     * print job.
     *
     * The database partial unique index on:
     *
     *      kot_id
     *      WHERE purpose = 'INITIAL_KOT'
     *
     * remains the final duplicate-protection layer.
     */
    /**
     * Ensures initial kot print job.
     *
     * @param kot the kot
     * @return the ensure initial kot print job result
     */
    @Transactional
    public PrintJob ensureInitialKotPrintJob(Kot kot) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(PrintJobService.class, "ensureInitialKotPrintJob(Kot)");
        try {
            validateKot(kot);
            Optional<PrintJob> existingJob =
                    printJobRepository.findByKotIdAndPurpose(
                            kot.getId(), PrintJobPurpose.INITIAL_KOT);
            if (existingJob.isPresent()) {
                PrintJob printJob = existingJob.get();
                log.debug(
                        "Initial KOT print job already exists: printJobId={}, kotId={},"
                                + " kotNumber={}, status={}",
                        printJob.getId(),
                        kot.getId(),
                        kot.getKotNumber(),
                        printJob.getStatus());
                return printJob;
            }
            PrintJob savedJob = createKotPrintJob(kot, PrintJobPurpose.INITIAL_KOT, null);
            if (savedJob.getPrinter() != null) {
                log.info(
                        "Initial KOT print job queued: printJobId={}, kotId={}, kotNumber={},"
                                + " branchId={}, printerId={}, station={}",
                        savedJob.getId(),
                        kot.getId(),
                        kot.getKotNumber(),
                        kot.getBranch().getId(),
                        savedJob.getPrinter().getId(),
                        savedJob.getStation());
            } else {
                /*
                 * This is not treated as a fatal error.
                 *
                 * The KOT and print job must remain durable even if
                 * the branch has not configured its physical printer.
                 */
                log.warn(
                        "Initial KOT print job queued without an assigned printer: printJobId={},"
                                + " kotId={}, kotNumber={}, branchId={}, station={}",
                        savedJob.getId(),
                        kot.getId(),
                        kot.getKotNumber(),
                        kot.getBranch().getId(),
                        savedJob.getStation());
            }
            return savedJob;
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    PrintJobService.class,
                    "ensureInitialKotPrintJob(Kot)");
        }
    }

    /*
     * =========================================================
     * CREATE KOT REPRINT JOB
     * =========================================================
     *
     * A reprint is intentionally NOT idempotent.
     *
     * Every explicit staff reprint request creates a brand-new
     * durable print_jobs row with purpose REPRINT.
     *
     * Example:
     *
     * INITIAL_KOT -> job 1
     * REPRINT     -> job 2
     * REPRINT     -> job 3
     *
     * This gives us a real print-job audit trail and avoids
     * mutating an already-completed INITIAL_KOT print job.
     */
    /**
     * Creates kot reprint job.
     *
     * @param kot the kot
     * @return the create kot reprint job result
     */
    @Transactional
    public PrintJob createKotReprintJob(Kot kot) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(PrintJobService.class, "createKotReprintJob(Kot)");
        try {
            validateKot(kot);
            PrintJob savedJob = createKotPrintJob(kot, PrintJobPurpose.REPRINT, null);
            if (savedJob.getPrinter() != null) {
                log.info(
                        "KOT reprint job queued: printJobId={}, kotId={}, kotNumber={},"
                                + " branchId={}, printerId={}, station={}",
                        savedJob.getId(),
                        kot.getId(),
                        kot.getKotNumber(),
                        kot.getBranch().getId(),
                        savedJob.getPrinter().getId(),
                        savedJob.getStation());
            } else {
                log.warn(
                        "KOT reprint job queued without an assigned printer: printJobId={},"
                                + " kotId={}, kotNumber={}, branchId={}, station={}",
                        savedJob.getId(),
                        kot.getId(),
                        kot.getKotNumber(),
                        kot.getBranch().getId(),
                        savedJob.getStation());
            }
            return savedJob;
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, PrintJobService.class, "createKotReprintJob(Kot)");
        }
    }

    /** Queues a distinct kitchen job for the order-locked preparation attempt. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void queueFreshPreparation(Kot kot, long preparationAuditId) {
        final long started =
                MethodTiming.start(PrintJobService.class, "queueFreshPreparation(Kot,long)");
        try {
            validateKot(kot);
            createKotPrintJob(kot, PrintJobPurpose.FRESH_PREPARATION, preparationAuditId);
        } finally {
            MethodTiming.finish(started, PrintJobService.class, "queueFreshPreparation(Kot,long)");
        }
    }

    /*
     * =========================================================
     * CREATE PRINT JOB
     * =========================================================
     */
    /**
     * Creates kot print job.
     *
     * @param kot the kot
     * @param purpose the purpose
     * @param preparationAuditId durable fresh-preparation attempt, or null
     * @return the create kot print job result
     */
    private PrintJob createKotPrintJob(Kot kot, PrintJobPurpose purpose, Long preparationAuditId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        PrintJobService.class, "createKotPrintJob(Kot,PrintJobPurpose,Long)");
        try {
            Long branchId = kot.getBranch().getId();
            Optional<PrinterDevice> printer =
                    printerDeviceRepository.findFirstByBranchIdAndStationAndActiveTrueOrderByIdAsc(
                            branchId, PrinterStation.KITCHEN);
            LocalDateTime now = LocalDateTime.now();
            PrintJob printJob = new PrintJob();
            printJob.setBranch(kot.getBranch());
            printJob.setKot(kot);
            printJob.setPrinter(printer.orElse(null));
            printJob.setJobType(PrintJobType.KOT);
            printJob.setPurpose(purpose);
            printJob.setPreparationAuditId(preparationAuditId);
            printJob.setStation(PrinterStation.KITCHEN);
            printJob.setStatus(PrintJobStatus.QUEUED);
            printJob.setCopies(1);
            printJob.setAttemptCount(0);
            printJob.setMaxAttempts(DEFAULT_MAX_ATTEMPTS);
            printJob.setQueuedAt(now);
            /*
             * New jobs are immediately claimable by the local
             * branch print agent.
             */
            printJob.setNextAttemptAt(now);
            return printJobRepository.saveAndFlush(printJob);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    PrintJobService.class,
                    "createKotPrintJob(Kot,PrintJobPurpose,Long)");
        }
    }

    /*
     * =========================================================
     * VALIDATION
     * =========================================================
     */
    /**
     * Validates kot.
     *
     * @param kot the kot
     */
    private void validateKot(Kot kot) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(PrintJobService.class, "validateKot(Kot)");
        try {
            if (kot == null) {
                throw new IllegalArgumentException("KOT is required.");
            }
            if (kot.getId() == null) {
                throw new IllegalStateException(
                        "The KOT must be persisted before a print job can be created.");
            }
            if (kot.getBranch() == null || kot.getBranch().getId() == null) {
                throw new IllegalStateException("The KOT branch is unavailable.");
            }
            if (kot.getKotNumber() == null || kot.getKotNumber().isBlank()) {
                throw new IllegalStateException("The KOT number is unavailable.");
            }
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, PrintJobService.class, "validateKot(Kot)");
        }
    }
}
