package com.gokulsweets.restaurant.order.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.gokulsweets.restaurant.security.StaffDeviceSessions;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.UUID;

@SpringBootTest
@Transactional
class StaffDeviceOperationalQueueIntegrationTest {
    @Autowired JdbcTemplate jdbc;

    @Test
    void listsPaidBranchWorkOutsideTheAcceptancePilot() {
        long branch = branch();
        long other = branch();
        var ready = order(branch, "READY_FOR_PICKUP", true);
        var preparing = order(branch, "PREPARING", true);
        var unpaid = order(branch, "PREPARING", false);
        var otherBranch = order(other, "READY_FOR_PICKUP", true);

        var devices = mock(StaffDeviceSessions.class);
        when(devices.verify("fixture"))
                .thenReturn(
                        new StaffDeviceSessions.Device(
                                UUID.randomUUID(), 1, branch, OffsetDateTime.now().plusHours(1)));
        var service = new OrderAcceptance(jdbc, null, null, devices, null, null, null);

        assertThat(service.deviceQueue("fixture", 0, "", null, "ready").orders())
                .extracting(OrderAcceptance.Decision::orderNumber)
                .containsExactly(ready);
        assertThat(service.deviceQueue("fixture", 0, "", null, "preparing").orders())
                .extracting(OrderAcceptance.Decision::orderNumber)
                .containsExactly(preparing);
        assertThat(service.deviceQueue("fixture", 0, ready, null, "all").orders())
                .extracting(OrderAcceptance.Decision::state)
                .containsExactly("READY_FOR_PICKUP");
        assertThat(service.deviceQueue("fixture", 0, "", null, "pending").orders()).isEmpty();
        assertThat(service.deviceOrder("fixture", ready).paid()).isTrue();
        assertThatThrownBy(() -> service.deviceOrder("fixture", unpaid))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> service.deviceOrder("fixture", otherBranch))
                .isInstanceOf(ResponseStatusException.class);
    }

    private long branch() {
        return jdbc.queryForObject(
                "INSERT INTO branches(code,name) VALUES (?,'Queue branch') RETURNING id",
                Long.class,
                "QUEUE-" + UUID.randomUUID().toString().substring(0, 8));
    }

    private String order(long branch, String status, boolean paid) {
        long slot =
                jdbc.queryForObject(
                        """
INSERT INTO pickup_slots(branch_id,slot_date,start_time,end_time,capacity)
VALUES (?,CURRENT_DATE+((SELECT count(*) FROM pickup_slots WHERE branch_id=?)::int), '10:00','10:30',4)
RETURNING id
""",
                        Long.class,
                        branch,
                        branch);
        String number = "GS-Q-" + UUID.randomUUID().toString().substring(0, 16);
        long id =
                jdbc.queryForObject(
                        """
INSERT INTO orders(order_number,branch_id,pickup_slot_id,customer_name,customer_phone,pickup_type,order_status,reservation_expires_at)
VALUES (?,?,?,'Queue customer','9999999999','NORMAL',?,now()) RETURNING id
""",
                        Long.class,
                        number,
                        branch,
                        slot,
                        status);
        if (paid)
            jdbc.update(
                    """
INSERT INTO payments(order_id,provider,amount,payment_status) VALUES (?,'PHONEPE',100,'PAID')
""",
                    id);
        return number;
    }
}
