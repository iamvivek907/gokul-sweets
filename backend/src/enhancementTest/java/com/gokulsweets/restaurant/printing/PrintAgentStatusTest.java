package com.gokulsweets.restaurant.printing;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.gokulsweets.restaurant.branch.Branch;
import com.gokulsweets.restaurant.delivery.DeliveryOrderWindowLookup;
import com.gokulsweets.restaurant.kot.entity.Kot;
import com.gokulsweets.restaurant.kot.repository.KotRepository;
import com.gokulsweets.restaurant.order.entity.Order;
import com.gokulsweets.restaurant.printing.controller.PrintAgentController;
import com.gokulsweets.restaurant.printing.dto.PrintAgentClaimRequest;
import com.gokulsweets.restaurant.printing.dto.PrintAgentFailedRequest;
import com.gokulsweets.restaurant.printing.dto.PrintAgentPrintedRequest;
import com.gokulsweets.restaurant.printing.dto.admin.ExpiredPrintClaimResolution;
import com.gokulsweets.restaurant.printing.dto.admin.ExpiredPrintClaimResolution.Outcome;
import com.gokulsweets.restaurant.printing.entity.PrintJob;
import com.gokulsweets.restaurant.printing.enums.PrintJobStatus;
import com.gokulsweets.restaurant.printing.enums.PrinterStation;
import com.gokulsweets.restaurant.printing.repository.*;
import com.gokulsweets.restaurant.printing.service.AdminPrintJobService;
import com.gokulsweets.restaurant.printing.service.PrintAgentAuthenticationService;
import com.gokulsweets.restaurant.printing.service.PrintAgentService;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;
import com.gokulsweets.restaurant.staff.PermissionName;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.Optional;

class PrintAgentStatusTest {
    private final PrintJobRepository jobs = mock(PrintJobRepository.class);
    private final PrintAgentService service =
            new PrintAgentService(
                    mock(PrintAgentHeartbeatRepository.class),
                    mock(PrintJobClaimRepository.class),
                    jobs,
                    mock(PrinterDeviceRepository.class),
                    mock(KotRepository.class),
                    mock(DeliveryOrderWindowLookup.class),
                    mock(
                            com.gokulsweets.restaurant.printing.service.PrintStationControlService
                                    .class));

    private PrintJob job(PrintJobStatus status) {
        Branch branch = new Branch();
        branch.setId(1L);
        PrintJob job = new PrintJob();
        job.setId(12L);
        job.setBranch(branch);
        job.setStation(PrinterStation.KITCHEN);
        job.setStatus(status);
        when(jobs.findById(12L)).thenReturn(Optional.of(job));
        return job;
    }

    @Test
    void terminalStatusCanBeReadAfterClaimWasClearedWithoutUpdatingAnything() {
        PrintJob job = job(PrintJobStatus.PRINTED);
        var response =
                service.getJobStatus(
                        12L, new PrintAgentClaimRequest(1L, "shop", PrinterStation.KITCHEN));
        assertThat(response.status()).isEqualTo(PrintJobStatus.PRINTED);
        assertThat(response.printJobId()).isEqualTo(12L);
        assertThat(response.branchId()).isEqualTo(1L);
        assertThat(job.getClaimToken()).isNull();
        verify(jobs).findById(12L);
        verifyNoMoreInteractions(jobs);
    }

    @Test
    void otherBranchAndStationAreNotDisclosed() {
        job(PrintJobStatus.PRINTED);
        for (var request :
                new PrintAgentClaimRequest[] {
                    new PrintAgentClaimRequest(2L, "shop", PrinterStation.KITCHEN),
                    new PrintAgentClaimRequest(1L, "shop", PrinterStation.BILLING)
                }) {
            assertThatThrownBy(() -> service.getJobStatus(12L, request))
                    .isInstanceOfSatisfying(
                            ResponseStatusException.class,
                            error -> assertThat(error.getStatusCode().value()).isEqualTo(404));
        }
    }

