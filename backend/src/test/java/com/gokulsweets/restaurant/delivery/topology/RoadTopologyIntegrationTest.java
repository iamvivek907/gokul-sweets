package com.gokulsweets.restaurant.delivery.topology;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.delivery.DeliveryEconomicsService;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;
import com.gokulsweets.restaurant.staff.Role;
import com.gokulsweets.restaurant.staff.StaffUser;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@SpringBootTest(
        properties = {
            "gokul.delivery.topology.enabled=true",
            "gokul.delivery.topology.worker-enabled=false",
            "gokul.delivery.topology.valhalla-url=http://localhost",
            "gokul.delivery.topology.dataset=fixture",
            "gokul.delivery.topology.profile-verified=true",
            "gokul.features.delivery-economics=true",
            "delivery.economics.version=fixture",
            "delivery.economics.cost-valid-until=2099-12-31",
            "delivery.economics.food-cost-rate=0",
            "delivery.economics.packaging-cost=0",
            "delivery.economics.labour-cost=0",
            "delivery.economics.waste-cost=0",
            "delivery.economics.payment-cost-rate=0",
            "delivery.economics.journey-cost=0",
            "delivery.economics.remedy-cost=0",
            "delivery.economics.fee-floor=0",
            "delivery.economics.fee-cap=40",
            "delivery.economics.minimum-contribution=0"
        })
