package com.gokulsweets.restaurant.customer.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

import com.gokulsweets.restaurant.customer.identity.VerifiedOrderOwnership.Subject;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;
import com.gokulsweets.restaurant.staff.StaffUser;
import com.gokulsweets.restaurant.staff.notification.StaffOrderAlerts;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@SpringBootTest
@Transactional
class CustomerSupportIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired CustomerSupportService service;
    @Autowired PlatformTransactionManager transactions;
    @MockitoSpyBean StaffOrderAlerts alerts;
    @MockitoBean StaffAuthorizationService authorization;

    @Test
    void ownedOrderRetriesRecoverOneCaseAndHideInternalNotesAndOtherAccounts() {
        // CI disables the transport's environment gates. Keep the real inbox and recipient SQL.
        doReturn(true).when(alerts).enabled();
        doReturn("DEV").when(alerts).scope();
        Subject owner = subject("+919989100101");
        Subject other = subject("+919989100102");
        String number =
                "SUP-"
                        + UUID.randomUUID()
                                .toString()
                                .substring(0, 8)
                                .toUpperCase(java.util.Locale.ROOT);
        Long branch =
                jdbc.queryForObject(
                        "INSERT INTO branches(code,name) VALUES (?,'Support branch') RETURNING id",
                        Long.class,
                        number);
        Long slot =
                jdbc.queryForObject(
                        """
INSERT INTO pickup_slots(branch_id,slot_date,start_time,end_time,capacity)
VALUES (?,DATE '2026-10-10','18:00','18:30',10) RETURNING id
""",
                        Long.class,
                        branch);
        Long order =
                jdbc.queryForObject(
                        """
INSERT INTO orders(order_number,branch_id,pickup_slot_id,customer_name,customer_phone,
    customer_phone_normalized,pickup_type,order_status,reservation_expires_at,subtotal,total_amount)
VALUES (?,?,?,'Customer','9989100101','9989100101','NORMAL','CONFIRMED',
        TIMESTAMP '2026-10-10 17:45:00',100,100) RETURNING id
""",
                        Long.class,
                        number,
                        branch,
                        slot);
        jdbc.update(
                "INSERT INTO verified_order_ownership(order_id,environment,verified_subject_id)"
                        + " VALUES (?,'DEV',?)",
                order,
                owner.id());

        var request =
                new CustomerSupportService.Create(
                        UUID.randomUUID(), number, "ITEMS", "A box was missing.");
        var secondTab =
                new CustomerSupportService.Create(
                        UUID.randomUUID(), number, "ITEMS", "Same missing box.");
        UUID reference = service.create(owner, request);
        assertThat(service.create(owner, request)).isEqualTo(reference);
        assertThat(service.create(owner, secondTab)).isEqualTo(reference);
        assertThat(service.customerCases(owner, 0)).hasSize(1);
        var caseSnapshot = (java.util.Map<?, ?>) service.customerCase(owner, reference).get("case");
        assertThat(caseSnapshot.get("creationRequestKey")).isEqualTo(request.requestKey());
        assertThat(service.customerCases(other, 0)).isEmpty();
        assertThatThrownBy(() -> service.create(other, request))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("404");
        assertThatThrownBy(() -> service.customerCase(other, reference))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("404");

        long staffId =
                jdbc.queryForObject(
                        """
INSERT INTO staff_users(username,password_hash,full_name,role_id)
SELECT ?, 'fixture-only','Support test',id FROM roles WHERE name='OWNER_ADMIN' RETURNING id
""",
                        Long.class,
                        number);
        var staff = new StaffUser();
        staff.setId(staffId);
        when(authorization.getCurrentStaff()).thenReturn(staff);
        doThrow(new AccessDeniedException("Outside assigned branch"))
                .when(authorization)
                .requireBranchAccess(branch);
        assertThatThrownBy(() -> service.staffCase("DEV", reference))
                .isInstanceOf(AccessDeniedException.class);
        org.mockito.Mockito.doNothing().when(authorization).requireBranchAccess(branch);

        service.staffChange(
                "DEV", reference, new CustomerSupportService.Change(0, "ASSIGN", null, null));
        service.staffChange(
                "DEV",
                reference,
                new CustomerSupportService.Change(1, "NOTE", "Private inventory note", null));
        service.staffChange(
                "DEV",
                reference,
                new CustomerSupportService.Change(2, "REPLY", "We are checking that box.", null));
        String publicHistory = service.customerCase(owner, reference).get("history").toString();
        assertThat(publicHistory)
                .contains("We are checking that box.")
                .doesNotContain("Private inventory note", "staffId");
        assertThat(service.staffCase("DEV", reference).get("history").toString())
                .contains("Private inventory note");
        var notice =
                jdbc.queryForMap(
                        """
SELECT title,message,target_type FROM customer_notification_events
WHERE environment='DEV' AND subject_id=? AND target_id=?
""",
                        owner.id(),
                        reference.toString());
        assertThat(notice).containsEntry("target_type", "SUPPORT");
        assertThat(notice.toString()).doesNotContain("missing", "inventory", "that box");
        service.staffChange(
                "DEV",
                reference,
                new CustomerSupportService.Change(3, "RESOLVE", "Resolved with the branch.", null));
        assertThat(service.create(owner, secondTab)).isEqualTo(reference);
        UUID newer =
                service.create(
                        owner,
                        new CustomerSupportService.Create(
                                UUID.randomUUID(), number, "ITEMS", "Another missing item."));
        var reopen = new CustomerSupportService.Change(4, "REOPEN", "Please check again.", null);
        var nested = new TransactionTemplate(transactions);
        nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
        assertThatThrownBy(
                        () ->
                                nested.executeWithoutResult(
                                        status -> service.customerChange(owner, reference, reopen)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409", "already has an open case");
        assertThatThrownBy(
                        () ->
                                nested.executeWithoutResult(
                                        status -> service.staffChange("DEV", reference, reopen)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409", "already has an open case");
        assertThat(service.customerCase(owner, reference).get("case").toString())
                .contains("RESOLVED");
        service.staffChange(
                "DEV", newer, new CustomerSupportService.Change(0, "ASSIGN", null, null));
        service.staffChange(
                "DEV", newer, new CustomerSupportService.Change(1, "RESOLVE", "Handled.", null));
        service.customerChange(
                owner,
                reference,
                new CustomerSupportService.Change(4, "REOPEN", "Please check again.", null));
        assertThat(service.customerCase(owner, reference).get("case").toString())
                .contains("REOPENED");
        assertThatThrownBy(
                        () ->
                                service.customerChange(
                                        owner,
                                        reference,
                                        new CustomerSupportService.Change(
                                                4, "REOPEN", "Please check again.", null)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409");
        service.customerChange(
                owner,
                reference,
                new CustomerSupportService.Change(5, "REPLY", "A private follow-up.", null));
        var alertIds =
                jdbc.queryForList(
                        """
SELECT id FROM staff_order_alerts WHERE support_case_id=? AND target_staff_id=?
AND kind='SUPPORT_CUSTOMER_UPDATE' ORDER BY id
""",
                        Long.class,
                        reference,
                        staffId);
        assertThat(alertIds).hasSize(2);
        assertThat(alerts.eligible(alertIds.getFirst(), staffId)).isTrue();
        long otherStaff =
                jdbc.queryForObject(
                        """
INSERT INTO staff_users(username,password_hash,full_name,role_id)
SELECT ?, 'fixture-only','Another staff member',id FROM roles WHERE name='OWNER_ADMIN' RETURNING id
""",
                        Long.class,
                        number + "-other");
        assertThat(alerts.eligible(alertIds.getFirst(), otherStaff)).isFalse();
        var inbox = alerts.page(staffId, null, false, reference.toString());
        assertThat(inbox.messages())
                .hasSize(2)
                .allSatisfy(
                        item -> {
                            assertThat(item.event().targetUrl())
                                    .isEqualTo(
                                            "/admin/support?case="
                                                    + reference
                                                    + "&branch="
                                                    + branch);
                            assertThat(item.event().message())
                                    .doesNotContain("A private follow-up.", "Please check again.");
                        });
    }

    private Subject subject(String phone) {
        var id = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO verified_customer_subjects(id,environment,verified_phone) VALUES"
                        + " (?,'DEV',?)",
                id,
                phone);
        return new Subject("DEV", id);
    }
}
