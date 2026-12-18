package com.gokulsweets.restaurant.printing.service;

import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.printing.dto.admin.AdminPrintJobCountsResponse;
import com.gokulsweets.restaurant.printing.dto.admin.AdminPrintJobPageResponse;
import com.gokulsweets.restaurant.printing.dto.admin.AdminPrintJobResponse;
import com.gokulsweets.restaurant.printing.dto.admin.ExpiredPrintClaimResolution;
import com.gokulsweets.restaurant.printing.entity.PrintJob;
import com.gokulsweets.restaurant.printing.enums.PrintJobStatus;
import com.gokulsweets.restaurant.printing.repository.AdminPrintJobRepository;
import com.gokulsweets.restaurant.printing.repository.PrintJobRepository;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;
import com.gokulsweets.restaurant.staff.PermissionName;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/** Coordinates admin print job operations. */
@Service
@RequiredArgsConstructor
@Slf4j
public class AdminPrintJobService {

    private static final int DEFAULT_PAGE_SIZE =
            AppConstant.ADMIN_PRINT_JOB_SERVICE_DEFAULT_PAGE_SIZE;

    private static final int MAX_PAGE_SIZE = AppConstant.ADMIN_PRINT_JOB_SERVICE_MAX_PAGE_SIZE;

    private final AdminPrintJobRepository printJobRepository;
    private final PrintJobRepository claimRepository;

    private final StaffAuthorizationService staffAuthorizationService;