    @Test
    void nonTerminalStatusIsReturnedWithoutAcknowledgingIt() {
        PrintJob job = job(PrintJobStatus.CLAIMED);
        var response =
                service.getJobStatus(
                        12L, new PrintAgentClaimRequest(1L, "shop", PrinterStation.KITCHEN));
        assertThat(response.status()).isEqualTo(PrintJobStatus.CLAIMED);
        assertThat(job.getStatus()).isEqualTo(PrintJobStatus.CLAIMED);
        verify(jobs).findById(12L);
        verifyNoMoreInteractions(jobs);
    }

    @Test
    void missingJobReturnsNotFound() {
        when(jobs.findById(12L)).thenReturn(Optional.empty());
        assertThatThrownBy(
                        () ->
                                service.getJobStatus(
                                        12L,
                                        new PrintAgentClaimRequest(
                                                1L, "shop", PrinterStation.KITCHEN)))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode().value()).isEqualTo(404));
    }

    @Test
    void lostFailureReplyCanBeRepeatedWithoutMovingRetryTime() {
        PrintJob job = job(PrintJobStatus.CLAIMED);
        Kot kot = new Kot();
        kot.setId(9L);
        job.setKot(kot);
        job.setClaimedByAgent("shop");
        job.setClaimToken("claim-1");
        job.setAttemptCount(1);
        when(jobs.findForAcknowledgement(12L)).thenReturn(Optional.of(job));
        var request =
                new PrintAgentFailedRequest(
                        "shop", "claim-1", "OPERATOR_APPROVED_RETRY", "Checked paper");
        service.markFailed(12L, request);
        var retryAt = job.getNextAttemptAt();
        var failedAt = job.getFailedAt();
        assertThat(job.getClaimToken()).isNull();
        assertThat(job.getFailedClaimToken()).isEqualTo("claim-1");
        service.markFailed(12L, request);
        assertThat(job.getStatus()).isEqualTo(PrintJobStatus.FAILED);
        assertThat(job.getNextAttemptAt()).isEqualTo(retryAt);
        assertThat(job.getFailedAt()).isEqualTo(failedAt);
        verify(jobs, times(1)).saveAndFlush(job);
    }

    @Test
    void unwrittenLastAttemptBecomesFailedAndDuplicateReceiptIsHarmless() {
        PrintJob job = job(PrintJobStatus.CLAIMED);
        Kot kot = new Kot();
        kot.setId(9L);
        job.setKot(kot);
        job.setClaimedByAgent("shop");
        job.setClaimToken("claim-5");
        job.setClaimExpiresAt(LocalDateTime.now().minusMinutes(5));
        job.setAttemptCount(5);
        job.setMaxAttempts(5);
        when(jobs.findForAcknowledgement(12L)).thenReturn(Optional.of(job));
        var request =
                new PrintAgentFailedRequest(
                        "shop", "claim-5", "WRITE_NOT_STARTED", "No ticket bytes were sent.");
        service.markFailed(12L, request);
        service.markFailed(12L, request);
        assertThat(job.getStatus()).isEqualTo(PrintJobStatus.FAILED);
        assertThat(job.getClaimToken()).isNull();
        assertThat(job.getNextAttemptAt()).isNull();
        assertThat(job.getLastErrorCode()).isEqualTo("WRITE_NOT_STARTED");
        verify(jobs, times(1)).saveAndFlush(job);
    }

    @Test
    void oldFailureReceiptCannotAlterANewerClaim() {
        PrintJob job = job(PrintJobStatus.CLAIMED);
        job.setClaimedByAgent("shop");
        job.setClaimToken("claim-2");
        job.setFailedClaimAgent("shop");
        job.setFailedClaimToken("claim-1");
        when(jobs.findForAcknowledgement(12L)).thenReturn(Optional.of(job));
        service.markFailed(
                12L,
                new PrintAgentFailedRequest(
                        "shop", "claim-1", "OPERATOR_APPROVED_RETRY", "Checked paper"));
        assertThat(job.getStatus()).isEqualTo(PrintJobStatus.CLAIMED);
        assertThat(job.getClaimToken()).isEqualTo("claim-2");
        verify(jobs, never()).saveAndFlush(any());
    }

    @Test
    void staffCanResolveTheExpiredFinalClaimWithoutAJournalAndIgnoreALateReceipt() {
        var staff = mock(StaffAuthorizationService.class);
        var admin = new AdminPrintJobService(mock(AdminPrintJobRepository.class), jobs, staff);
        PrintJob job = expiredFinalClaim();
        var expiration = job.getClaimExpiresAt();
        assertThat(
                        admin.resolveExpiredClaim(
                                        12L,
                                        new ExpiredPrintClaimResolution(
                                                expiration, Outcome.RETRY, true))
                                .status())
                .isEqualTo(PrintJobStatus.QUEUED);
        verify(staff).requirePermission(PermissionName.ORDER_START_PREPARATION);
        verify(staff).requireBranchAccess(1L);
        verify(jobs).recordStaffResolution(12L, "final-claim", "shop");
        assertThat(job.getClaimToken()).isNull();
        assertThat(job.getClaimExpiresAt()).isNull();
        assertThat(job.getAttemptCount()).isZero();
        assertThatThrownBy(
                        () ->
                                admin.resolveExpiredClaim(
                                        12L,
                                        new ExpiredPrintClaimResolution(
                                                expiration, Outcome.RETRY, true)))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));

        service.markFailed(
                12L,
                new PrintAgentFailedRequest(
                        "shop", "final-claim", "WRITE_NOT_STARTED", "No print"));
        assertThat(job.getStatus()).isEqualTo(PrintJobStatus.QUEUED);
        verify(jobs, times(1)).saveAndFlush(job);
    }

    @Test
    void expiredResolutionRejectsUnverifiedChangedLiveAndNonFinalClaims() {
        var admin =
                new AdminPrintJobService(
                        mock(AdminPrintJobRepository.class),
                        jobs,
                        mock(StaffAuthorizationService.class));
        PrintJob job = expiredFinalClaim();
        var expiration = job.getClaimExpiresAt();
        assertThatThrownBy(
                        () ->
                                admin.resolveExpiredClaim(
                                        12L,
                                        new ExpiredPrintClaimResolution(
                                                expiration, Outcome.PRINTED, false)))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        error ->
                                assertThat(error.getStatusCode())
                                        .isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(
                        () ->
                                admin.resolveExpiredClaim(
                                        12L,
                                        new ExpiredPrintClaimResolution(
                                                expiration.minusMinutes(1), Outcome.PRINTED, true)))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));

        var live = LocalDateTime.now().plusMinutes(10);
        job.setClaimExpiresAt(live);
        assertThatThrownBy(
                        () ->
                                admin.resolveExpiredClaim(
                                        12L,
                                        new ExpiredPrintClaimResolution(
                                                live, Outcome.PRINTED, true)))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));

        job.setClaimExpiresAt(expiration);
        job.setAttemptCount(4);
        assertThatThrownBy(
                        () ->
                                admin.resolveExpiredClaim(
                                        12L,
                                        new ExpiredPrintClaimResolution(
                                                expiration, Outcome.PRINTED, true)))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        verify(jobs, never()).saveAndFlush(any());
    }

    @Test
    void confirmedPaperOrAnObsoleteRemakeCannotBeRequeuedByRecovery() {
        var admin =
                new AdminPrintJobService(
                        mock(AdminPrintJobRepository.class),
                        jobs,
                        mock(StaffAuthorizationService.class));
        PrintJob printed = expiredFinalClaim();
        assertThat(
                        admin.resolveExpiredClaim(
                                        12L,
                                        new ExpiredPrintClaimResolution(
                                                printed.getClaimExpiresAt(), Outcome.PRINTED, true))
                                .status())
                .isEqualTo(PrintJobStatus.PRINTED);
        assertThat(printed.getPrintedAt()).isNotNull();

        PrintJob obsolete = expiredFinalClaim();
        when(jobs.isObsoletePreparation(12L)).thenReturn(true);
        assertThat(
                        admin.resolveExpiredClaim(
                                        12L,
                                        new ExpiredPrintClaimResolution(
                                                obsolete.getClaimExpiresAt(), Outcome.RETRY, true))
                                .status())
                .isEqualTo(PrintJobStatus.SUPERSEDED);
        assertThat(obsolete.getNextAttemptAt()).isNull();
    }

    private PrintJob expiredFinalClaim() {
        PrintJob job = job(PrintJobStatus.CLAIMED);
        Kot kot = new Kot();
        kot.setId(9L);
        kot.setOrder(new Order());
        job.setKot(kot);
        job.setClaimToken("final-claim");
        job.setClaimedByAgent("shop");
        job.setClaimExpiresAt(LocalDateTime.now().minusMinutes(2));
        job.setAttemptCount(5);
        job.setMaxAttempts(5);
        when(jobs.findForAcknowledgement(12L)).thenReturn(Optional.of(job));
        when(jobs.saveAndFlush(job)).thenReturn(job);
        return job;
    }

    @Test
    void wrongAgentOrTokenCannotUseFailureReceipt() {
        PrintJob job = job(PrintJobStatus.FAILED);
        job.setFailedClaimAgent("shop");
        job.setFailedClaimToken("claim-1");
        when(jobs.findForAcknowledgement(12L)).thenReturn(Optional.of(job));
        for (var request :
                new PrintAgentFailedRequest[] {
                    new PrintAgentFailedRequest(
                            "other", "claim-1", "OPERATOR_APPROVED_RETRY", "Checked paper"),
                    new PrintAgentFailedRequest(
                            "shop", "wrong-token", "OPERATOR_APPROVED_RETRY", "Checked paper")
                }) {
            assertThatThrownBy(() -> service.markFailed(12L, request))
                    .isInstanceOfSatisfying(
                            ResponseStatusException.class,
                            error -> assertThat(error.getStatusCode().value()).isEqualTo(409));
        }
        verify(jobs, never()).saveAndFlush(any());
    }

    @Test
    void onlyTheActiveClaimCanAuthorizeAWriteAndExtendTheLease() {
        PrintJob job = job(PrintJobStatus.CLAIMED);
        job.setClaimedByAgent("shop");
        job.setClaimToken("claim-1");
        var initialDeadline = LocalDateTime.now().plusSeconds(20);
        job.setClaimExpiresAt(initialDeadline);
        when(jobs.findForAcknowledgement(12L)).thenReturn(Optional.of(job));

        assertThatThrownBy(
                        () ->
                                service.authorizeWrite(
                                        12L, new PrintAgentPrintedRequest("shop", "wrong")))
                .isInstanceOf(ResponseStatusException.class);
        assertThat(job.getClaimExpiresAt()).isEqualTo(initialDeadline);

        var request = new PrintAgentPrintedRequest("shop", "claim-1");
        service.authorizeWrite(12L, request);
        assertThat(job.getClaimExpiresAt()).isAfter(initialDeadline);
        assertThat(job.getClaimToken()).isEqualTo("claim-1");
        assertThat(job.getStatus()).isEqualTo(PrintJobStatus.CLAIMED);

        var expired = LocalDateTime.now().minusSeconds(1);
        job.setClaimExpiresAt(expired);
        assertThatThrownBy(() -> service.authorizeWrite(12L, request))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(job.getClaimExpiresAt()).isEqualTo(expired);

        job.setClaimExpiresAt(initialDeadline);
        when(jobs.isObsoletePreparation(12L)).thenReturn(true);
        assertThatThrownBy(() -> service.authorizeWrite(12L, request))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(job.getClaimExpiresAt()).isEqualTo(initialDeadline);
    }

    @Test
    void invalidAgentKeyCannotReadStatus() {
        var auth = mock(PrintAgentAuthenticationService.class);
        var worker = mock(PrintAgentService.class);
        var controller = new PrintAgentController(auth, worker);
        doThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid key"))
                .when(auth)
                .authenticate("invalid");
        assertThatThrownBy(
                        () ->
                                controller.status(
                                        "invalid",
                                        12L,
                                        new PrintAgentClaimRequest(
                                                1L, "shop", PrinterStation.KITCHEN)))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(worker);
    }
}