@Transactional
class RoadTopologyIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired ZoneGenerationService generation;
    @Autowired RoadTopologySettings settings;
    @Autowired ZoneLookupService liveLookup;
    @Autowired DeliveryEconomicsService liveEconomics;

    private void rollout(long branch, boolean pilot, int mins, String actor) {
        var status = generation.status(branch);
        generation.rollout(
                branch,
                pilot,
                mins,
                actor,
                ((Number) status.get("pricing_revision")).longValue(),
                (UUID) status.get("published_id"),
                null);
    }

    @Test
    void disconnectedCoreIsNotAcceptedAsVerifiedCoverage() {
        long branch = branch("Incorrect routing origin", 26, 84);
        var job = claim(branch);
        assertThatThrownBy(() -> generation.finish(job, contours(27, 85), List.of()))
                .hasMessageContaining("core does not cover the branch origin");
        assertThat(generation.status(branch).get("published_id")).isNull();
    }

    @Test
    void generatorAcceptsBranchEntranceNearCoreWithoutArtificiallyEnlargingCoverage() {
        long branch = branch("Branch entrance", 26, 84);
        var job = claim(branch);
        generation.finish(
                job,
                Map.of(
                        1, square(26, 84.0505, 0.05),
                        2, square(26, 84, 0.075),
                        3, square(26, 84, 0.10)),
                List.of());
        UUID draft = (UUID) generation.status(branch).get("draft_id");
        assertThat(draft).isNotNull();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT ST_Covers(geom,ST_SetSRID(ST_MakePoint(84,26),4326))"
                                        + " FROM branch_zones WHERE version_id=? AND tier=1",
                                Boolean.class,
                                draft))
                .isFalse();
    }

    @Test
    void liveStrictTierCannotSaveAnIncompatibleFeeAndStaleRolloutCannotOverwrite() {
        long branch = branch("Strict pricing guard", 26, 84);
        UUID version = publish(branch, 26, 84);
        long revision = pricingRevision(branch);
        assertThatThrownBy(
                        () ->
                                generation.tier(
                                        branch,
                                        1,
                                        new ZoneGenerationService.Tier(
                                                true,
                                                new BigDecimal("40.01"),
                                                BigDecimal.ZERO,
                                                currentTierBaseline(branch, 1)),
                                        "owner",
                                        true))
                .hasMessageContaining("strict pricing limits");
        assertThat(currentTierBaseline(branch, 1).fee()).isEqualByComparingTo(BigDecimal.ZERO);
        rollout(branch, false, 30, "owner");
        assertThatThrownBy(
                        () ->
                                generation.rollout(
                                        branch, true, 20, "owner", revision, version, null))
                .hasMessageContaining("Checkout settings changed");
        assertThat(generation.status(branch)).containsEntry("mode", "SHADOW");
    }

    @Test
    void reviewedRoadCoverageCanUseAnExistingOperatingZoneWithoutAnotherPolygon() {
        long branch = branch("Road operating zone", 26, 84);
        UUID version = publish(branch, 26, 84);
        long zone =
                jdbc.queryForObject(
                        """
INSERT INTO delivery_zones(branch_id,locality_key,postal_code,opens_at,closes_at,active)
VALUES (?,'test','274406','09:00','21:00',true) RETURNING id
""",
                        Long.class,
                        branch);
        generation.rollout(branch, true, 30, "owner", pricingRevision(branch), version, zone);
        var lookup = liveLookup;
        assertThat(lookup.operatingZone(branch)).isEqualTo(zone);
        assertThat(lookup.coversPublished(branch, 26, 84)).isTrue();
        assertThat(lookup.coversPublished(branch, 27, 85)).isFalse();
        rollout(branch, false, 30, "owner");
        assertThat(lookup.operatingZone(branch)).isNull();
        assertThat(generation.status(branch).get("operating_zone_id")).isEqualTo(zone);
        rollout(branch, true, 30, "owner");
        assertThat(lookup.operatingZone(branch)).isEqualTo(zone);
        generation.rollout(branch, true, 30, "owner", pricingRevision(branch), version, 0L);
        assertThat(lookup.operatingZone(branch)).isNull();
        long otherBranch = branch("Other operating zone", 27, 85);
        assertThatThrownBy(
                        () ->
                                generation.rollout(
                                        otherBranch,
                                        false,
                                        30,
                                        "owner",
                                        pricingRevision(otherBranch),
                                        null,
                                        zone))
                .hasMessageContaining("Choose an active operating zone for this branch");
    }

    private ZoneGenerationService.TierBaseline tierBaseline(
            long branch, boolean enabled, BigDecimal fee, BigDecimal minimum, String mode) {
        var status = generation.status(branch);
        return new ZoneGenerationService.TierBaseline(
                enabled,
                fee,
                minimum,
                mode,
                (UUID) status.get("published_id"),
                ((Number) status.get("pricing_revision")).longValue());
    }

    private ZoneGenerationService.TierBaseline currentTierBaseline(long branch, int tier) {
        return jdbc.queryForObject(
                """
SELECT coalesce(t.enabled,true),coalesce(t.fee,0),coalesce(t.min_order,0),
       coalesce(p.pricing_mode,'STRICT_COST'),j.published_id,coalesce(p.pricing_revision,0)
FROM branches b LEFT JOIN branch_zone_policy p ON p.branch_id=b.id
LEFT JOIN branch_zone_jobs j ON j.branch_id=b.id
LEFT JOIN branch_zone_tiers t ON t.branch_id=b.id AND t.tier=?
WHERE b.id=?
""",
                (rs, n) ->
                        new ZoneGenerationService.TierBaseline(
                                rs.getBoolean(1),
                                rs.getBigDecimal(2),
                                rs.getBigDecimal(3),
                                rs.getString(4),
                                rs.getObject(5, UUID.class),
                                rs.getLong(6)),
                tier,
                branch);
    }

    private long pricingRevision(long branch) {
        return ((Number) generation.status(branch).get("pricing_revision")).longValue();
    }

    @Test
    void pairsNineKilometreBranchesAndRetainsAllThreeCandidatesInTriangle() {
        long a = branch("Tamkuhi Road", 26.0, 84.0);
        long b = branch("Tamkuhi Raj", 26.0, 84.09);
        long c = branch("Triangle", 26.07, 84.045);
        long remote = branch("Remote", 27, 84);
        publish(a, 26, 84);
        publish(b, 26, 84.09);
        var lookup = lookup(550);
        assertThat(lookup.check(26.01, 84.045, null, null, List.of()).candidates())
                .extracting(ZoneLookupService.Offer::branchId)
                .containsExactly(a, b);
        assertThat(paired(a, b)).isTrue();

        publish(c, 26.07, 84.045);
        publish(remote, 27, 84);
        var result = lookup.check(26.028, 84.045, null, null, List.of());
        assertThat(result.candidates())
                .extracting(ZoneLookupService.Offer::branchId)
                .containsExactlyInAnyOrder(a, b, c);
        assertThat(result.candidates()).allMatch(ZoneLookupService.Offer::shared);
        assertThat(paired(a, c)).isTrue();
        assertThat(paired(b, c)).isTrue();
        assertThat(paired(a, remote)).isFalse();
        assertThat(lookup.check(26.0, 83.95, null, a, List.of()).candidates()).hasSize(1);
        assertThat(lookup.check(26.028, 84.045, 8, null, List.of()).status())
                .isEqualTo("TRANSIT_LIMIT");
        assertThat(lookup.check(26.7, 83.8, null, null, List.of()).status())
                .isEqualTo("OUTSIDE_DELIVERY_ZONE");
    }

    @Test
    void pairsAnExtendedChainWithoutLinkingItsDistantEnds() {
        long a = branch("West", 26.0, 84.0);
        long b = branch("Centre", 26.0, 84.09);
        long c = branch("East", 26.0, 84.18);
        publish(a, 26, 84);
        publish(b, 26, 84.09);
        publish(c, 26, 84.18);
        assertThat(paired(a, b)).isTrue();
        assertThat(paired(b, c)).isTrue();
        assertThat(paired(a, c)).isFalse();
    }

    @Test
    void scheduledRenewalKeepsApprovedVersionForUnchangedContoursAndStagesChanges() {
        long branch = branch("Renewal", 26, 84);
        UUID approved = publish(branch, 26, 84);
        jdbc.update(
                """
UPDATE branch_zone_versions SET created_at=now()-interval '1 hour',
    expires_at=now()+interval '30 minutes' WHERE id=?
""",
                approved);
        generation.observe();
        assertThat(generation.status(branch).get("state")).isEqualTo("QUEUED");
        var renewal = generation.claim();
        assertThat(renewal).isNotNull();
        assertThat(renewal.branch()).isEqualTo(branch);
        generation.finish(renewal, contours(26, 84), List.of());
        assertThat(generation.status(branch))
                .containsEntry("draft_id", approved)
                .containsEntry("published_id", approved);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT expires_at>now()+interval '1 hour' FROM"
                                        + " branch_zone_versions WHERE id=?",
                                Boolean.class,
                                approved))
                .isTrue();
        assertThat(lookup(450).check(26., 84., null, branch, List.of()).status())
                .isEqualTo("COVERED");

        var changed = new HashMap<>(contours(26, 84));
        changed.put(1, square(26, 84, 0.04));
        generation.finish(claim(branch), changed, List.of());
        var status = generation.status(branch);
        assertThat(status).containsEntry("published_id", approved);
        assertThat(status.get("draft_id")).isNotEqualTo(approved);
    }

    @Test
    void crossingContoursProduceDisjointTiersWithoutAddingUnreportedCoverage() {
        long branch = branch("Crossing contours", 26, 84);
        var contours =
                Map.of(
                        1, square(26, 84, 0.05),
                        2, square(26, 84.07, 0.07),
                        3, square(26.05, 84.035, 0.09));
        generation.finish(claim(branch), contours, List.of());
        UUID draft = (UUID) generation.status(branch).get("draft_id");

        assertThat(
                        jdbc.queryForObject(
                                """
SELECT count(*) FROM branch_zones WHERE version_id=? AND source='AUTO_ISOCHRONE'
""",
                                Integer.class,
                                draft))
                .isEqualTo(3);
        assertThat(
                        jdbc.queryForObject(
                                """
SELECT bool_and(ST_Area(ST_Intersection(a.geom,b.geom))=0)
FROM branch_zones a JOIN branch_zones b ON a.version_id=b.version_id AND a.tier<b.tier
WHERE a.version_id=?
""",
                                Boolean.class,
                                draft))
                .isTrue();
        for (var contour : contours.entrySet()) {
            assertThat(
                            jdbc.queryForObject(
                                    """
SELECT ST_CoveredBy(geom, ST_ReducePrecision(ST_GeomFromGeoJSON(?::text),0.0000001))
FROM branch_zones WHERE version_id=? AND tier=?
""",
                                    Boolean.class,
                                    contour.getValue(),
                                    draft,
                                    contour.getKey()))
                    .isTrue();
        }
    }

    @Test
    void pendingManualEditDoesNotBlockRenewalOrChangeLiveCoverage() {
        long branch = branch("Renew with pending edit", 26, 84);
        UUID approved = publish(branch, 26, 84);
        UUID draft = generation.override(branch, 1, square(26, 84, 0.025), approved, "test");
        jdbc.update(
                "UPDATE branch_zone_versions SET expires_at=now()+interval '30 minutes' WHERE id=?",
                approved);

        generation.finish(claim(branch), contours(26, 84), List.of());

        assertThat(generation.status(branch))
                .containsEntry("draft_id", draft)
                .containsEntry("published_id", approved);
        assertThat(
                        jdbc.queryForObject(
                                """
SELECT expires_at>now()+interval '1 hour' FROM branch_zone_versions WHERE id=?
""",
                                Boolean.class,
                                approved))
                .isTrue();
        assertThat(lookup(450).check(26., 84.04, null, branch, List.of()).status())
                .isEqualTo("COVERED");

        jdbc.update(
                "UPDATE branch_zone_versions SET expires_at=now()-interval '1 second' WHERE id=?",
                draft);
        jdbc.update(
                "UPDATE branch_zone_versions SET expires_at=now()+interval '30 minutes' WHERE id=?",
                approved);
        generation.finish(claim(branch), contours(26, 84), List.of());
        UUID refreshed = (UUID) generation.status(branch).get("draft_id");
        assertThat(refreshed).isNotEqualTo(draft).isNotEqualTo(approved);
        assertThat(
                        jdbc.queryForObject(
                                """
SELECT old.source='MANUAL_OVERRIDE' AND fresh.source=old.source AND ST_Equals(old.geom,fresh.geom)
FROM branch_zones old JOIN branch_zones fresh ON fresh.tier=old.tier
WHERE old.version_id=? AND fresh.version_id=? AND old.tier=1
""",
                                Boolean.class,
                                draft,
                                refreshed))
                .isTrue();
        assertThat(generation.status(branch).get("published_id")).isEqualTo(approved);
    }

    @Test
    void schedulerRenewsExpiringCoverageWithAFreshManualDraft() {
        long branch = branch("Fresh draft", 26, 84);
        UUID approved = publish(branch, 26, 84);
        UUID pending = generation.override(branch, 1, square(26, 84, 0.025), approved, "test");
        jdbc.update(
                "UPDATE branch_zone_versions SET expires_at=now()+interval '5 minutes' WHERE id=?",
                approved);

        generation.observe();
        var renewal = generation.claim();
        assertThat(renewal).isNotNull();
        assertThat(renewal.branch()).isEqualTo(branch);
        assertThat(renewal.liveRenewal()).isTrue();
        generation.finish(renewal, contours(26, 84), List.of());

        assertThat(generation.status(branch))
                .containsEntry("draft_id", pending)
                .containsEntry("published_id", approved);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT expires_at>now()+interval '1 hour' FROM"
                                        + " branch_zone_versions WHERE id=?",
                                Boolean.class,
                                approved))
                .isTrue();
    }

    @Test
    void expiredResetDraftDoesNotBlockLiveRenewalOrGetPublished() {
        long branch = branch("Pending reset", 26, 84);
        UUID original = publish(branch, 26, 84);
        UUID approved = generation.override(branch, 1, square(26, 84, 0.025), original, "test");
        generation.publish(branch, new ZoneGenerationService.Publication(approved, false), "test");
        generation.enqueue(branch, true, "test");
        jdbc.update("UPDATE branch_zone_jobs SET due_at=now() WHERE branch_id=?", branch);
        var reset = generation.claim();
        assertThat(reset).isNotNull();
        assertThat(reset.forceReset()).isTrue();
        generation.finish(reset, contours(26, 84), List.of());
        UUID resetDraft = (UUID) generation.status(branch).get("draft_id");
        jdbc.update(
                "UPDATE branch_zone_versions SET expires_at=now()-interval '1 second' WHERE id IN"
                        + " (?,?)",
                approved,
                resetDraft);

        generation.observe();
        var unavailable = generation.claim();
        assertThat(unavailable).isNotNull();
        assertThat(unavailable.liveRenewal()).isTrue();
        assertThat(unavailable.forceReset()).isTrue();
        generation.finish(unavailable, Map.of(), List.of());
        generation.observe();
        assertThat(generation.claim()).isNull();

        jdbc.update("UPDATE branch_zone_jobs SET renewal_due_at=now() WHERE branch_id=?", branch);
        generation.observe();
        var renewed = generation.claim();
        assertThat(renewed).isNotNull();
        assertThat(renewed.liveRenewal()).isTrue();
        generation.finish(renewed, contours(26, 84), List.of());
        assertThat(generation.status(branch))
                .containsEntry("draft_id", resetDraft)
                .containsEntry("published_id", approved);
        assertThat(lookup(450).check(26., 84., null, branch, List.of()).status())
                .isEqualTo("COVERED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT source FROM branch_zones WHERE version_id=? AND tier=1",
                                String.class,
                                approved))
                .isEqualTo("MANUAL_OVERRIDE");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT source FROM branch_zones WHERE version_id=? AND tier=1",
                                String.class,
                                resetDraft))
                .isEqualTo("AUTO_ISOCHRONE");
    }

    @Test
    void identicalContoursLeaveAnEmptyMiddleTierAndAvailableCoverageRenews() {
        long branch = branch("Empty middle tier", 26, 84);
        String inner = square(26, 84, 0.04);
        var shapes = Map.of(1, inner, 2, inner, 3, square(26, 84, 0.09));
        generation.finish(claim(branch), shapes, List.of());
        UUID approved = (UUID) generation.status(branch).get("draft_id");
        assertThat(
                        jdbc.queryForList(
                                "SELECT tier FROM branch_zones WHERE version_id=? ORDER BY tier",
                                Integer.class,
                                approved))
                .containsExactly(1, 3);

        generation.publish(branch, new ZoneGenerationService.Publication(approved, false), "test");
        rollout(branch, true, 30, "test");
        assertThat(lookup(450).check(26., 84., null, branch, List.of()).candidates())
                .extracting(ZoneLookupService.Offer::tier)
                .containsExactly(1);
        assertThat(lookup(1200).check(26., 84.07, null, branch, List.of()).candidates())
                .extracting(ZoneLookupService.Offer::tier)
                .containsExactly(3);

        jdbc.update(
                "UPDATE branch_zone_versions SET expires_at=now()+interval '20 minutes' WHERE id=?",
                approved);
        generation.observe();
        var renewal = generation.claim();
        assertThat(renewal).isNotNull();
        generation.finish(renewal, shapes, List.of());
        assertThat(generation.status(branch)).containsEntry("draft_id", approved);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT expires_at>now()+interval '1 hour' FROM"
                                        + " branch_zone_versions WHERE id=?",
                                Boolean.class,
                                approved))
                .isTrue();
    }

    @Test
    void adminStatusSeparatesConfiguredPilotFromEffectiveCoverage() {
        long branch = branch("Admin coverage status", 26, 84);
        UUID approved = publish(branch, 26, 84);
        assertThat(generation.status(branch))
                .containsEntry("mode", "PILOT")
                .containsEntry("coverage_status", "ACTIVE");
        assertThat(lookup(450).check(26., 84., null, branch, List.of()).candidates()).hasSize(1);

        jdbc.update(
                "UPDATE branch_zone_versions SET expires_at=now()-interval '1 second' WHERE id=?",
                approved);
        assertThat(generation.status(branch))
                .containsEntry("mode", "PILOT")
                .containsEntry("published_id", approved)
                .containsEntry("coverage_status", "EXPIRED");
        assertThat(lookup(450).check(26., 84., null, branch, List.of()).candidates()).isEmpty();

        rollout(branch, false, 30, "test");
        assertThat(generation.status(branch))
                .containsEntry("mode", "SHADOW")
                .containsEntry("coverage_status", "REVIEW_ONLY");
    }

    @Test
    void shadowCanProbeAConfiguredRouterBeforeItIsApprovedForCheckout() {
        long branch = branch("Shadow", 26, 84);
        publish(branch, 26, 84);
        rollout(branch, false, 30, "test");
        var unverified = spy(settings);
        doReturn(false).when(unverified).verified();
        var routing = mock(TopologyRouting.class);
        when(routing.deliveryRoute(any(), any()))
                .thenReturn(
                        new TopologyRouting.RouteAttempt(
                                Optional.of(new TopologyRouting.Ride(450, 4000)), false));
        var lookup = new ZoneLookupService(jdbc, unverified, routing);

        assertThat(lookup.shadow(26., 84., branch, List.of()).status()).isEqualTo("COVERED");
        assertThat(lookup.check(26., 84., null, branch, List.of()).status())
                .isEqualTo("ROUTING_UNAVAILABLE");
        verify(routing).deliveryRoute(any(), any());
    }

    @Test
    void ownerCanApproveNewFixedFeesAndPolicyInOneTransaction() {
        long branch = branch("Atomic fee review", 26, 84);
        publish(branch, 26, 84);
        var saved =
                List.of(
                        new ZoneGenerationService.ReviewedTier(
                                1, true, BigDecimal.ZERO, BigDecimal.ZERO),
                        new ZoneGenerationService.ReviewedTier(
                                2, true, BigDecimal.ZERO, BigDecimal.ZERO),
                        new ZoneGenerationService.ReviewedTier(
                                3, true, BigDecimal.ZERO, BigDecimal.ZERO));
        var replacement =
                List.of(
                        new ZoneGenerationService.ReviewedTier(
                                1, true, new BigDecimal("50"), BigDecimal.TEN),
                        saved.get(1),
                        saved.get(2));
        long revision = pricingRevision(branch);
        assertThatThrownBy(
                        () ->
                                generation.pricing(
                                        branch,
                                        new ZoneGenerationService.PricingPolicy(
                                                "PUBLISHED_TIER", saved, revision - 1, replacement),
                                        "owner"))
                .hasMessageContaining("Pricing settings changed");
        assertThat(generation.status(branch)).containsEntry("pricing_mode", "STRICT_COST");
        assertThatThrownBy(
                        () ->
                                generation.pricing(
                                        branch,
                                        new ZoneGenerationService.PricingPolicy(
                                                "PUBLISHED_TIER",
                                                saved,
                                                revision,
                                                List.of(replacement.getFirst())),
                                        "owner"))
                .hasMessageContaining("Enter prices for every tier");
        assertThat(pricingRevision(branch)).isEqualTo(revision);
        generation.pricing(
                branch,
                new ZoneGenerationService.PricingPolicy(
                        "PUBLISHED_TIER", saved, revision, replacement),
                "owner");
        var quote = lookup(450).check(26., 84., null, branch, List.of()).candidates().getFirst();
        assertThat(quote.publishedTierPricing()).isTrue();
        assertThat(quote.fee()).isEqualByComparingTo("50");
        assertThat(pricingRevision(branch)).isEqualTo(revision + 1);
    }

    @Test
    void ownerPricingApprovalRequiresCurrentTierPricesAndRevalidates() {
        long branch = branch("Pricing review", 26, 84);
        publish(branch, 26, 84);
        generation.tier(
                branch,
                1,
                new ZoneGenerationService.Tier(
                        true, BigDecimal.TEN, BigDecimal.TEN, currentTierBaseline(branch, 1)),
                "test",
                true);
        var lookup = lookup(450);
        var original = lookup.check(26., 84., null, branch, List.of()).candidates().getFirst();
        assertThat(original.publishedTierPricing()).isFalse();
        assertThatThrownBy(
                        () ->
                                generation.pricing(
                                        branch,
                                        new ZoneGenerationService.PricingPolicy(
                                                "PUBLISHED_TIER",
                                                List.of(),
                                                pricingRevision(branch)),
                                        "owner"))
                .isInstanceOf(ResponseStatusException.class);
        var tiers =
                List.of(
                        new ZoneGenerationService.ReviewedTier(
                                1, true, BigDecimal.TEN, BigDecimal.TEN),
                        new ZoneGenerationService.ReviewedTier(
                                2, true, BigDecimal.ZERO, BigDecimal.ZERO),
                        new ZoneGenerationService.ReviewedTier(
                                3, true, BigDecimal.ZERO, BigDecimal.ZERO));
        generation.pricing(
                branch,
                new ZoneGenerationService.PricingPolicy(
                        "PUBLISHED_TIER", tiers, pricingRevision(branch)),
                "owner");
        var fixed = lookup.check(26., 84., null, branch, List.of()).candidates().getFirst();
        assertThat(fixed.publishedTierPricing()).isTrue();
        assertThat(fixed.fee()).isEqualByComparingTo(BigDecimal.TEN);
        assertThat(lookup.revalidate(original, 26, 84, List.of()).publishedTierPricing()).isTrue();
        long oldRevision = pricingRevision(branch);
        generation.tier(
                branch,
                1,
                new ZoneGenerationService.Tier(
                        true,
                        new BigDecimal("50"),
                        BigDecimal.TEN,
                        tierBaseline(
                                branch, true, BigDecimal.TEN, BigDecimal.TEN, "PUBLISHED_TIER")),
                "owner",
                true);
        assertThatThrownBy(
                        () ->
                                generation.pricing(
                                        branch,
                                        new ZoneGenerationService.PricingPolicy(
                                                "STRICT_COST", List.of(), oldRevision),
                                        "owner"))
                .hasMessageContaining("Pricing settings changed");
        assertThatThrownBy(
                        () ->
                                generation.pricing(
                                        branch,
                                        new ZoneGenerationService.PricingPolicy(
                                                "STRICT_COST", List.of(), pricingRevision(branch)),
                                        "owner"))
                .hasMessageContaining("Strict pricing is not ready");
        assertThat(generation.status(branch)).containsEntry("pricing_mode", "PUBLISHED_TIER");
        generation.tier(
                branch,
                1,
                new ZoneGenerationService.Tier(
                        true,
                        BigDecimal.TEN,
                        BigDecimal.TEN,
                        tierBaseline(
                                branch,
                                true,
                                new BigDecimal("50"),
                                BigDecimal.TEN,
                                "PUBLISHED_TIER")),
                "owner",
                true);
        var priorFood = ReflectionTestUtils.getField(liveEconomics, "foodRate");
        var priorPackaging = ReflectionTestUtils.getField(liveEconomics, "packaging");
        try {
            ReflectionTestUtils.setField(liveEconomics, "foodRate", BigDecimal.ONE);
            ReflectionTestUtils.setField(liveEconomics, "packaging", new BigDecimal("60"));
            assertThat(liveEconomics.configurationStatus()).isEqualTo("IMPOSSIBLE_COST_POLICY");
            assertThatThrownBy(
                            () ->
                                    generation.pricing(
                                            branch,
                                            new ZoneGenerationService.PricingPolicy(
                                                    "STRICT_COST",
                                                    List.of(),
                                                    pricingRevision(branch)),
                                            "owner"))
                    .hasMessageContaining("Strict pricing is not ready");
            assertThat(generation.status(branch)).containsEntry("pricing_mode", "PUBLISHED_TIER");
        } finally {
            ReflectionTestUtils.setField(liveEconomics, "foodRate", priorFood);
            ReflectionTestUtils.setField(liveEconomics, "packaging", priorPackaging);
        }
        generation.pricing(
                branch,
                new ZoneGenerationService.PricingPolicy(
                        "STRICT_COST", List.of(), pricingRevision(branch)),
                "owner");
        assertThat(lookup.revalidate(fixed, 26, 84, List.of()).publishedTierPricing()).isFalse();
    }

    @Test
    void managersCanPauseButCannotChangeApprovedFinancialSettingsOrOverwriteNewerPrices() {
        long branch = branch("Controlled pricing", 26, 84);
        UUID version = publish(branch, 26, 84);
        generation.tier(
                branch,
                1,
                new ZoneGenerationService.Tier(
                        true, BigDecimal.TEN, BigDecimal.TEN, currentTierBaseline(branch, 1)),
                "owner",
                true);
        generation.pricing(
                branch,
                new ZoneGenerationService.PricingPolicy(
                        "PUBLISHED_TIER",
                        List.of(
                                new ZoneGenerationService.ReviewedTier(
                                        1, true, BigDecimal.TEN, BigDecimal.TEN),
                                new ZoneGenerationService.ReviewedTier(
                                        2, true, BigDecimal.ZERO, BigDecimal.ZERO),
                                new ZoneGenerationService.ReviewedTier(
                                        3, true, BigDecimal.ZERO, BigDecimal.ZERO)),
                        pricingRevision(branch)),
                "owner");
        long zone =
                jdbc.queryForObject(
                        "SELECT id FROM branch_zones WHERE version_id=? AND tier=1",
                        Long.class,
                        version);
        var staff = mock(StaffAuthorizationService.class);
        var actor = new StaffUser();
        var role = new Role();
        role.setName("MANAGER");
        actor.setRole(role);
        actor.setUsername("manager");
        when(staff.getCurrentStaff()).thenReturn(actor);
        var flags = new EnhancementProperties();
        var controller =
                new RoadTopologyController(
                        generation,
                        lookup(450),
                        staff,
                        jdbc,
                        null,
                        new DeliveryEconomicsService(flags, java.time.Clock.systemUTC()),
                        flags);
        var baseline = tierBaseline(branch, true, BigDecimal.TEN, BigDecimal.TEN, "PUBLISHED_TIER");
        assertThatThrownBy(
                        () ->
                                controller.tier(
                                        zone,
                                        new ZoneGenerationService.Tier(
                                                true, BigDecimal.ZERO, BigDecimal.TEN, baseline)))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(403));
        controller.tier(
                zone,
                new ZoneGenerationService.Tier(false, BigDecimal.TEN, BigDecimal.TEN, baseline));
        var paused = tierBaseline(branch, false, BigDecimal.TEN, BigDecimal.TEN, "PUBLISHED_TIER");
        role.setName("OWNER_ADMIN");
        controller.tier(
                zone,
                new ZoneGenerationService.Tier(
                        false, BigDecimal.valueOf(20), BigDecimal.TEN, paused));
        role.setName("MANAGER");
        assertThatThrownBy(
                        () ->
                                controller.tier(
                                        zone,
                                        new ZoneGenerationService.Tier(
                                                true, BigDecimal.TEN, BigDecimal.TEN, paused)))
                .isInstanceOf(ResponseStatusException.class);
        var updated =
                tierBaseline(
                        branch, false, BigDecimal.valueOf(20), BigDecimal.TEN, "PUBLISHED_TIER");
        controller.tier(
                zone,
                new ZoneGenerationService.Tier(
                        true, BigDecimal.valueOf(20), BigDecimal.TEN, updated));
        assertThat(
                        lookup(450)
                                .check(26., 84., null, branch, List.of())
                                .candidates()
                                .getFirst()
                                .fee())
                .isEqualByComparingTo("20");
        role.setName("OWNER_ADMIN");
        assertThatThrownBy(
                        () ->
                                controller.tier(
                                        zone,
                                        new ZoneGenerationService.Tier(
                                                false, BigDecimal.ZERO, BigDecimal.TEN, baseline)))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        var beforePublication = currentTierBaseline(branch, 1);
        UUID next = generation.override(branch, 1, square(26, 84, .025), version, "owner");
        generation.publish(branch, new ZoneGenerationService.Publication(next, false), "owner");
        long newZone =
                jdbc.queryForObject(
                        "SELECT id FROM branch_zones WHERE version_id=? AND tier=1",
                        Long.class,
                        next);
        assertThatThrownBy(
                        () ->
                                controller.tier(
                                        zone,
                                        new ZoneGenerationService.Tier(
                                                false,
                                                BigDecimal.valueOf(20),
                                                BigDecimal.TEN,
                                                beforePublication)))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        var current = currentTierBaseline(branch, 1);
        assertThatThrownBy(
                        () ->
                                controller.tier(
                                        zone,
                                        new ZoneGenerationService.Tier(
                                                false,
                                                BigDecimal.valueOf(20),
                                                BigDecimal.TEN,
                                                current)))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        rollout(branch, true, 30, "owner");
        assertThatThrownBy(
                        () ->
                                controller.tier(
                                        newZone,
                                        new ZoneGenerationService.Tier(
                                                false,
                                                BigDecimal.valueOf(20),
                                                BigDecimal.TEN,
                                                current)))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        assertThat(currentTierBaseline(branch, 1).enabled()).isTrue();
        rollout(branch, false, 30, "owner");
        role.setName("MANAGER");
        assertThatThrownBy(
                        () ->
                                controller.tier(
                                        zone,
                                        new ZoneGenerationService.Tier(
                                                true, BigDecimal.ZERO, BigDecimal.TEN)))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(403));
    }

    @Test
    void readinessRequiresReviewedBoundariesAndDistinguishesDisabledEconomicsFromLegacyPricing() {
        long branch = branch("Delivery readiness", 26, 84);
        jdbc.update(
                "UPDATE branches SET opening_time='00:00',closing_time='23:59:59' WHERE id=?",
                branch);
        publish(branch, 26, 84);
        long category =
                jdbc.queryForObject(
                        "INSERT INTO categories(code,name) VALUES (?,?) RETURNING id",
                        Long.class,
                        "G48-" + UUID.randomUUID(),
                        "Readiness");
        long sku = product(category, "Sweet");
        jdbc.update(
                "INSERT INTO branch_products(branch_id,product_id,available) VALUES (?,?,true)",
                branch,
                sku);
        long zone =
                jdbc.queryForObject(
                        """
INSERT INTO delivery_zones(branch_id,locality_key,postal_code,opens_at,closes_at,active,rider_paused)
VALUES (?,'readiness','274406','00:00','23:59:59',true,false) RETURNING id
""",
                        Long.class,
                        branch);
        jdbc.update(
                "INSERT INTO delivery_zone_products(zone_id,product_id) VALUES (?,?)", zone, sku);
        jdbc.update(
                """
INSERT INTO delivery_capacity_windows(zone_id,service_date,starts_at,ends_at,rider_capacity,paused)
VALUES (?,(now() AT TIME ZONE 'Asia/Kolkata')::date,'00:00','23:59:59',1,false)
""",
                zone);
        var staff = mock(StaffAuthorizationService.class);
        var actor = new StaffUser();
        var role = new Role();
        role.setName("OWNER_ADMIN");
        actor.setRole(role);
        actor.setUsername("owner");
        when(staff.getCurrentStaff()).thenReturn(actor);
        var flags = new EnhancementProperties();
        var economics = new DeliveryEconomicsService(flags, java.time.Clock.systemUTC());
        var controller =
                new RoadTopologyController(
                        generation, lookup(450), staff, jdbc, null, economics, flags);
        flags.setDeliveryEconomics(false);
        flags.setDeliveryDispatchPilot(false);
        var tierRows = (List<?>) controller.status(branch).get("tiers");
        var core = (java.util.Map<?, ?>) tierRows.getFirst();
        assertThat(core.get("zone_id"))
                .isEqualTo(
                        jdbc.queryForObject(
                                """
SELECT min(z.id) FROM branch_zones z JOIN branch_zone_jobs j ON j.published_id=z.version_id
WHERE j.branch_id=? AND z.tier=1
""",
                                Long.class,
                                branch));
        assertThat(controller.status(branch))
                .containsEntry("boundary_required", true)
                .containsEntry("boundary_ready", false)
                .containsEntry("eligible_zone_ready", false)
                .containsEntry("capacity_today", false)
                .containsEntry("pricing_ready", false);
        jdbc.update(
                "INSERT INTO delivery_zone_boundaries(zone_id,vertices,reviewed) VALUES (?,"
                        + " ?::jsonb,false)",
                zone,
                "[{\"latitude\":26,\"longitude\":84},{\"latitude\":26.01,\"longitude\":84},{\"latitude\":26,\"longitude\":84.01}]");
        assertThat(controller.status(branch)).containsEntry("boundary_ready", false);
        jdbc.update("UPDATE delivery_zone_boundaries SET reviewed=true WHERE zone_id=?", zone);
        assertThat(controller.status(branch))
                .containsEntry("boundary_ready", true)
                .containsEntry("eligible_zone_ready", true)
                .containsEntry(
                        "capacity_today",
                        jdbc.queryForObject(
                                "SELECT (now() AT TIME ZONE 'Asia/Kolkata')::time < time"
                                        + " '23:59:59'",
                                Boolean.class));
        // Operational pauses and product availability must not invalidate reviewed geography.
        jdbc.update("UPDATE branches SET operational=false WHERE id=?", branch);
        assertThat(controller.status(branch))
                .containsEntry("branch_accepting_orders", false)
                .containsEntry("boundary_ready", true)
                .containsEntry("products_ready", true)
                .containsEntry("eligible_zone_ready", false)
                .containsEntry("capacity_today", false);
        jdbc.update("UPDATE branches SET operational=true WHERE id=?", branch);
        jdbc.update("UPDATE branch_products SET available=false WHERE branch_id=?", branch);
        var unavailable = controller.status(branch);
        assertThat(unavailable)
                .containsEntry("branch_accepting_orders", true)
                .containsEntry("boundary_ready", true)
                .containsEntry("products_ready", false)
                .containsEntry("eligible_zone_ready", false)
                .containsEntry("capacity_today", false);
        assertThat(unavailable.get("within_hours"))
                .isEqualTo(
                        jdbc.queryForObject(
                                "SELECT (now() AT TIME ZONE 'Asia/Kolkata')::time < time"
                                        + " '23:59:59'",
                                Boolean.class));
        jdbc.update("UPDATE branch_products SET available=true WHERE branch_id=?", branch);
        jdbc.update("UPDATE delivery_zones SET rider_paused=true WHERE id=?", zone);
        assertThat(controller.status(branch))
                .containsEntry("zone_unpaused_ready", false)
                .containsEntry("boundary_ready", true)
                .containsEntry("eligible_zone_ready", false);
        jdbc.update("UPDATE delivery_zones SET rider_paused=false WHERE id=?", zone);

        flags.setDeliveryEconomics(true);
        ReflectionTestUtils.setField(economics, "version", "reviewed");
        ReflectionTestUtils.setField(economics, "costValidUntil", "2099-12-31");
        for (String field :
                List.of(
                        "foodRate",
                        "packaging",
                        "labour",
                        "waste",
                        "paymentRate",
                        "journey",
                        "remedy",
                        "feeFloor",
                        "minimumContribution")) {
            ReflectionTestUtils.setField(economics, field, BigDecimal.ZERO);
        }
        ReflectionTestUtils.setField(economics, "feeCap", new BigDecimal("40"));
        jdbc.update(
                """
INSERT INTO branch_zone_tiers(branch_id,tier,enabled,fee,min_order)
SELECT ?,tier,true,50,0 FROM generate_series(1,3) AS slots(tier)
ON CONFLICT(branch_id,tier) DO UPDATE SET enabled=true,fee=50,min_order=0
""",
                branch);
        assertThat(controller.status(branch))
                .containsEntry("pricing_ready", false)
                .containsEntry("incompatible_pricing_tiers", List.of(1, 2, 3));
        jdbc.update("UPDATE branch_zone_tiers SET fee=40 WHERE branch_id=? AND tier=1", branch);
        assertThat(controller.status(branch))
                .containsEntry("pricing_ready", true)
                .containsEntry("incompatible_pricing_tiers", List.of(2, 3));
        jdbc.update(
                "UPDATE branch_zone_tiers SET enabled=false WHERE branch_id=? AND tier=1", branch);
        assertThat(controller.status(branch))
                .containsEntry("pricing_ready", false)
                .containsEntry("incompatible_pricing_tiers", List.of(2, 3));
        jdbc.update("UPDATE branch_zone_tiers SET enabled=true,fee=0 WHERE branch_id=?", branch);
        flags.setDeliveryEconomics(false);
        var pricing =
                new ZoneGenerationService.PricingPolicy(
                        "PUBLISHED_TIER",
                        List.of(
                                new ZoneGenerationService.ReviewedTier(
                                        1, true, BigDecimal.ZERO, BigDecimal.ZERO),
                                new ZoneGenerationService.ReviewedTier(
                                        2, true, BigDecimal.ZERO, BigDecimal.ZERO),
                                new ZoneGenerationService.ReviewedTier(
                                        3, true, BigDecimal.ZERO, BigDecimal.ZERO)),
                        pricingRevision(branch));
        assertThatThrownBy(() -> controller.pricing(branch, pricing))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
        assertThat(generation.status(branch)).containsEntry("pricing_mode", "STRICT_COST");
        flags.setDeliveryEconomics(true);
        controller.pricing(branch, pricing);
        assertThat(controller.status(branch)).containsEntry("pricing_ready", true);
        flags.setDeliveryEconomics(false);
        rollout(branch, false, 30, "owner");
        flags.setDeliveryAddressBoundaries(false);
        jdbc.update("UPDATE delivery_zone_boundaries SET reviewed=false WHERE zone_id=?", zone);
        assertThat(controller.status(branch))
                .containsEntry("boundary_required", false)
                .containsEntry("eligible_zone_ready", true)
                .containsEntry("pricing_ready", true);
        flags.setDeliveryAddressBoundaries(true);
        assertThat(controller.status(branch))
                .containsEntry("boundary_required", true)
                .containsEntry("eligible_zone_ready", false)
                .containsEntry("pricing_ready", true);
    }

    @Test
    void inaccessiblePinIsDistinctFromRoutingOutage() {
        long branch = branch("Access status", 26, 84);
        publish(branch, 26, 84);
        var routing = mock(TopologyRouting.class);
        when(routing.deliveryRoute(any(), any()))
                .thenReturn(new TopologyRouting.RouteAttempt(Optional.empty(), true))
                .thenReturn(new TopologyRouting.RouteAttempt(Optional.empty(), false));
        var lookup = new ZoneLookupService(jdbc, settings, routing);
        assertThat(lookup.check(26., 84., null, branch, List.of()).status())
                .isEqualTo("PIN_UNREACHABLE");
        assertThat(lookup.check(26., 84., null, branch, List.of()).status())
                .isEqualTo("ROUTING_UNAVAILABLE");
    }

    @Test
    void verifiedButTooLongRouteTakesPrecedenceOverUnreachableAlternative() {
        long first = branch("Unreachable alternative", 26, 84);
        long second = branch("Accessible but too far", 26, 84.001);
        publish(first, 26, 84);
        publish(second, 26, 84.001);
        var routing = mock(TopologyRouting.class);
        when(routing.deliveryRoute(any(), any()))
                .thenAnswer(
                        call -> {
                            TopologyRouting.Point origin = call.getArgument(0);
                            return origin.longitude() == 84
                                    ? new TopologyRouting.RouteAttempt(Optional.empty(), true)
                                    : new TopologyRouting.RouteAttempt(
                                            Optional.of(new TopologyRouting.Ride(1900, 5000)),
                                            false);
                        });
        var lookup = new ZoneLookupService(jdbc, settings, routing);
        assertThat(lookup.check(26., 84., null, null, List.of()).status())
                .isEqualTo("TRANSIT_LIMIT");
    }

    @Test
    void reservationRevalidatesWithoutRepeatingProviderCall() {
        long branch = branch("Reservation", 26, 84);
        UUID published = publish(branch, 26, 84);
        var routing = mock(TopologyRouting.class);
        when(routing.deliveryRoute(any(), any()))
                .thenReturn(
                        new TopologyRouting.RouteAttempt(
                                Optional.of(new TopologyRouting.Ride(450, 4000)), false));
        var lookup = new ZoneLookupService(jdbc, settings, routing);
        var offer = lookup.check(26., 84., null, branch, List.of()).candidates().getFirst();

        assertThat(lookup.revalidate(offer, 26, 84, List.of())).isEqualTo(offer);
        jdbc.update(
                "UPDATE branch_zone_versions SET expires_at=now()-interval '1 second' WHERE id=?",
                published);
        assertThat(lookup.revalidate(offer, 26, 84, List.of())).isNull();
        verify(routing).deliveryRoute(any(), any());
    }

    @Test
    void outageKeepsPublishedCoverageAndMoveRejectsStaleCoverage() {
        long branch = branch("Outage", 26, 84);
        UUID original = publish(branch, 26, 84);
        var routed = lookup(450);
        generation.finish(claim(branch), Map.of(), List.of());
        assertThat(generation.status(branch).get("published_id")).isEqualTo(original);
        assertThat(routed.check(26.0, 84.0, null, branch, List.of()).status()).isEqualTo("COVERED");
        assertThat(lookup(null).check(26.0, 84.0, null, branch, List.of()).status())
                .isEqualTo("ROUTING_UNAVAILABLE");
        jdbc.update("UPDATE branches SET longitude=84.3 WHERE id=?", branch);
        assertThat(routed.check(26.0, 84.0, null, branch, List.of()).status())
                .isEqualTo("UNVERIFIED_COVERAGE");
        generation.finish(claim(branch), Map.of(), List.of());
        assertThat(
                        jdbc.queryForObject(
                                """
SELECT count(*) FROM branch_zones WHERE version_id=? AND source='FALLBACK_BUFFER'
""",
                                Integer.class,
                                generation.status(branch).get("draft_id")))
                .isEqualTo(3);
        assertThat(generation.status(branch).get("draft_has_verified_geometry")).isEqualTo(false);
        assertThat(generation.status(branch).get("routing_configured")).isEqualTo(true);
        assertThat(generation.status(branch).get("routing_verified")).isEqualTo(true);
        assertThatThrownBy(
                        () ->
                                generation.publish(
                                        branch,
                                        new ZoneGenerationService.Publication(
                                                (UUID) generation.status(branch).get("draft_id"),
                                                false),
                                        "test"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("unverified");
    }

    @Test
    void rejectsPublishingCurrentGeometryWhenRoutingProfileIsUnverified() {
        long branch = branch("Unverified profile", 26, 84);
        generation.finish(claim(branch), contours(26, 84), List.of());
        UUID draft = (UUID) generation.status(branch).get("draft_id");
        assertThat(generation.status(branch).get("draft_has_verified_geometry")).isEqualTo(true);
        var unverified = spy(settings);
        doReturn(false).when(unverified).verified();
        var guarded = new ZoneGenerationService(jdbc, unverified, liveEconomics);
        assertThat(guarded.status(branch).get("routing_verified")).isEqualTo(false);
        assertThatThrownBy(
                        () ->
                                guarded.publish(
                                        branch,
                                        new ZoneGenerationService.Publication(draft, false),
                                        "test"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Verify the road routing profile");
        assertThat(generation.status(branch).get("published_id")).isNull();
    }

    @Test
    void manualDraftWinsAgainstAStaleWorkerAndOperationalPauseSurvivesPublication() {
        long branch = branch("Controlled", 26.0, 84.0);
        UUID live = publish(branch, 26, 84);
        var stale = claim(branch);
        UUID manual = generation.override(branch, 1, square(26, 84, 0.025), live, "test");
        generation.finish(stale, contours(26, 84), List.of());
        assertThat(generation.status(branch).get("draft_id")).isEqualTo(manual);
        assertThat(generation.status(branch).get("published_id")).isEqualTo(live);
        generation.tier(
                branch,
                1,
                new ZoneGenerationService.Tier(
                        false, BigDecimal.TEN, BigDecimal.TEN, currentTierBaseline(branch, 1)),
                "test",
                true);
        generation.publish(branch, new ZoneGenerationService.Publication(manual, false), "test");
        assertThat(lookup(300).check(26.0, 84.0, null, branch, List.of()).candidates()).isEmpty();
        generation.finish(claim(branch), contours(26, 84), List.of());
        assertThat(
                        jdbc.queryForObject(
                                """
                                SELECT source FROM branch_zones WHERE version_id=? AND tier=1
                                """,
                                String.class,
                                generation.status(branch).get("draft_id")))
                .isEqualTo("MANUAL_OVERRIDE");
        generation.tier(
                branch,
                1,
                new ZoneGenerationService.Tier(
                        true, BigDecimal.TEN, BigDecimal.TEN, currentTierBaseline(branch, 1)),
                "test",
                true);
        assertThat(lookup(300).check(26.0, 84.0, null, branch, List.of()).candidates()).hasSize(1);
        jdbc.update("UPDATE branches SET operational=false WHERE id=?", branch);
        assertThat(lookup(300).check(26.0, 84.0, null, branch, List.of()).candidates()).isEmpty();
    }

    @Test
    void nearExteriorResidentialPinRequiresRouteAndRevalidatesWithoutExpandingPolygon() {
        long branch = branch("Residential edge", 26, 84);
        UUID version = publish(branch, 26, 84);
        var lookup = lookup(1200);
        var accepted = lookup.check(26., 84.1005, null, branch, List.of());
        assertThat(accepted.status()).isEqualTo("COVERED");
        var offer = accepted.candidates().getFirst();
        assertThat(offer.tier()).isEqualTo(3);
        assertThat(lookup.coversPublished(branch, 26, 84.1005)).isTrue();
        assertThat(lookup.revalidate(offer, 26, 84.1005, List.of())).isEqualTo(offer);
        assertThat(lookup.check(26., 84.103, null, branch, List.of()).status())
                .isEqualTo("OUTSIDE_DELIVERY_ZONE");
        assertThat(lookup(1801).check(26., 84.1005, null, branch, List.of()).status())
                .isEqualTo("TRANSIT_LIMIT");
        assertThat(lookup(null).check(26., 84.1005, null, branch, List.of()).status())
                .isEqualTo("ROUTING_UNAVAILABLE");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT ST_Covers(geom,ST_SetSRID(ST_MakePoint(84.1005,26),4326))"
                                        + " FROM branch_zones WHERE version_id=? AND tier=3",
                                Boolean.class,
                                version))
                .isFalse();
        generation.tier(
                branch,
                3,
                new ZoneGenerationService.Tier(
                        false, BigDecimal.ZERO, BigDecimal.ZERO, currentTierBaseline(branch, 3)),
                "test",
                true);
        assertThat(lookup.check(26., 84.1005, null, branch, List.of()).candidates()).isEmpty();
        assertThat(lookup.revalidate(offer, 26, 84.1005, List.of())).isNull();
        assertThat(lookup.coversPublished(branch, 26, 84.1005)).isFalse();
    }

    @Test
    void exactCorePinCanUseNextApprovedTierButCannotSkipDisabledTier() {
        long branch = branch("Access adjusted tier", 26, 84);
        publish(branch, 26, 84);
        generation.tier(
                branch,
                2,
                new ZoneGenerationService.Tier(
                        true, BigDecimal.TEN, BigDecimal.ZERO, currentTierBaseline(branch, 2)),
                "test",
                true);
        var lookup = lookup(620);
        var offer = lookup.check(26., 84.0498, null, branch, List.of()).candidates().getFirst();
        assertThat(offer.tier()).isEqualTo(2);
        assertThat(offer.fee()).isEqualByComparingTo(BigDecimal.TEN);
        assertThat(lookup.revalidate(offer, 26, 84.0498, List.of())).isEqualTo(offer);
        generation.tier(
                branch,
                2,
                new ZoneGenerationService.Tier(
                        false, BigDecimal.TEN, BigDecimal.ZERO, currentTierBaseline(branch, 2)),
                "test",
                true);
        assertThat(lookup.check(26., 84.0498, null, branch, List.of()).candidates()).isEmpty();
        assertThat(lookup.revalidate(offer, 26, 84.0498, List.of())).isNull();
    }

    @Test
    void changingHoursAndReopeningDoesNotRequireAnotherCoverageApproval() {
        long branch = branch("Stable approved coverage", 26, 84);
        UUID version = publish(branch, 26, 84);
        var lookup = lookup(300);
        jdbc.update(
                "UPDATE branches SET opening_time='10:00',closing_time='20:00',operational=false"
                        + " WHERE id=?",
                branch);
        generation.observe();
        assertThat(generation.status(branch))
                .containsEntry("published_id", version)
                .containsEntry("coverage_status", "BRANCH_CLOSED");
        assertThat(lookup.coversPublished(branch, 26, 84)).isTrue();
        assertThat(lookup.check(26., 84., null, branch, List.of()).candidates()).isEmpty();
        jdbc.update("UPDATE branches SET operational=true WHERE id=?", branch);
        generation.observe();
        assertThat(generation.status(branch))
                .containsEntry("published_id", version)
                .containsEntry("coverage_status", "ACTIVE");
        assertThat(lookup.check(26., 84., null, branch, List.of()).candidates()).hasSize(1);
    }

    @Test
    void upgradePreservesReviewedCoverageAndRejectsMovedOrigin() throws IOException {
        long branch = branch("Existing reviewed coverage", 26, 84);
        UUID published = publish(branch, 26, 84);
        long moved = branch("Existing moved coverage", 27, 85);
        UUID movedVersion = publish(moved, 27, 85);
        // Seed exact pre-V6 revisions, including branch hours and operation state.
        for (long id : List.of(branch, moved)) {
            String previousRevision =
                    jdbc.queryForObject(
                            """
SELECT concat_ws('|',b.latitude,b.longitude,b.active,b.operational,
                 coalesce(b.opening_time::text,'-'),coalesce(b.closing_time::text,'-'),?::text)
FROM branches b WHERE b.id=?
""",
                            String.class,
                            settings.revision(),
                            id);
            jdbc.update(
                    "UPDATE branch_zone_versions SET input_revision=? WHERE branch_id=?",
                    previousRevision,
                    id);
            jdbc.update(
                    "UPDATE branch_zone_jobs SET input_revision=? WHERE branch_id=?",
                    previousRevision,
                    id);
        }
        jdbc.update(
                "UPDATE branch_zones SET source='MANUAL_OVERRIDE' WHERE version_id=? AND tier=1",
                published);
        jdbc.update(
                """
INSERT INTO branch_zone_tiers(branch_id,tier,enabled,fee,min_order) VALUES (?,1,true,12.50,0)
ON CONFLICT (branch_id,tier) DO UPDATE SET fee=excluded.fee
""",
                branch);
        jdbc.update(
                """
UPDATE branch_zone_jobs SET state='RUNNING',claim=?,lease_until=now()+interval '4 minutes'
WHERE branch_id=?
""",
                UUID.randomUUID(),
                branch);
        jdbc.update("UPDATE branches SET operational=false WHERE id=?", branch);
        jdbc.update("UPDATE branches SET latitude=28 WHERE id=?", moved);
        jdbc.execute(
                new ClassPathResource("db/topology/V6__separate_geographic_coverage_revision.sql")
                        .getContentAsString(StandardCharsets.UTF_8));
        assertThat(generation.status(branch))
                .containsEntry("published_id", published)
                .containsEntry("state", "QUEUED");
        assertThat(
                        jdbc.queryForMap(
                                "SELECT claim,lease_until FROM branch_zone_jobs WHERE branch_id=?",
                                branch))
                .containsEntry("claim", null)
                .containsEntry("lease_until", null);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT source FROM branch_zones WHERE version_id=? AND tier=1",
                                String.class,
                                published))
                .isEqualTo("MANUAL_OVERRIDE");
        assertThat(currentTierBaseline(branch, 1).fee())
                .isEqualByComparingTo(new BigDecimal("12.50"));
        jdbc.update("UPDATE branches SET operational=true WHERE id=?", branch);
        assertThat(generation.status(branch)).containsEntry("coverage_status", "ACTIVE");
        assertThat(lookup(300).check(26., 84., null, branch, List.of()).candidates()).hasSize(1);
        assertThat(generation.status(moved))
                .containsEntry("published_id", movedVersion)
                .containsEntry("coverage_status", "UNVERIFIED");
        assertThat(lookup(300).check(27., 85., null, moved, List.of()).candidates()).isEmpty();
    }

    @Test
    void closedBranchRetainsGeographicContextButMovedBranchDoesNot() {
        long branch = branch("Closed branch", 26, 84);
        publish(branch, 26, 84);
        var lookup = lookup(300);
        jdbc.update("UPDATE branches SET operational=false WHERE id=?", branch);
        assertThat(lookup.coversPublished(branch, 26, 84)).isTrue();
        assertThat(lookup.check(26., 84., null, branch, List.of()).candidates()).isEmpty();
        jdbc.update("UPDATE branches SET latitude=27 WHERE id=?", branch);
        assertThat(lookup.coversPublished(branch, 26, 84)).isFalse();
    }

    @Test
    void switchbackCanRetainAnInactiveOperatingZone() {
        long branch = branch("Inactive operating zone", 26, 84);
        UUID version = publish(branch, 26, 84);
        long zone =
                jdbc.queryForObject(
                        """
INSERT INTO delivery_zones(branch_id,locality_key,postal_code,opens_at,closes_at,active)
VALUES (?,'test','274406','09:00','21:00',true) RETURNING id
""",
                        Long.class,
                        branch);
        generation.rollout(branch, true, 30, "owner", pricingRevision(branch), version, zone);
        jdbc.update("UPDATE delivery_zones SET active=false WHERE id=?", zone);
        generation.rollout(branch, false, 30, "owner", pricingRevision(branch), version, zone);
        assertThat(generation.status(branch))
                .containsEntry("mode", "SHADOW")
                .containsEntry("operating_zone_id", zone);
        assertThatThrownBy(
                        () ->
                                generation.rollout(
                                        branch,
                                        true,
                                        30,
                                        "owner",
                                        pricingRevision(branch),
                                        version,
                                        zone))
                .hasMessageContaining("Choose an active operating zone");
    }

    @Test
    void exteriorFallbackDoesNotFillAnUnreachableHole() {
        long branch = branch("Contour hole", 26, 84);
        var job = claim(branch);
        String outerWithHole =
                """
{"type":"Polygon","coordinates":[[[83.9,25.9],[84.1,25.9],[84.1,26.1],[83.9,26.1],[83.9,25.9]],
[[84.09,26.001],[84.091,26.001],[84.091,26.002],[84.09,26.002],[84.09,26.001]]]}
""";
        generation.finish(
                job,
                Map.of(1, square(26, 84, 0.05), 2, square(26, 84, 0.075), 3, outerWithHole),
                List.of());
        UUID draft = (UUID) generation.status(branch).get("draft_id");
        generation.publish(branch, new ZoneGenerationService.Publication(draft, false), "test");
        rollout(branch, true, 30, "test");
        assertThat(lookup(1200).check(26.0015, 84.0905, null, branch, List.of()).candidates())
                .isEmpty();
    }

    @Test
    void nearExteriorFallbackNeverOverridesManualBoundaries() {
        long branch = branch("Manual boundary", 26, 84);
        UUID version = publish(branch, 26, 84);
        UUID manual = generation.override(branch, 1, square(26, 84, 0.025), version, "test");
        generation.publish(branch, new ZoneGenerationService.Publication(manual, false), "test");
        assertThat(lookup(1200).check(26., 84.1005, null, branch, List.of()).candidates())
                .isEmpty();
    }

    @Test
    void checkoutUsesStrictestSkuTransitAndOnlySuggestsPickupWithTheCart() {
        long west = branch("Near pickup", 26, 84);
        long east = branch("Cart pickup", 26, 84.08);
        publish(west, 26, 84);
        publish(east, 26, 84.08);
        long category =
                jdbc.queryForObject(
                        "INSERT INTO categories (code,name) VALUES (?,?) RETURNING id",
                        Long.class,
                        "G48-" + UUID.randomUUID(),
                        "Transit scenario");
        long dry = product(category, "Dry sweets");
        long hot = product(category, "Hot snacks");
        for (long sku : List.of(dry, hot)) {
            jdbc.update(
                    "INSERT INTO branch_products(branch_id,product_id) VALUES (?,?)", east, sku);
        }
        jdbc.update(
                "INSERT INTO branch_zone_product_limits(branch_id,product_id,max_ride_mins) VALUES"
                        + " (?,?,30)",
                east,
                dry);
        var lookup = lookup(970);
        assertThat(lookup.check(26.06, 84.08, 30, east, List.of(dry)).status())
                .isEqualTo("COVERED");
        assertThat(lookup.check(26.06, 84.08, 30, east, List.of(dry, hot)).status())
                .isEqualTo("TRANSIT_LIMIT");
        assertThat(lookup.check(26.3, 84.0, 30, null, List.of(dry, hot)).pickup().branchId())
                .isEqualTo(east);
        jdbc.update("UPDATE branches SET operational=false WHERE id=?", east);
        generation.observe();
        assertThat(paired(west, east)).isFalse();
        assertThat(lookup.check(26.3, 84.0, 30, null, List.of(dry, hot)).pickup()).isNull();
    }

    @Test
    void cartPreparationUsesMaximumDishLeadPlusBranchAllowanceOnQuoteAndRevalidation() {
        long branch = branch("Preparation", 26, 84);
        publish(branch, 26, 84);
        long category =
                jdbc.queryForObject(
                        "INSERT INTO categories(code,name) VALUES (?,?) RETURNING id",
                        Long.class,
                        "G48-" + UUID.randomUUID(),
                        "Preparation");
        long first = product(category, "First");
        long second = product(category, "Second");
        for (long sku : List.of(first, second)) {
            long branchProduct =
                    jdbc.queryForObject(
                            "INSERT INTO branch_products(branch_id,product_id) VALUES (?,?)"
                                    + " RETURNING id",
                            Long.class,
                            branch,
                            sku);
            jdbc.update(
                    """
INSERT INTO branch_inventory_policies(branch_product_id,control_mode,inventory_unit,production_lead_minutes,created_at,updated_at)
VALUES (?,'DAILY_PRODUCTION','PIECE',?,now(),now())
""",
                    branchProduct,
                    sku == first ? 12 : 25);
        }
        var lookup = lookup(450);
        var base = lookup.check(26., 84., null, branch, List.of()).candidates().getFirst();
        var offer =
                lookup.check(26., 84., null, branch, List.of(first, second))
                        .candidates()
                        .getFirst();
        assertThat(offer.preparationMins()).isEqualTo(base.preparationMins() + 25);
        assertThat(offer.handlingMins()).isEqualTo(base.handlingMins());
        assertThat(lookup.revalidate(base, 26, 84, List.of(first, second))).isEqualTo(offer);
    }

    private long product(long category, String name) {
        return jdbc.queryForObject(
                "INSERT INTO products(code, category_id, name, base_price) VALUES (?,?,?,100)"
                        + " RETURNING id",
                Long.class,
                "G48-" + UUID.randomUUID(),
                category,
                name);
    }

    private ZoneLookupService lookup(Integer seconds) {
        var routing = mock(TopologyRouting.class);
        when(routing.deliveryRoute(any(), any()))
                .thenReturn(
                        new TopologyRouting.RouteAttempt(
                                seconds == null
                                        ? Optional.empty()
                                        : Optional.of(new TopologyRouting.Ride(seconds, 4000)),
                                false));
        return new ZoneLookupService(jdbc, settings, routing);
    }

    private long branch(String name, double latitude, double longitude) {
        return jdbc.queryForObject(
                """
                INSERT INTO branches(code,name,latitude,longitude) VALUES (?,?,?,?) RETURNING id
                """,
                Long.class,
                "G48-" + UUID.randomUUID(),
                name,
                latitude,
                longitude);
    }

    private ZoneGenerationService.Job claim(long branch) {
        generation.enqueue(branch, false, "test");
        jdbc.update("UPDATE branch_zone_jobs SET due_at=now() WHERE branch_id=?", branch);
        var claim = generation.claim();
        assertThat(claim).isNotNull();
        assertThat(claim.branch()).isEqualTo(branch);
        return claim;
    }

    private UUID publish(long branch, double latitude, double longitude) {
        var job = claim(branch);
        var pairs =
                generation.neighbors(job).stream()
                        .map(
                                candidate ->
                                        new ZoneGenerationService.Pair(
                                                candidate,
                                                candidate.metres() * 1.25,
                                                candidate.metres() > 12000 ? 1300.0 : 700.0))
                        .toList();
        generation.finish(job, contours(latitude, longitude), pairs);
        UUID draft = (UUID) generation.status(branch).get("draft_id");
        generation.publish(branch, new ZoneGenerationService.Publication(draft, false), "test");
        rollout(branch, true, 30, "test");
        return draft;
    }

    private boolean paired(long a, long b) {
        return Boolean.TRUE.equals(
                jdbc.queryForObject(
                        """
SELECT EXISTS (SELECT 1 FROM branch_pairs p JOIN branches a ON a.id=p.branch_a JOIN branches b ON b.id=p.branch_b WHERE branch_a=? AND branch_b=? AND paired AND a.active AND a.operational AND b.active AND b.operational)
""",
                        Boolean.class,
                        Math.min(a, b),
                        Math.max(a, b)));
    }

    private static Map<Integer, String> contours(double lat, double lng) {
        return Map.of(
                1, square(lat, lng, 0.05), 2, square(lat, lng, 0.075), 3, square(lat, lng, 0.10));
    }

    private static String square(double lat, double lng, double degrees) {
        double left = lng - degrees,
                right = lng + degrees,
                top = lat + degrees,
                bottom = lat - degrees;
        return String.format(
                Locale.ROOT,
                """
{"type":"Polygon","coordinates":[[[%.7f,%.7f],[%.7f,%.7f],[%.7f,%.7f],[%.7f,%.7f],[%.7f,%.7f]]]}
""",
                left,
                bottom,
                right,
                bottom,
                right,
                top,
                left,
                top,
                left,
                bottom);
    }
}