    /*
     * =========================================================
     * LIST
     * =========================================================
     */
    /**
     * Returns jobs.
     *
     * @param branchId the branch id
     * @param status the status
     * @param page the page
     * @param size the size
     * @return the get jobs result
     */
    @Transactional(readOnly = true)
    public AdminPrintJobPageResponse getJobs(
            Long branchId, PrintJobStatus status, Integer page, Integer size) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        AdminPrintJobService.class, "getJobs(Long,PrintJobStatus,Integer,Integer)");
        try {
            requireViewAccess(branchId);
            int safePage = page == null ? 0 : Math.max(0, page);
            int safeSize =
                    size == null ? DEFAULT_PAGE_SIZE : Math.max(1, Math.min(size, MAX_PAGE_SIZE));
            Page<PrintJob> result =
                    printJobRepository.findAdminJobs(
                            branchId, status, PageRequest.of(safePage, safeSize));
            List<AdminPrintJobResponse> jobs =
                    result.getContent().stream().map(this::toResponse).toList();
            return new AdminPrintJobPageResponse(
                    jobs,
                    result.getNumber(),
                    result.getSize(),
                    result.getTotalElements(),
                    result.getTotalPages());
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    AdminPrintJobService.class,
                    "getJobs(Long,PrintJobStatus,Integer,Integer)");
        }
    }

    /*
     * =========================================================
     * COUNTS
     * =========================================================
     */
    /**
     * Returns counts.
     *
     * @param branchId the branch id
     * @return the get counts result
     */
    @Transactional(readOnly = true)
    public AdminPrintJobCountsResponse getCounts(Long branchId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(AdminPrintJobService.class, "getCounts(Long)");
        try {
            requireViewAccess(branchId);
            return new AdminPrintJobCountsResponse(
                    printJobRepository.countByBranchIdAndStatus(branchId, PrintJobStatus.QUEUED),
                    printJobRepository.countByBranchIdAndStatus(branchId, PrintJobStatus.CLAIMED),
                    printJobRepository.countByBranchIdAndStatus(branchId, PrintJobStatus.PRINTED),
                    printJobRepository.countByBranchIdAndStatus(branchId, PrintJobStatus.FAILED),
                    printJobRepository.countPermanentFailures(branchId));
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, AdminPrintJobService.class, "getCounts(Long)");
        }
    }

    /*
     * =========================================================
     * MANUAL RETRY
     * =========================================================
     */
    /**
     * Retries admin print job data and returns the {@code AdminPrintJobResponse} result.
     *
     * <p>Authorization checks include {@code PermissionName.ORDER_START_PREPARATION}.
     *
     * <p>Delegates to {@code printJobRepository.findForRetry(...)}, {@code
     * staffAuthorizationService.requirePermission(...)}, {@code
     * staffAuthorizationService.requireBranchAccess(...)}, {@code
     * printJobRepository.saveAndFlush(...)}.
     *
     * @param printJobId the print job id supplied to this method
     * @return the value of {@code toResponse(saved)}
     * @throws ResponseStatusException when the method rejects the request with {@code A printed job
     *     cannot be retried as the same print job.}; {@code The print job is currently claimed by a
     *     print agent.}
     */
    @Transactional
    public AdminPrintJobResponse retry(Long printJobId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(AdminPrintJobService.class, "retry(Long)");
        try {
            PrintJob printJob =
                    printJobRepository
                            .findForRetry(printJobId)
                            .orElseThrow(
                                    () ->
                                            new ResponseStatusException(
                                                    HttpStatus.NOT_FOUND,
                                                    "Print job does not exist."));
            Long branchId = printJob.getBranch().getId();
            /*
             * Retrying a KOT means sending kitchen work again.
             * Reuse the preparation permission for now rather than
             * introducing a new permission in the middle of this phase.
             */
            staffAuthorizationService.requirePermission(PermissionName.ORDER_START_PREPARATION);
            staffAuthorizationService.requireBranchAccess(branchId);
            if (printJob.getStatus() == PrintJobStatus.PRINTED) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "A printed job cannot be retried as the same print job.");
            }
            if (printJob.getStatus() == PrintJobStatus.SUPERSEDED) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "This kitchen preparation has already ended.");
            }
            if (printJob.getStatus() == PrintJobStatus.CLAIMED) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "The print job is currently claimed by a print agent.");
            }
            clearClaim(printJob);
            requeue(printJob, LocalDateTime.now());
            PrintJob saved = printJobRepository.saveAndFlush(printJob);
            log.info(
                    "Admin manually requeued print job: printJobId={}, kotId={}, branchId={}",
                    saved.getId(),
                    saved.getKot().getId(),
                    branchId);
            return toResponse(saved);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, AdminPrintJobService.class, "retry(Long)");
        }
    }

    /**
     * Resolves a final claim stranded before a receipt reached the server. A live or changed claim
     * requires a fresh review. Retry only after staff rule out an existing print.
     */
    @Transactional
    public AdminPrintJobResponse resolveExpiredClaim(
            Long printJobId, ExpiredPrintClaimResolution request) {
        final long started =
                MethodTiming.start(
                        AdminPrintJobService.class,
                        "resolveExpiredClaim(Long,ExpiredPrintClaimResolution)");
        try {
            staffAuthorizationService.requirePermission(PermissionName.ORDER_START_PREPARATION);
            PrintJob job =
                    claimRepository
                            .findForAcknowledgement(printJobId)
                            .orElseThrow(
                                    () ->
                                            new ResponseStatusException(
                                                    HttpStatus.NOT_FOUND,
                                                    "Print job does not exist."));
            staffAuthorizationService.requireBranchAccess(job.getBranch().getId());
            if (!request.paperAndSpoolerChecked() || request.outcome() == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Check the paper and printer queue before resolving the ticket.");
            }
            LocalDateTime now = LocalDateTime.now();
            if (!isExpiredFinalClaim(job, now)
                    || !Objects.equals(request.claimExpiresAt(), job.getClaimExpiresAt())) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "The print claim changed. Refresh the queue and check the ticket again.");
            }

            if (job.getClaimToken() != null && job.getClaimedByAgent() != null) {
                claimRepository.recordStaffResolution(
                        printJobId, job.getClaimToken(), job.getClaimedByAgent());
            }

            // A late no-write or operator retry receipt for this claim must not alter a newer
            // claim.
            job.setFailedClaimToken(job.getClaimToken());
            job.setFailedClaimAgent(job.getClaimedByAgent());
            clearClaim(job);
            if (request.outcome() == ExpiredPrintClaimResolution.Outcome.PRINTED) {
                job.setStatus(PrintJobStatus.PRINTED);
                job.setPrintedAt(now);
                job.setNextAttemptAt(null);
            } else if (claimRepository.isObsoletePreparation(printJobId)) {
                job.setStatus(PrintJobStatus.SUPERSEDED);
                job.setNextAttemptAt(null);
            } else {
                requeue(job, now);
            }
            PrintJob resolved = claimRepository.saveAndFlush(job);
            log.info(
                    "Staff reconciled expired print claim: printJobId={}, branchId={}, outcome={},"
                            + " status={}",
                    printJobId,
                    job.getBranch().getId(),
                    request.outcome(),
                    resolved.getStatus());
            return toResponse(resolved);
        } finally {
            MethodTiming.finish(
                    started,
                    AdminPrintJobService.class,
                    "resolveExpiredClaim(Long,ExpiredPrintClaimResolution)");
        }
    }

    /**
     * A final expired claim needs staff verification because it cannot be reclaimed automatically.
     */
    private boolean isExpiredFinalClaim(PrintJob job, LocalDateTime now) {
        final long started =
                MethodTiming.start(
                        AdminPrintJobService.class, "isExpiredFinalClaim(PrintJob,LocalDateTime)");
        try {
            return job.getStatus() == PrintJobStatus.CLAIMED
                    && job.getClaimExpiresAt() != null
                    && !job.getClaimExpiresAt().isAfter(now)
                    && job.getAttemptCount() >= job.getMaxAttempts();
        } finally {
            MethodTiming.finish(
                    started,
                    AdminPrintJobService.class,
                    "isExpiredFinalClaim(PrintJob,LocalDateTime)");
        }
    }

    /** Restores the automatic attempt budget after an operator approves a retry. */
    private void requeue(PrintJob job, LocalDateTime now) {
        final long started =
                MethodTiming.start(AdminPrintJobService.class, "requeue(PrintJob,LocalDateTime)");
        try {
            job.setAttemptCount(0);
            job.setStatus(PrintJobStatus.QUEUED);
            job.setNextAttemptAt(now);
            job.setFailedAt(null);
            job.setLastErrorCode(null);
            job.setLastErrorMessage(null);
        } finally {
            MethodTiming.finish(
                    started, AdminPrintJobService.class, "requeue(PrintJob,LocalDateTime)");
        }
    }

    /** Releases the live claim while keeping any previously recorded receipt. */
    private void clearClaim(PrintJob job) {
        final long started = MethodTiming.start(AdminPrintJobService.class, "clearClaim(PrintJob)");
        try {
            job.setClaimToken(null);
            job.setClaimedByAgent(null);
            job.setClaimedAt(null);
            job.setClaimExpiresAt(null);
        } finally {
            MethodTiming.finish(started, AdminPrintJobService.class, "clearClaim(PrintJob)");
        }
    }

    /*
     * =========================================================
     * AUTHORIZATION
     * =========================================================
     */
    /**
     * Requires view access.
     *
     * @param branchId the branch id
     */
    private void requireViewAccess(Long branchId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(AdminPrintJobService.class, "requireViewAccess(Long)");
        try {
            staffAuthorizationService.requirePermission(PermissionName.ORDER_VIEW);
            staffAuthorizationService.requireBranchAccess(branchId);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    AdminPrintJobService.class,
                    "requireViewAccess(Long)");
        }
    }

    /*
     * =========================================================
     * RESPONSE
     * =========================================================
     */
    /**
     * Tos response.
     *
     * @param printJob the print job
     * @return the to response result
     */
    private AdminPrintJobResponse toResponse(PrintJob printJob) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(AdminPrintJobService.class, "toResponse(PrintJob)");
        try {
            return new AdminPrintJobResponse(
                    printJob.getId(),
                    printJob.getBranch().getId(),
                    printJob.getBranch().getName(),
                    printJob.getKot().getId(),
                    printJob.getKot().getKotNumber(),
                    printJob.getKot().getOrder().getOrderNumber(),
                    printJob.getKot().getOrder().getCustomerOrderNumber(),
                    printJob.getPrinter() == null ? null : printJob.getPrinter().getId(),
                    printJob.getPrinter() == null ? null : printJob.getPrinter().getName(),
                    printJob.getJobType(),
                    printJob.getPurpose(),
                    printJob.getStation(),
                    printJob.getStatus(),
                    printJob.getCopies(),
                    printJob.getAttemptCount(),
                    printJob.getMaxAttempts(),
                    printJob.getClaimedByAgent(),
                    printJob.getClaimedAt(),
                    printJob.getClaimExpiresAt(),
                    isExpiredFinalClaim(printJob, LocalDateTime.now()),
                    printJob.getQueuedAt(),
                    printJob.getFirstAttemptAt(),
                    printJob.getLastAttemptAt(),
                    printJob.getPrintedAt(),
                    printJob.getFailedAt(),
                    printJob.getNextAttemptAt(),
                    printJob.getLastErrorCode(),
                    printJob.getLastErrorMessage());
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, AdminPrintJobService.class, "toResponse(PrintJob)");
        }
    }
}
