package com.gokulsweets.restaurant.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.customer.notification.CustomerNotificationInbox;
import com.gokulsweets.restaurant.kot.service.KotService;
import com.gokulsweets.restaurant.order.repository.OrderRepository;
import com.gokulsweets.restaurant.printing.dto.PrintAgentPrintedRequest;
import com.gokulsweets.restaurant.printing.dto.PrintStationReport;
import com.gokulsweets.restaurant.printing.dto.PrinterSetupRequest;
import com.gokulsweets.restaurant.printing.enums.PrinterProtocol;
import com.gokulsweets.restaurant.printing.enums.PrinterStation;
import com.gokulsweets.restaurant.printing.repository.PrintJobClaimRepository;
import com.gokulsweets.restaurant.printing.repository.PrintJobRepository;
import com.gokulsweets.restaurant.printing.service.PrintAgentService;
import com.gokulsweets.restaurant.printing.service.PrintStationControlService;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;
import com.gokulsweets.restaurant.staff.PermissionName;
import com.gokulsweets.restaurant.staff.StaffUser;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

@SpringBootTest
@Transactional
class DeliveryOperationsIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired OrderRepository ordersRepository;
    @Autowired KotService kotService;
    @Autowired PrintJobClaimRepository printClaims;
    @Autowired PrintAgentService printAgent;
    @Autowired PrintJobRepository printJobs;
    @Autowired ObjectMapper mapper;

    @Test
    void pauseIsBranchScopedAndAuditedOnceOnRetry() {
        String id = UUID.randomUUID().toString().substring(0, 8);
        long branch = branch("S5-P-" + id);
        long other = branch("S5-O-" + id);
        var fixture = operations(id);
        var service = fixture.service();
        var pause = new DeliveryOperations.Pause(true, "Rider capacity unavailable");
        service.changePause(branch, pause);
        service.changePause(branch, pause);

        verify(fixture.staff(), times(2)).requirePermission(PermissionName.BRANCH_MANAGE);
        assertThat(service.snapshot(branch).checkout()).isEqualTo(pause);
        assertThat(service.snapshot(branch).audit()).hasSize(1);
        assertThat(service.snapshot(other).checkout().paused()).isFalse();
        doThrow(new AccessDeniedException("Other branch"))
                .when(fixture.staff())
                .requireBranchAccess(other);
        assertThatThrownBy(() -> service.changePause(other, pause))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void rollbackStillLetsManagerResumeExistingPause() {
        String id = UUID.randomUUID().toString().substring(0, 8);
        long branch = branch("S5-R-" + id);
        var fixture = operations(id);
        var service = fixture.service();
        service.changePause(branch, new DeliveryOperations.Pause(true, "Riders unavailable"));
        fixture.flags().setDeliveryDispatchPilot(false);
        assertThat(service.snapshot(branch).checkout().paused()).isTrue();
        service.changePause(branch, new DeliveryOperations.Pause(false, "Riders available"));
        assertThat(service.snapshot(branch).checkout().paused()).isFalse();
    }

    @Test
    void riderNoShowAndVerifiedPartnerReturnAllowFreshAssignment() {
        String id = UUID.randomUUID().toString().substring(0, 8);
        long branch = branch("S5-T-" + id);
        long order = readyDelivery(branch, id);
        var fixture = operations(id);
        var service = fixture.service();
        long rider =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES"
                                + " (?,'Rider') RETURNING id",
                        Long.class,
                        branch);
        jdbc.update(
                """
INSERT INTO delivery_pilot_assignments(order_id,rider_id,window_id,state)
SELECT id,?,delivery_window_id,'ASSIGNED' FROM orders WHERE id=?
""",
                rider,
                order);
        var dispatch =
                new DeliveryDispatchPilotService(
                        fixture.flags(),
                        fixture.staff(),
                        jdbc,
                        Clock.systemUTC(),
                        mock(DeliveryTrips.class));
        UUID key = UUID.randomUUID();
        var confirm =
                new DeliveryOperations.BookingCommand(
                        key, "Partner-" + id, "CONFIRMED", "Booking confirmed", null);
        assertThatThrownBy(() -> service.recordBooking(branch, order, confirm))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(
                        () ->
                                dispatch.exception(
                                        branch,
                                        order,
                                        "RIDER_NO_SHOW",
                                        "Old assignment",
                                        false,
                                        rider + 1))
                .isInstanceOf(ResponseStatusException.class);
        dispatch.exception(
                branch, order, "RIDER_NO_SHOW", "No rider collected the parcel", false, rider);
        var confirmed = service.recordBooking(branch, order, confirm);
        var collected =
                service.recordBooking(
                        branch,
                        order,
                        new DeliveryOperations.BookingCommand(
                                key,
                                confirmed.reference(),
                                "COLLECTED",
                                "Courier took custody",
                                confirmed));
        var originalReady =
                jdbc.queryForObject(
                        "SELECT delivery_ready_at FROM orders WHERE id=?",
                        java.time.LocalDateTime.class,
                        order);
        assertThat(originalReady).isNotNull();
        var verifiedReturn =
                new DeliveryOperations.BookingCommand(
                        key,
                        confirmed.reference(),
                        "RETURNED",
                        "Branch received the complete parcel",
                        collected);
        var returned = service.recordBooking(branch, order, verifiedReturn);
        assertThat(service.recordBooking(branch, order, verifiedReturn)).isEqualTo(returned);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT delivery_ready_at FROM orders WHERE id=?",
                                java.time.LocalDateTime.class,
                                order))
                .isEqualTo(originalReady);
        verify(fixture.notifications(), times(1))
                .correction(eq(order), eq(key), anyString(), anyString());
        assertThat(
                        jdbc.queryForObject(
                                "SELECT order_status FROM orders WHERE id=?", String.class, order))
                .isEqualTo("READY_FOR_DELIVERY");
        assertThat(service.snapshot(branch).audit())
                .extracting(DeliveryOperations.Event::action)
                .containsExactly("PARTNER_RETURNED", "PARTNER_COLLECTED", "PARTNER_CONFIRMED");
        assertThat(service.snapshot(branch).bookings()).isEmpty();
        jdbc.update(
                """
UPDATE orders SET delivery_ready_at=(clock_timestamp() AT TIME ZONE 'Asia/Kolkata')-interval '45 minutes'
WHERE id=?
""",
                order);
        assertThat(service.expiredReturns(branch, "", 0).orders())
                .extracting(DeliveryOperations.ExpiredReturn::orderId)
                .containsExactly(order);
        assertThatThrownBy(() -> dispatch.requireAssignment(order))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("fresh preparation");
        service.reprepare(branch, order, "Kitchen will prepare a fresh parcel");
        assertFreshPreparationJob(order, "PARTNER_REPREPARE");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT order_status FROM orders WHERE id=?", String.class, order))
                .isEqualTo("PREPARING");
        jdbc.update("UPDATE orders SET order_status='READY_FOR_DELIVERY' WHERE id=?", order);

        assertThat(
                        service.recordBooking(
                                        branch,
                                        order,
                                        new DeliveryOperations.BookingCommand(
                                                UUID.randomUUID(),
                                                "New-" + id,
                                                "CONFIRMED",
                                                "New booking verified",
                                                null))
                                .state())
                .isEqualTo("CONFIRMED");
    }

    @Test
    void expiredReturnRequiresFreshPreparationBeforePickupCanBeBooked() {
        String id = UUID.randomUUID().toString().substring(0, 8);
        long branch = branch("S5-E-" + id);
        long order = readyDelivery(branch, id);
        long originalTicket =
                jdbc.queryForObject(
                        """
INSERT INTO print_jobs(branch_id,kot_id,job_type,purpose,station,status,queued_at)
SELECT branch_id,id,'KOT','INITIAL_KOT','KITCHEN','QUEUED',CURRENT_TIMESTAMP-interval '1 hour'
FROM kot WHERE order_id=? RETURNING id
""",
                        Long.class,
                        order);
        var service = operations(id).service();
        UUID key = UUID.randomUUID();
        String reference = "Expired-return-" + id;
        var confirmed =
                service.recordBooking(
                        branch,
                        order,
                        new DeliveryOperations.BookingCommand(
                                key, reference, "CONFIRMED", "Partner booked", null));
        var collected =
                service.recordBooking(
                        branch,
                        order,
                        new DeliveryOperations.BookingCommand(
                                key, reference, "COLLECTED", "Verified pickup", confirmed));
        // Keep the response deterministic and simulate time spent with the original courier.
        jdbc.update(
                """
UPDATE orders SET delivery_ready_at=(clock_timestamp() AT TIME ZONE 'Asia/Kolkata')-interval '45 minutes'
WHERE id=?
""",
                order);
        var returned =
                new DeliveryOperations.BookingCommand(
                        key, reference, "RETURNED", "Verified return", collected);
        service.recordBooking(branch, order, returned);
        service.recordBooking(branch, order, returned);
        assertFreshPreparationJob(order, "PARTNER_RETURNED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT status FROM print_jobs WHERE id=?",
                                String.class,
                                originalTicket))
                .isEqualTo("SUPERSEDED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT order_status FROM orders WHERE id=?", String.class, order))
                .isEqualTo("PREPARING");
        var replacement =
                new DeliveryOperations.BookingCommand(
                        UUID.randomUUID(), "Replacement-" + id, "CONFIRMED", "New booking", null);
        assertThatThrownBy(() -> service.recordBooking(branch, order, replacement))
                .isInstanceOf(ResponseStatusException.class);
        var job =
                printClaims
                        .findNextClaimableJobForUpdate(
                                branch, PrinterStation.KITCHEN, LocalDateTime.now())
                        .orElseThrow();
        assertThat(job.getPreparationAuditId())
                .isNotNull()
                .isEqualTo(
                        jdbc.queryForObject(
                                "SELECT delivery_preparation_audit_id FROM orders WHERE id=?",
                                Long.class,
                                order));

        jdbc.update("UPDATE orders SET order_status='READY_FOR_DELIVERY' WHERE id=?", order);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT status FROM print_jobs WHERE id=?",
                                String.class,
                                job.getId()))
                .isEqualTo("SUPERSEDED");
        assertThat(
                        printClaims.findNextClaimableJobForUpdate(
                                branch, PrinterStation.KITCHEN, LocalDateTime.now()))
                .isEmpty();
        assertThat(
                        jdbc.queryForObject(
                                """
SELECT delivery_ready_at > (clock_timestamp() AT TIME ZONE 'Asia/Kolkata')-interval '1 minute'
FROM orders WHERE id=?
""",
                                Boolean.class,
                                order))
                .isTrue();
        assertThat(service.recordBooking(branch, order, replacement).state())
                .isEqualTo("CONFIRMED");
    }

    @Test
    void printerSetupRetiresAnAbandonedRemakeAndStillAcceptsItsLateReceipt() {
        String id = UUID.randomUUID().toString().substring(0, 8);
        long branch = branch("S5-P-" + id);
        long order = readyDelivery(branch, id);
        var fixture = operations(id);
        var station = new PrintStationControlService(jdbc, mapper, fixture.staff());
        var profile =
                new PrinterSetupRequest(
                        branch,
                        PrinterStation.KITCHEN,
                        "shop-test",
                        "KITCHEN_FIXTURE",
                        PrinterProtocol.ESC_POS_USB,
                        "Test queue",
                        9100,
                        9600,
                        80,
                        false);
        station.save(profile);
        long audit =
                jdbc.queryForObject(
                        """
INSERT INTO delivery_operations_audit(branch_id,order_id,actor_id,action,reason)
VALUES (?,?,?,'PARTNER_REPREPARE','Test remake') RETURNING id
""",
                        Long.class,
                        branch,
                        order,
                        fixture.staff().getCurrentStaff().getId());
        jdbc.update(
                "UPDATE orders SET order_status='PREPARING',delivery_preparation_audit_id=? WHERE"
                        + " id=?",
                audit,
                order);
        long ticket =
                jdbc.queryForObject(
                        """
INSERT INTO print_jobs(branch_id,kot_id,job_type,purpose,station,status,
    preparation_audit_id,claimed_by_agent,claim_token,claim_expires_at)
SELECT branch_id,id,'KOT','FRESH_PREPARATION','KITCHEN','CLAIMED',?,'shop-test','receipt',?
FROM kot WHERE order_id=? RETURNING id
""",
                        Long.class,
                        audit,
                        LocalDateTime.now().plusMinutes(5),
                        order);
        jdbc.update("UPDATE orders SET order_status='READY_FOR_DELIVERY' WHERE id=?", order);
        assertThatThrownBy(() -> station.save(profile))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("claimed ticket");

        jdbc.update(
                "UPDATE print_jobs SET claim_expires_at=? WHERE id=?",
                LocalDateTime.now().minusMinutes(5),
                ticket);
        station.report(
                new PrintStationReport(
                        branch,
                        PrinterStation.KITCHEN,
                        "shop-test",
                        Map.of("pendingJobId", ticket),
                        null,
                        null));
        assertThatThrownBy(() -> station.save(profile))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("pending work");
        station.report(
                new PrintStationReport(
                        branch, PrinterStation.KITCHEN, "shop-test", Map.of(), null, null));
        station.save(profile);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT status FROM print_jobs WHERE id=?", String.class, ticket))
                .isEqualTo("SUPERSEDED");

        printAgent.markPrinted(ticket, new PrintAgentPrintedRequest("shop-test", "receipt"));
        printJobs.recordStaffResolution(ticket, "receipt", "shop-test");
        assertThat(
                        printAgent.hasStaffResolution(
                                ticket, new PrintAgentPrintedRequest("shop-test", "receipt")))
                .isTrue();
        assertThat(
                        printAgent.hasStaffResolution(
                                ticket, new PrintAgentPrintedRequest("shop-test", "newer-claim")))
                .isFalse();
        assertThat(
                        printAgent.hasStaffResolution(
                                ticket, new PrintAgentPrintedRequest("other-station", "receipt")))
                .isFalse();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT status FROM print_jobs WHERE id=?", String.class, ticket))
                .isEqualTo("PRINTED");
    }

    @Test
    void expiredReturnSearchFindsOrderBeyondDashboardCaseLimit() {
        String id = UUID.randomUUID().toString().substring(0, 8);
        long branch = branch("S5-L-" + id);
        long other = branch("S5-Y-" + id);
        long order = readyDelivery(branch, id);
        var fixture = operations(id);
        jdbc.update(
                """
UPDATE orders SET delivery_ready_at=(clock_timestamp() AT TIME ZONE 'Asia/Kolkata')-interval '20 minutes',
    updated_at=clock_timestamp() AT TIME ZONE 'Asia/Kolkata'
WHERE id=?
""",
                order);
        jdbc.update(
                """
INSERT INTO delivery_operations_audit(branch_id,order_id,actor_id,action,reason)
VALUES (?,?,?,'PARTNER_RETURNED','Returned to branch')
""",
                branch,
                order,
                fixture.staff().getCurrentStaff().getId());
        jdbc.update(
                """
WITH target AS (SELECT branch_id,delivery_window_id FROM orders WHERE id=?),
many AS (
    INSERT INTO delivery_rider_holds(hold_key,window_id,request_fingerprint,expires_at)
    SELECT ? || n,delivery_window_id,repeat('0',64),now()+interval '10 minutes'
    FROM target CROSS JOIN generate_series(1,100) n RETURNING hold_key,window_id
)
INSERT INTO orders(order_number,branch_id,customer_name,customer_phone,total_amount,order_status,
                   reservation_expires_at,fulfillment_type,delivery_window_id,delivery_hold_key,
                   delivery_address_line,delivery_locality,delivery_postal_code,updated_at)
SELECT hold_key,target.branch_id,'Test customer','9999999999',100,'READY_FOR_DELIVERY',
       localtimestamp,'DELIVERY',window_id,hold_key,'Test address','Hazratganj','226001',
       (clock_timestamp() AT TIME ZONE 'Asia/Kolkata')-interval '2 hours'
FROM many CROSS JOIN target
""",
                order,
                "Older-" + id + "-");
        assertThat(fixture.service().snapshot(branch).cases())
                .hasSize(100)
                .noneMatch(item -> item.orderId() == order);
        assertThat(fixture.service().expiredReturns(branch, "s5-" + id, 0).orders())
                .extracting(DeliveryOperations.ExpiredReturn::orderId)
                .containsExactly(order);
        assertThat(fixture.service().expiredReturns(other, "s5-" + id, 0).orders()).isEmpty();
    }

    private void assertFreshPreparationJob(long order, String action) {
        assertThat(
                        jdbc.queryForList(
                                """
SELECT a.action FROM print_jobs j JOIN delivery_operations_audit a ON a.id=j.preparation_audit_id
JOIN kot k ON k.id=j.kot_id WHERE k.order_id=? AND j.purpose='FRESH_PREPARATION'
""",
                                String.class,
                                order))
                .containsExactly(action);
    }

    @Test
    void rollbackExposesOrderNumberAndAllowsVerifiedReturnOfCollectedBooking() {
        String id = UUID.randomUUID().toString().substring(0, 8);
        long branch = branch("S5-X-" + id);
        long order = readyDelivery(branch, id);
        var fixture = operations(id);
        var service = fixture.service();
        UUID key = UUID.randomUUID();
        String reference = "Courier-" + id;
        var confirmed =
                service.recordBooking(
                        branch,
                        order,
                        new DeliveryOperations.BookingCommand(
                                key, reference, "CONFIRMED", "Partner booked", null));
        var collected =
                service.recordBooking(
                        branch,
                        order,
                        new DeliveryOperations.BookingCommand(
                                key, reference, "COLLECTED", "Verified pickup", confirmed));
        fixture.flags().setDeliveryDispatchPilot(false);

        var duringRollback = service.snapshot(branch);
        assertThat(duringRollback.pilotEnabled()).isFalse();
        assertThat(duringRollback.bookings()).containsExactly(collected);
        assertThat(duringRollback.bookingOrderNumbers()).containsEntry(order, "S5-" + id);
        assertThat(
                        service.recordBooking(
                                        branch,
                                        order,
                                        new DeliveryOperations.BookingCommand(
                                                key,
                                                reference,
                                                "RETURNED",
                                                "Branch verified parcel return",
                                                collected))
                                .state())
                .isEqualTo("RETURNED");
    }

    @Test
    void partnerPickupAndDeliveryKeepCustodyOnTheVerifiedBooking() {
        String id = UUID.randomUUID().toString().substring(0, 8);
        long branch = branch("S5-C-" + id);
        long order = readyDelivery(branch, id);
        var fixture = operations(id);
        var service = fixture.service();
        UUID key = UUID.randomUUID();
        String reference = "Courier-" + id;
        var unconfirmedPickup =
                new DeliveryOperations.BookingCommand(
                        key, reference, "COLLECTED", "Pickup receipt reported", null);
        assertThatThrownBy(() -> service.recordBooking(branch, order, unconfirmedPickup))
                .isInstanceOf(ResponseStatusException.class);
        var confirmed =
                service.recordBooking(
                        branch,
                        order,
                        new DeliveryOperations.BookingCommand(
                                key, reference, "CONFIRMED", "Booking confirmed", null));
        var pickup =
                new DeliveryOperations.BookingCommand(
                        key, reference, "COLLECTED", "Pickup receipt verified", confirmed);
        var dispatch =
                new DeliveryDispatchPilotService(
                        fixture.flags(),
                        fixture.staff(),
                        jdbc,
                        Clock.systemUTC(),
                        mock(DeliveryTrips.class));
        assertThatThrownBy(() -> dispatch.assign(branch, order, 0))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Release the partner booking");
        assertThatThrownBy(() -> dispatch.requireAssignment(order))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("partner fallback record");
        assertThatThrownBy(
                        () ->
                                service.recordBooking(
                                        branch,
                                        order,
                                        new DeliveryOperations.BookingCommand(
                                                key,
                                                reference + "-wrong",
                                                "COLLECTED",
                                                "Pickup reported",
                                                confirmed)))
                .isInstanceOf(ResponseStatusException.class);

        var collected = service.recordBooking(branch, order, pickup);
        assertThat(service.recordBooking(branch, order, pickup)).isEqualTo(collected);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT order_status FROM orders WHERE id=?", String.class, order))
                .isEqualTo("OUT_FOR_DELIVERY");
        assertThatThrownBy(
                        () ->
                                service.recordBooking(
                                        branch,
                                        order,
                                        new DeliveryOperations.BookingCommand(
                                                key,
                                                reference,
                                                "RELEASED",
                                                "Release requested",
                                                collected)))
                .isInstanceOf(ResponseStatusException.class);

        jdbc.update(
                "UPDATE delivery_capacity_windows SET service_date=current_date-1"
                        + " WHERE id=(SELECT delivery_window_id FROM orders WHERE id=?)",
                order);
        assertThat(dispatch.board(branch))
                .extracting(DeliveryDispatchPilotService.BoardRow::orderId)
                .contains(order);
        assertThat(service.snapshot(branch).bookings()).containsExactly(collected);
        var delivery =
                new DeliveryOperations.BookingCommand(
                        key, reference, "DELIVERED", "Delivery receipt verified", collected);
        var delivered = service.recordBooking(branch, order, delivery);
        assertThat(service.recordBooking(branch, order, delivery)).isEqualTo(delivered);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT order_status FROM orders WHERE id=?", String.class, order))
                .isEqualTo("DELIVERED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_custody_events WHERE order_id=?",
                                Long.class,
                                order))
                .isZero();
        assertThat(service.snapshot(branch).audit())
                .extracting(DeliveryOperations.Event::action)
                .containsExactly("PARTNER_DELIVERED", "PARTNER_COLLECTED", "PARTNER_CONFIRMED");
        verify(fixture.completion()).finish(eq(order), eq("S5-" + id), startsWith("STAFF:"));
        verify(fixture.notifications()).orderReady(order);
    }

    @Test
    void overdueBookingStaysActionableAndStaleReleaseCannotOverrideConfirmation() {
        String id = UUID.randomUUID().toString().substring(0, 8);
        long branch = branch("S5-B-" + id);
        var fixture = operations(id);
        var service = fixture.service();
        long order = readyDelivery(branch, id);
        UUID key = UUID.randomUUID();
        var uncertain =
                new DeliveryOperations.BookingCommand(
                        key, null, "UNCERTAIN", "Waiting for partner reply", null);
        var first = service.recordBooking(branch, order, uncertain);
        assertThat(service.recordBooking(branch, order, uncertain)).isEqualTo(first);
        assertThat(service.snapshot(branch).cases())
                .extracting(DeliveryOperations.Case::kind)
                .contains("PARTNER_UNCERTAIN");
        jdbc.update(
                "UPDATE delivery_capacity_windows SET service_date=current_date-1"
                        + " WHERE id=(SELECT delivery_window_id FROM orders WHERE id=?)",
                order);
        var dispatch =
                new DeliveryDispatchPilotService(
                        fixture.flags(),
                        fixture.staff(),
                        jdbc,
                        Clock.systemUTC(),
                        mock(DeliveryTrips.class));
        assertThat(dispatch.board(branch))
                .extracting(DeliveryDispatchPilotService.BoardRow::orderId)
                .containsExactly(order);
        var another =
                new DeliveryOperations.BookingCommand(
                        UUID.randomUUID(), null, "UNCERTAIN", "Second booking", first);
        assertThatThrownBy(() -> service.recordBooking(branch, order, another))
                .isInstanceOf(ResponseStatusException.class);

        var staleRelease =
                new DeliveryOperations.BookingCommand(
                        key, null, "RELEASED", "Earlier release report", first);
        var confirmed =
                new DeliveryOperations.BookingCommand(
                        key,
                        "Partner-" + id,
                        "CONFIRMED",
                        "Partner confirmed the reference",
                        first);
        var booking = service.recordBooking(branch, order, confirmed);
        assertThatThrownBy(() -> service.recordBooking(branch, order, staleRelease))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(dispatch.board(branch))
                .extracting(DeliveryDispatchPilotService.BoardRow::orderId)
                .containsExactly(order);
        assertThat(service.snapshot(branch).bookings()).containsExactly(booking);
        assertThat(service.snapshot(branch).audit()).hasSize(2);
        jdbc.update("UPDATE orders SET order_status='OUT_FOR_DELIVERY' WHERE id=?", order);
        assertThat(service.recordBooking(branch, order, confirmed)).isEqualTo(booking);
        assertThatThrownBy(
                        () ->
                                service.recordBooking(
                                        branch,
                                        order,
                                        new DeliveryOperations.BookingCommand(
                                                key, null, "RELEASED", "Replace courier", booking)))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void releasedBookingKeysCannotBeReusedAfterReplacement() {
        String id = UUID.randomUUID().toString().substring(0, 8);
        long branch = branch("S5-R-" + id);
        long order = readyDelivery(branch, id);
        long otherBranch = branch("S5-X-" + id);
        long otherOrder = readyDelivery(otherBranch, id + "-x");
        var service = operations(id).service();
        UUID firstKey = UUID.randomUUID();
        UUID replacementKey = UUID.randomUUID();
        var first =
                new DeliveryOperations.BookingCommand(
                        firstKey, null, "UNCERTAIN", "Waiting for first partner", null);
        var firstBooking = service.recordBooking(branch, order, first);
        var releaseFirst =
                new DeliveryOperations.BookingCommand(
                        firstKey, null, "RELEASED", "First booking cancelled", firstBooking);
        service.recordBooking(branch, order, releaseFirst);
        var replacement =
                new DeliveryOperations.BookingCommand(
                        replacementKey,
                        "Replacement-" + id,
                        "CONFIRMED",
                        "Replacement confirmed",
                        null);
        var replacementBooking = service.recordBooking(branch, order, replacement);
        var releaseReplacement =
                new DeliveryOperations.BookingCommand(
                        replacementKey,
                        replacementBooking.reference(),
                        "RELEASED",
                        "Replacement cancelled",
                        replacementBooking);
        var released = service.recordBooking(branch, order, releaseReplacement);

        assertThatThrownBy(() -> service.recordBooking(branch, order, first))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> service.recordBooking(otherBranch, otherOrder, first))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        error -> assertThat(error.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(service.recordBooking(branch, order, releaseReplacement)).isEqualTo(released);
        assertThat(service.snapshot(branch).audit()).hasSize(4);
        assertThat(service.snapshot(otherBranch).audit()).isEmpty();
    }

    private long readyDelivery(long branch, String id) {
        long order =
                jdbc.queryForObject(
                        """
WITH zone AS (
    INSERT INTO delivery_zones(branch_id,locality_key,postal_code,opens_at,closes_at,active,rider_paused)
    VALUES (?,'hazratganj','226001','10:00','20:00',true,false) RETURNING id
), slot_window AS (
    INSERT INTO delivery_capacity_windows(zone_id,service_date,starts_at,ends_at,rider_capacity,paused)
    SELECT id,current_date,'11:00','12:00',1,false FROM zone RETURNING id
), hold AS (
    INSERT INTO delivery_rider_holds(hold_key,window_id,request_fingerprint,expires_at)
    SELECT ?,id,repeat('0',64),now()+interval '10 minutes' FROM slot_window RETURNING hold_key,window_id
)
INSERT INTO orders(order_number,branch_id,customer_name,customer_phone,total_amount,order_status,
                   reservation_expires_at,fulfillment_type,delivery_window_id,delivery_hold_key,
                   delivery_address_line,delivery_locality,delivery_postal_code,delivery_ready_at)
SELECT ?,?,'Test customer','9999999999',100,'READY_FOR_DELIVERY',localtimestamp,'DELIVERY',
       hold.window_id,hold.hold_key,'Test address','Hazratganj','226001',
       clock_timestamp() AT TIME ZONE 'Asia/Kolkata' FROM hold RETURNING id
""",
                        Long.class,
                        branch,
                        "s5-" + id,
                        "S5-" + id,
                        branch);
        jdbc.update(
                """
INSERT INTO kot(kot_number,order_id,branch_id,started_by_staff_id,started_by_staff_name,created_at)
VALUES (?,?,?,1,'Kitchen fixture',CURRENT_TIMESTAMP)
""",
                "TEST-KOT-" + id,
                order,
                branch);
        return order;
    }

    private long branch(String code) {
        return jdbc.queryForObject(
                "INSERT INTO branches(code,name) VALUES (?,?) RETURNING id",
                Long.class,
                code,
                code);
    }

    private Fixture operations(String id) {
        long actorId =
                jdbc.queryForObject(
                        """
INSERT INTO staff_users(username,password_hash,full_name,role_id)
SELECT ?,'unused-test-hash','Pilot operator',id FROM roles ORDER BY id LIMIT 1 RETURNING id
""",
                        Long.class,
                        "s5-" + id);
        var actor = new StaffUser();
        actor.setId(actorId);
        var staff = mock(StaffAuthorizationService.class);
        when(staff.getCurrentStaff()).thenReturn(actor);
        var flags = new EnhancementProperties();
        flags.setDeliveryDispatchPilot(true);
        flags.setDeliveryEconomics(true);
        var notifications = mock(CustomerNotificationInbox.class);
        var completion = mock(DeliveryCompletionEffects.class);
        return new Fixture(
                new DeliveryOperations(
                        jdbc,
                        staff,
                        flags,
                        notifications,
                        completion,
                        ordersRepository,
                        kotService),
                staff,
                notifications,
                completion,
                flags);
    }

    private record Fixture(
            DeliveryOperations service,
            StaffAuthorizationService staff,
            CustomerNotificationInbox notifications,
            DeliveryCompletionEffects completion,
            EnhancementProperties flags) {}
}
