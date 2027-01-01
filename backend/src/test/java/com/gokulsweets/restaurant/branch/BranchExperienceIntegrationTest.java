package com.gokulsweets.restaurant.branch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.gokulsweets.restaurant.branch.dto.admin.AdminBranchUpdateRequest;
import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;
import com.gokulsweets.restaurant.staff.StaffUser;
import com.gokulsweets.restaurant.storage.R2StorageService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.UUID;

@SpringBootTest
@Transactional
class BranchExperienceIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired BranchExperienceService experience;
    @Autowired BranchService branches;
    @Autowired AdminBranchService adminBranches;
    @Autowired EnhancementProperties flags;
    @MockitoBean StaffAuthorizationService authorization;
    @MockitoBean R2StorageService storage;

    @Test
    void locationChangeCannotInvalidateUnfinishedDeliveryButOrdinaryEditIsAllowed() {
        String key = UUID.randomUUID().toString();
        Long branch =
                jdbc.queryForObject(
                        "INSERT INTO branches(code,name,latitude,longitude) VALUES (?,"
                                + "'Branch',26.8500007,80.9400003) RETURNING id",
                        Long.class,
                        key);
        var staff = new StaffUser();
        staff.setId(7L);
        when(authorization.getCurrentStaff()).thenReturn(staff);
        // Use real delivery reservation rows rather than mocking the branch guard.
        long order =
                jdbc.queryForObject(
                        """
WITH zone AS (
 INSERT INTO delivery_zones(branch_id,locality_key,postal_code,opens_at,closes_at,active,rider_paused)
 VALUES (?,'hazratganj','226001','10:00','20:00',true,false) RETURNING id
), w AS (
 INSERT INTO delivery_capacity_windows(zone_id,service_date,starts_at,ends_at,rider_capacity,reserved_count,paused)
 SELECT id,CURRENT_DATE+1,'11:00','12:00',1,1,false FROM zone RETURNING id
), h AS (
 INSERT INTO delivery_rider_holds(hold_key,window_id,request_fingerprint,expires_at)
 SELECT ?,id,repeat('0',64),now()+interval '10 minutes' FROM w RETURNING hold_key,window_id
)
INSERT INTO orders(order_number,branch_id,customer_name,customer_phone,total_amount,order_status,
 reservation_expires_at,fulfillment_type,delivery_window_id,delivery_hold_key,
 delivery_address_line,delivery_locality,delivery_postal_code)
 SELECT ?,?,'Test customer','9999999999',100,'READY_FOR_DELIVERY',localtimestamp,
 'DELIVERY',window_id,hold_key,'Test address','Hazratganj','226001' FROM h RETURNING id
""",
                        Long.class,
                        branch,
                        key,
                        key,
                        branch);
        var unchanged =
                new AdminBranchUpdateRequest(
                        "Renamed branch",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        new BigDecimal("26.85000070"),
                        new BigDecimal("80.9400003"),
                        null,
                        null,
                        adminBranches.getBranch(branch).updatedAt(),
                        false);
        var renamed = adminBranches.updateBranch(branch, unchanged);
        assertThat(renamed.name()).isEqualTo("Renamed branch");
        var moved =
                new AdminBranchUpdateRequest(
                        "Renamed branch",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        new BigDecimal("26.851"),
                        new BigDecimal("80.941"),
                        null,
                        null,
                        renamed.updatedAt(),
                        true);
        assertThatThrownBy(() -> adminBranches.updateBranch(branch, moved))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Finish active delivery orders");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT latitude FROM branches WHERE id=?",
                                BigDecimal.class,
                                branch))
                .isEqualByComparingTo("26.8500007");
        jdbc.update("UPDATE orders SET order_status='DELIVERED' WHERE id=?", order);
        assertThat(adminBranches.updateBranch(branch, moved).latitude())
                .isEqualByComparingTo("26.851");
    }

    @Test
    void concurrentBranchEditorsCannotRestoreOldPinWithoutFreshConfirmation() {
        Long branch =
                jdbc.queryForObject(
                        "INSERT INTO branches(code,name,latitude,longitude) VALUES (?,"
                                + "'Branch',26.8500007,80.9400003) RETURNING id",
                        Long.class,
                        UUID.randomUUID().toString());
        var staff = new StaffUser();
        staff.setId(7L);
        when(authorization.getCurrentStaff()).thenReturn(staff);
        var first = adminBranches.getBranch(branch);
        var second = adminBranches.getBranch(branch);
        var moved =
                adminBranches.updateBranch(
                        branch,
                        new AdminBranchUpdateRequest(
                                "Branch",
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                new BigDecimal("26.851"),
                                new BigDecimal("80.941"),
                                null,
                                null,
                                first.updatedAt(),
                                true));
        assertThat(moved.updatedAt()).isNotEqualTo(second.updatedAt());
        // Even a stale explicitly confirmed edit cannot replace the freshly published pin.
        for (boolean confirmed : new boolean[] {false, true}) {
            var stale =
                    new AdminBranchUpdateRequest(
                            "Stale name",
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            second.latitude(),
                            second.longitude(),
                            null,
                            null,
                            second.updatedAt(),
                            confirmed);
            assertThatThrownBy(() -> adminBranches.updateBranch(branch, stale))
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageContaining("Branch settings changed");
        }
        var unconfirmed =
                new AdminBranchUpdateRequest(
                        "Stale name",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        second.latitude(),
                        second.longitude(),
                        null,
                        null,
                        moved.updatedAt(),
                        false);
        assertThatThrownBy(() -> adminBranches.updateBranch(branch, unconfirmed))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("confirm its location");
        var legacy =
                new AdminBranchUpdateRequest(
                        "Stale name",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        second.latitude(),
                        second.longitude(),
                        null,
                        null,
                        null,
                        false);
        assertThatThrownBy(() -> adminBranches.updateBranch(branch, legacy))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("confirm its location");
        var ordinary =
                new AdminBranchUpdateRequest(
                        "New name",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        moved.latitude(),
                        moved.longitude(),
                        null,
                        null,
                        moved.updatedAt(),
                        false);
        var saved = adminBranches.updateBranch(branch, ordinary);
        assertThat(saved.name()).isEqualTo("New name");
        assertThat(saved.latitude()).isEqualByComparingTo("26.851");
        assertThat(saved.longitude()).isEqualByComparingTo("80.941");
    }

    @Test
    void draftIsPrivateUntilPublishAndStaleEditsCannotReplaceIt() {
        var key = UUID.randomUUID().toString().substring(0, 8);
        Long id =
                jdbc.queryForObject(
                        "INSERT INTO branches(code, name) VALUES (?, ?) RETURNING id",
                        Long.class,
                        "EXP-" + key,
                        "Branch " + key);
        var staff = new StaffUser();
        staff.setId(7L);
        when(authorization.getCurrentStaff()).thenReturn(staff);
        when(storage.uploadCampaignMedia(eq(id), any(), eq(true)))
                .thenReturn(
                        new R2StorageService.CampaignMedia(
                                "https://media.example/branch.jpg", "image/jpeg"));
        var draft =
                experience.saveCopy(
                        id, new BranchExperienceService.Copy("Branch interior", "Visit us"), 0);
        var media =
                experience.upload(
                        id,
                        new MockMultipartFile("file", "branch.jpg", "image/jpeg", new byte[] {1}),
                        false,
                        draft.editVersion());
        assertThatThrownBy(
                        () ->
                                experience.saveCopy(
                                        id,
                                        new BranchExperienceService.Copy("Old editor", "Wrong"),
                                        0))
                .isInstanceOf(ResponseStatusException.class);
        boolean wasEnabled = flags.isBranchExperience();
        try {
            flags.setBranchExperience(true);
            assertThat(branches.getBranch(id).coverImageUrl()).isNull();
            assertThat(branches.getBranch(id).pickupAvailable()).isFalse();
            jdbc.update(
                    "INSERT INTO branch_pickup_settings(branch_id,opening_time,closing_time)"
                            + " VALUES(?,'09:00','21:30')",
                    id);
            var live = experience.publish(id, media.editVersion());
            assertThat(live.publishedRevision()).isEqualTo(1);
            assertThat(branches.getBranch(id).coverImageUrl())
                    .isEqualTo("https://media.example/branch.jpg");
            assertThat(
                            branches.getActiveBranches().stream()
                                    .filter(branch -> branch.id().equals(id)))
                    .containsExactly(branches.getBranch(id));
            assertThat(branches.getBranch(id).pickupAvailable()).isTrue();
            assertThat(experience.history(id)).hasSize(1);
            flags.setBranchExperience(false);
            assertThat(branches.getBranch(id).coverImageUrl()).isNull();
            assertThat(branches.getBranch(id).pickupAvailable()).isTrue();
        } finally {
            flags.setBranchExperience(wasEnabled);
        }
    }

    @Test
    void branchScopeIsRequiredForContentMutations() {
        var key = UUID.randomUUID().toString().substring(0, 8);
        Long id =
                jdbc.queryForObject(
                        "INSERT INTO branches(code, name) VALUES (?, ?) RETURNING id",
                        Long.class,
                        "EXP-" + key,
                        "Branch " + key);
        doThrow(new AccessDeniedException("wrong branch"))
                .when(authorization)
                .requireBranchAccess(id);
        assertThatThrownBy(
                        () ->
                                experience.saveCopy(
                                        id,
                                        new BranchExperienceService.Copy("Interior", "Description"),
                                        0))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM branch_experience WHERE branch_id=?",
                                Integer.class,
                                id))
                .isZero();
    }
}
