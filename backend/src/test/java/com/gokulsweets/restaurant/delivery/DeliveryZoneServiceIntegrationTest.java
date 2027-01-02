package com.gokulsweets.restaurant.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gokulsweets.restaurant.branch.BranchRepository;
import com.gokulsweets.restaurant.config.EnhancementProperties;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

@SpringBootTest
@Transactional
class DeliveryZoneServiceIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired BranchRepository branches;
    @Autowired jakarta.validation.Validator validator;

    @Test
    void exactAreaRequiresActiveBranchRiderAndEligibleProductAndNeverPromisesCheckout() {
        var flags = new EnhancementProperties();
        var service = new DeliveryZoneService(flags, jdbc, branches);
        var unique = UUID.randomUUID().toString().substring(0, 8);
        Long branch =
                jdbc.queryForObject(
                        "INSERT INTO branches (code, name) VALUES (?, ?) RETURNING id",
                        Long.class,
                        "DEL-" + unique,
                        "Delivery Test " + unique);
        Long category =
                jdbc.queryForObject(
                        "INSERT INTO categories (code, name) VALUES (?, ?) RETURNING id",
                        Long.class,
                        "CATEGORY_DEL_" + unique,
                        "Test " + unique);
        Long product =
                jdbc.queryForObject(
                        "INSERT INTO products (code, category_id, name, base_price) VALUES (?, ?,"
                                + " ?, 100) RETURNING id",
                        Long.class,
                        "PRODUCT_DEL_" + unique,
                        category,
                        "Test product " + unique);
        jdbc.update(
                "INSERT INTO branch_products (branch_id, product_id) VALUES (?, ?)",
                branch,
                product);
        var request =
                new DeliveryZoneService.Configuration(
                        " Hazratganj ",
                        "226001",
                        LocalTime.of(10, 0),
                        LocalTime.of(20, 0),
                        true,
                        false,
                        List.of(product));

        assertThatThrownBy(() -> service.configure(branch, request))
                .isInstanceOf(IllegalStateException.class);
        enable(flags);
        var saved = service.configure(branch, request);
        assertThat(saved.locality()).isEqualTo("hazratganj");
        assertThat(service.list(branch))
                .singleElement()
                .extracting(DeliveryZoneService.Zone::id)
                .isEqualTo(saved.id());
        assertThat(service.coverage(" HAZRATGANJ ", "226001").configuredAreas()).hasSize(1);
        assertThat(service.coverage("HAZRATGANJ", "226001").orderable()).isFalse();
        assertThat(service.coverage("other", "226001").configuredAreas()).isEmpty();
        assertThat(service.coverage("hazratganj", "226002").configuredAreas()).isEmpty();

        var paused =
                service.configure(
                        branch,
                        new DeliveryZoneService.Configuration(
                                "hazratganj",
                                "226001",
                                LocalTime.of(10, 0),
                                LocalTime.of(20, 0),
                                true,
                                true,
                                List.of(product),
                                saved.revision()));
        assertThat(service.coverage("hazratganj", "226001").configuredAreas()).isEmpty();
        assertThatThrownBy(() -> service.edit(branch, saved.id(), request))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("settings changed");
        assertThat(service.list(branch)).containsExactly(paused);
        service.edit(
                branch,
                saved.id(),
                new DeliveryZoneService.Configuration(
                        "hazratganj",
                        "226001",
                        LocalTime.of(10, 0),
                        LocalTime.of(20, 0),
                        true,
                        false,
                        List.of(product),
                        paused.revision()));
        jdbc.update("UPDATE branch_products SET available = false WHERE branch_id = ?", branch);
        assertThat(service.coverage("hazratganj", "226001").configuredAreas()).isEmpty();
        jdbc.update("UPDATE branch_products SET available = true WHERE branch_id = ?", branch);
        jdbc.update("UPDATE branches SET active = false WHERE id = ?", branch);
        assertThat(service.coverage("hazratganj", "226001").configuredAreas()).isEmpty();
    }

    @Test
    void savesAllEligibleProductsForALargeBranchMenu() {
        var flags = new EnhancementProperties();
        enable(flags);
        var service = new DeliveryZoneService(flags, jdbc, branches);
        String key = UUID.randomUUID().toString().substring(0, 8);
        long branch =
                jdbc.queryForObject(
                        "INSERT INTO branches (code,name) VALUES (?, 'Bulk test') RETURNING id",
                        Long.class,
                        "BULK-" + key);
        long category =
                jdbc.queryForObject(
                        "INSERT INTO categories(code,name) VALUES (?, 'Bulk dishes') RETURNING id",
                        Long.class,
                        "BULK-" + key);
        var products =
                jdbc.queryForList(
                        """
INSERT INTO products(code,category_id,name,base_price)
SELECT ? || n, ?, 'Dish ' || n, 100 FROM generate_series(1,125) n RETURNING id
""",
                        Long.class,
                        key + "-",
                        category);
        jdbc.batchUpdate(
                "INSERT INTO branch_products(branch_id,product_id) VALUES (?,?)",
                products,
                125,
                (statement, product) -> {
                    statement.setLong(1, branch);
                    statement.setLong(2, product);
                });
        var request =
                new DeliveryZoneService.Configuration(
                        "Bulk Area",
                        "274406",
                        LocalTime.of(10, 0),
                        LocalTime.of(20, 0),
                        true,
                        false,
                        products);
        assertThat(validator.validate(request)).isEmpty();
        var saved = service.create(branch, request);
        assertThat(service.list(branch).getFirst().productIds())
                .containsExactlyInAnyOrderElementsOf(products);
        assertThat(saved.productIds()).hasSize(125);
        assertThat(service.eligibleProducts(branch)).hasSize(125);
    }

    @Test
    void rejectsInvertedHoursAndProductsNotAvailableAtBranch() {
        var flags = new EnhancementProperties();
        enable(flags);
        var service = new DeliveryZoneService(flags, jdbc, branches);
        Long branch =
                jdbc.queryForObject(
                        "INSERT INTO branches (code, name) VALUES (?, 'Zone test') RETURNING id",
                        Long.class,
                        "ZONE-" + UUID.randomUUID().toString().substring(0, 8));
        assertThatThrownBy(
                        () ->
                                service.configure(
                                        branch,
                                        new DeliveryZoneService.Configuration(
                                                "Area",
                                                "226001",
                                                LocalTime.NOON,
                                                LocalTime.NOON,
                                                true,
                                                false,
                                                List.of())))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                service.configure(
                                        branch,
                                        new DeliveryZoneService.Configuration(
                                                "Area",
                                                "226001",
                                                LocalTime.of(10, 0),
                                                LocalTime.of(18, 0),
                                                true,
                                                false,
                                                List.of(123456789L))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void archivesDuplicateWithoutDeletingHistoryAndRejectsStaleReactivationOrReservations() {
        var flags = new EnhancementProperties();
        enable(flags);
        var service = new DeliveryZoneService(flags, jdbc, branches);
        long branch =
                jdbc.queryForObject(
                        "INSERT INTO branches (code,name) VALUES (?, 'Archive test') RETURNING id",
                        Long.class,
                        "ARCH-" + UUID.randomUUID().toString().substring(0, 8));
        var request =
                new DeliveryZoneService.Configuration(
                        "Duplicate",
                        "274406",
                        LocalTime.of(10, 0),
                        LocalTime.of(20, 0),
                        true,
                        false,
                        List.of());
        var zone = service.configure(branch, request);
        long window =
                jdbc.queryForObject(
                        """
INSERT INTO delivery_capacity_windows(zone_id,service_date,starts_at,ends_at,rider_capacity,reserved_count,paused)
VALUES (?, (CURRENT_TIMESTAMP AT TIME ZONE 'Asia/Kolkata')::date+1,'10:00','11:00',1,1,false)
RETURNING id
""",
                        Long.class,
                        zone.id());
        assertThatThrownBy(() -> service.archive(branch, zone.id(), zone.revision()))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("upcoming reservations");
        assertThat(service.list(branch)).hasSize(1);
        jdbc.update("UPDATE delivery_capacity_windows SET reserved_count=0 WHERE id=?", window);
        assertThatThrownBy(() -> service.archive(branch + 1, zone.id(), zone.revision()))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("Zone not found");
        var current =
                service.edit(
                        branch,
                        zone.id(),
                        new DeliveryZoneService.Configuration(
                                "Duplicate",
                                "274406",
                                LocalTime.of(10, 0),
                                LocalTime.of(19, 0),
                                true,
                                false,
                                List.of(),
                                zone.revision()));
        assertThatThrownBy(() -> service.archive(branch, zone.id(), zone.revision()))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("changed");
        assertThat(service.list(branch)).containsExactly(current);
        service.archive(branch, zone.id(), current.revision());
        assertThat(service.list(branch)).isEmpty();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT paused FROM delivery_capacity_windows WHERE id=?",
                                Boolean.class,
                                window))
                .isTrue();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT active FROM delivery_zones WHERE id=?",
                                Boolean.class,
                                zone.id()))
                .isFalse();
        assertThatThrownBy(() -> service.configure(branch, request))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("removed");
        var replacement = service.create(branch, request);
        assertThat(replacement.id()).isNotEqualTo(zone.id());
        assertThat(service.list(branch)).containsExactly(replacement);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM delivery_capacity_windows WHERE zone_id=?",
                                Long.class,
                                replacement.id()))
                .isZero();
        assertThatThrownBy(() -> service.create(branch, request))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("already exists");
        assertThatThrownBy(() -> service.edit(branch, zone.id(), request))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("removed");
        assertThatThrownBy(() -> service.configure(branch, request))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("removed");
        var edited =
                service.edit(
                        branch,
                        replacement.id(),
                        new DeliveryZoneService.Configuration(
                                "Duplicate",
                                "274406",
                                LocalTime.of(10, 0),
                                LocalTime.of(20, 0),
                                true,
                                false,
                                List.of(),
                                replacement.revision()));
        assertThat(edited.revision()).isEqualTo(replacement.revision() + 1);
        assertThat(service.list(branch)).containsExactly(edited);
    }

    private static void enable(EnhancementProperties flags) {
        flags.setDeliveryZones(true);
        flags.setDeliveryLocalityCheck(true);
        flags.setCustomerConsentControls(true);
        flags.setCustomerOtpIdentity(true);
    }
}
