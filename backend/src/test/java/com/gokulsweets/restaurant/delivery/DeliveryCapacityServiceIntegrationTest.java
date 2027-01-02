package com.gokulsweets.restaurant.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.gokulsweets.restaurant.branch.BranchRepository;
import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.delivery.topology.ZoneLookupService;
import com.gokulsweets.restaurant.order.dto.CreateOrderItemRequest;
import com.gokulsweets.restaurant.payment.enums.PaymentProviderType;
import com.gokulsweets.restaurant.payment.provider.phonepe.PhonePeProperties;
import com.gokulsweets.restaurant.payment.routing.PaymentRoutingService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

@SpringBootTest
@Transactional
class DeliveryCapacityServiceIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired BranchRepository branches;
    private static final Clock IST =
            Clock.fixed(Instant.parse("2026-09-27T18:35:00Z"), ZoneId.of("Asia/Kolkata"));
    private static final LocalDate TODAY = LocalDate.of(2026, 9, 28);

    @Test
    void exactAreaProductPauseAndCapacityDetermineProvisionalWindowsOnly() {
        var flags = flags();
        var zones = new DeliveryZoneService(flags, jdbc, branches);
        var stock = mock(DeliveryStockCheck.class);
        when(stock.forQuote(anyLong(), any(), anyList(), anyLong()))
                .thenReturn(
                        new DeliveryStockCheck.QuoteStock(
                                new DeliveryStockCheck.Check(true, null), (start, end) -> true));
        var boundaries = mock(DeliveryBoundaryService.class);
        var service =
                new DeliveryCapacityService(
                        flags,
                        zones,
                        jdbc,
                        IST,
                        stock,
                        boundaries,
                        mock(PaymentRoutingService.class),
                        new PhonePeProperties(),
                        new DeliveryEconomicsService(flags, IST));
        var key = UUID.randomUUID().toString().substring(0, 8);
        Long branch =
                jdbc.queryForObject(
                        "INSERT INTO branches(code,name,opening_time,closing_time)"
                                + " VALUES (?,?,'09:00','21:00') RETURNING id",
                        Long.class,
                        "DWC-" + key,
                        "Delivery " + key);
        Long category =
                jdbc.queryForObject(
                        "INSERT INTO categories (code, name) VALUES (?, ?) RETURNING id",
                        Long.class,
                        "DWC-C-" + key,
                        "Category " + key);
        Long product =
                jdbc.queryForObject(
                        "INSERT INTO products (code, category_id, name, base_price) VALUES (?, ?,"
                                + " ?, 100) RETURNING id",
                        Long.class,
                        "DWC-P-" + key,
                        category,
                        "Product " + key);
        jdbc.update(
                "INSERT INTO branch_products (branch_id, product_id) VALUES (?, ?)",
                branch,
                product);
        var zoneRequest =
                new DeliveryZoneService.Configuration(
                        "Hazratganj",
                        "226001",
                        LocalTime.of(10, 0),
                        LocalTime.of(20, 0),
                        true,
                        false,
                        List.of(product));
        var zone = zones.configure(branch, zoneRequest);
        var window =
                service.configure(
                        branch,
                        zone.id(),
                        new DeliveryCapacityService.WindowConfiguration(
                                TODAY, LocalTime.of(10, 0), LocalTime.of(11, 0), 2, false));
        var items = List.of(new CreateOrderItemRequest(product, 1, null));
        var quote =
                new DeliveryCapacityService.QuoteRequest(
                        branch, " HAZRATGANJ ", "226001", TODAY, items);

        assertThat(service.quote(quote).provisionalWindows())
                .singleElement()
                .extracting(DeliveryCapacityService.Window::id)
                .isEqualTo(window.id());
        assertThat(service.quote(quote).orderable()).isFalse();
        assertThat(service.quote(quote).paymentDeadlines().get(window.id()))
                .isBefore(TODAY.atTime(10, 0))
                .isAfter(TODAY.atTime(9, 59));
        var location = new DeliveryCapacityService.LocationRequest(branch, "226001", 26.85, 80.94);
        assertThat(service.locationAvailability(location).covered()).isFalse();
        when(boundaries.containsReviewed(zone.id(), 26.85, 80.94)).thenReturn(true);
        assertThat(service.locationAvailability(location))
                .isEqualTo(
                        new DeliveryCapacityService.LocationAvailability(
                                true, false, false, "CLOSED"));
        // A reviewed location is distinct from an open window; this fixed clock is before opening.
        var openService =
                new DeliveryCapacityService(
                        flags,
                        zones,
                        jdbc,
                        Clock.fixed(
                                Instant.parse("2026-09-28T04:15:00Z"), ZoneId.of("Asia/Kolkata")),
                        stock,
                        boundaries,
                        mock(PaymentRoutingService.class),
                        new PhonePeProperties(),
                        new DeliveryEconomicsService(flags, IST));
        // 09:45 is still outside zone hours.
        assertThat(openService.locationAvailability(location).availableNow()).isFalse();
        var laterWindow =
                service.configure(
                        branch,
                        zone.id(),
                        new DeliveryCapacityService.WindowConfiguration(
                                TODAY, LocalTime.of(11, 0), LocalTime.of(12, 0), 2, false));
        var duringService =
                new DeliveryCapacityService(
                        flags,
                        zones,
                        jdbc,
                        Clock.fixed(
                                Instant.parse("2026-09-28T05:00:00Z"), ZoneId.of("Asia/Kolkata")),
                        stock,
                        boundaries,
                        mock(PaymentRoutingService.class),
                        new PhonePeProperties(),
                        new DeliveryEconomicsService(flags, IST));
        assertThat(duringService.locationAvailability(location).availableNow()).isTrue();
        var roadLookup = mock(ZoneLookupService.class);
        ReflectionTestUtils.setField(duringService, "topology", roadLookup);
        when(roadLookup.pilot(branch)).thenReturn(true);
        when(roadLookup.operatingZone(branch)).thenReturn(null);
        jdbc.update("UPDATE branches SET operational=false WHERE id=?", branch);
        assertThat(duringService.locationAvailability(location))
                .isEqualTo(
                        new DeliveryCapacityService.LocationAvailability(
                                true, false, false, "CLOSED"));
        jdbc.update("UPDATE branches SET operational=true WHERE id=?", branch);
        jdbc.update("UPDATE delivery_zones SET rider_paused=true WHERE id=?", zone.id());
        assertThat(duringService.locationAvailability(location))
                .isEqualTo(
                        new DeliveryCapacityService.LocationAvailability(
                                true, false, false, "PAUSED"));
        verify(roadLookup, never()).check(26.85, 80.94, null, branch, List.of());
        jdbc.update("UPDATE delivery_zones SET rider_paused=false WHERE id=?", zone.id());
        when(roadLookup.check(26.85, 80.94, null, branch, List.of()))
                .thenReturn(new ZoneLookupService.Result("UNVERIFIED_COVERAGE", List.of(), null));
        assertThatThrownBy(() -> duringService.locationAvailability(location))
                .hasMessageContaining("Could not verify delivery coverage");
        var strictRoad =
                new ZoneLookupService.Offer(
                        branch,
                        "Delivery branch",
                        UUID.randomUUID(),
                        1,
                        new BigDecimal("50"),
                        BigDecimal.ZERO,
                        30,
                        60,
                        0,
                        false);
        when(roadLookup.check(26.85, 80.94, null, branch, List.of()))
                .thenReturn(new ZoneLookupService.Result("AVAILABLE", List.of(strictRoad), null));
        var pricingCart =
                new DeliveryCapacityService.QuoteRequest(
                        branch, "Hazratganj", "226001", TODAY, items, 26.85, 80.94);
        assertThat(duringService.locationAvailability(location).reason())
                .isEqualTo("PRICING_UNAVAILABLE");
        assertThat(duringService.menuPreview(pricingCart, null).availableProductIds()).isEmpty();
        flags.setDeliveryEconomics(true);
        var economics =
                (DeliveryEconomicsService) ReflectionTestUtils.getField(duringService, "economics");
        ReflectionTestUtils.setField(economics, "version", "fixture");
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
                        "minimumContribution"))
            ReflectionTestUtils.setField(economics, field, BigDecimal.ZERO);
        ReflectionTestUtils.setField(economics, "feeCap", new BigDecimal("40"));
        assertThat(duringService.locationAvailability(location).reason())
                .isEqualTo("PRICING_UNAVAILABLE");
        assertThat(duringService.menuPreview(pricingCart, null).availableProductIds()).isEmpty();
        var fixedRoad =
                new ZoneLookupService.Offer(
                        branch,
                        "Delivery branch",
                        strictRoad.version(),
                        1,
                        new BigDecimal("50"),
                        BigDecimal.ZERO,
                        30,
                        60,
                        0,
                        false,
                        0,
                        true);
        when(roadLookup.check(26.85, 80.94, null, branch, List.of()))
                .thenReturn(new ZoneLookupService.Result("AVAILABLE", List.of(fixedRoad), null));
        when(roadLookup.revalidate(
                        any(),
                        org.mockito.ArgumentMatchers.anyDouble(),
                        org.mockito.ArgumentMatchers.anyDouble(),
                        anyList()))
                .thenReturn(fixedRoad);
        assertThat(duringService.locationAvailability(location).reason())
                .isNotEqualTo("PRICING_UNAVAILABLE");
        var wrongPostal =
                new DeliveryCapacityService.LocationRequest(branch, "226002", 26.85, 80.94);
        assertThat(duringService.locationAvailability(wrongPostal).covered()).isTrue();
        when(boundaries.containsReviewed(zone.id(), 26.85, 80.94)).thenReturn(false);
        assertThat(duringService.locationAvailability(wrongPostal).reason())
                .isEqualTo("ZONE_SETUP_REQUIRED");
        when(roadLookup.operatingZone(branch)).thenReturn(zone.id());
        assertThat(duringService.locationAvailability(wrongPostal).availableNow()).isTrue();
        var linkedCart =
                new DeliveryCapacityService.QuoteRequest(
                        branch, "Hazratganj", "226002", TODAY, items, 26.85, 80.94);
        when(roadLookup.check(
                        26.85,
                        80.94,
                        null,
                        branch,
                        items.stream().map(CreateOrderItemRequest::productId).distinct().toList()))
                .thenReturn(new ZoneLookupService.Result("AVAILABLE", List.of(fixedRoad), null));
        assertThat(duringService.quote(linkedCart).provisionalWindows()).isNotEmpty();
        jdbc.update("UPDATE delivery_zones SET rider_paused=true WHERE id=?", zone.id());
        when(roadLookup.coversPublished(branch, 26.85, 80.94)).thenReturn(true);
        assertThat(duringService.locationAvailability(wrongPostal).reason()).isEqualTo("PAUSED");
        jdbc.update("UPDATE delivery_zones SET rider_paused=false WHERE id=?", zone.id());
        when(roadLookup.check(26.85, 80.94, null, branch, List.of()))
                .thenReturn(new ZoneLookupService.Result("OUTSIDE_DELIVERY_ZONE", List.of(), null));
        assertThat(duringService.locationAvailability(wrongPostal).covered()).isFalse();
        when(roadLookup.operatingZone(branch)).thenReturn(null);
        when(boundaries.containsReviewed(zone.id(), 26.85, 80.94)).thenReturn(true);
        flags.setDeliveryEconomics(false);
        ReflectionTestUtils.setField(duringService, "topology", null);
        // A scheduled request can be checked before today's delivery hours open.
        var scheduledLocation =
                new DeliveryCapacityService.LocationRequest(
                        branch, "226001", 26.85, 80.94, TODAY, LocalTime.of(11, 30));
        assertThat(openService.locationAvailability(scheduledLocation).availableNow()).isTrue();
        // Modern cart, menu preview and location admission must agree at 09:45, even
        // when the branch is open and the 10:00 zone window still has stock and capacity.
        flags.setDeliveryAddressBoundaries(true);
        flags.setFuturisticStorefrontV2(true);
        var currentCart =
                new DeliveryCapacityService.QuoteRequest(
                        branch, "Hazratganj", "226001", TODAY, items, 26.85, 80.94);
        assertThat(openService.quote(currentCart).provisionalWindows()).isEmpty();
        assertThat(openService.quote(currentCart).notice()).contains("currently closed");
        assertThat(openService.menuPreview(currentCart, null).availableProductIds()).isEmpty();
        var scheduledCart =
                new DeliveryCapacityService.QuoteRequest(
                        branch,
                        "Hazratganj",
                        "226001",
                        TODAY,
                        items,
                        26.85,
                        80.94,
                        LocalTime.of(11, 30));
        assertThat(openService.quote(scheduledCart).provisionalWindows()).isNotEmpty();
        assertThat(
                        openService
                                .menuPreview(scheduledCart, LocalTime.of(11, 30))
                                .availableProductIds())
                .containsExactly(product);
        assertThat(duringService.quote(currentCart).provisionalWindows()).isNotEmpty();
        flags.setDeliveryAddressBoundaries(false);
        flags.setFuturisticStorefrontV2(false);
        assertThat(
                        openService
                                .locationAvailability(
                                        new DeliveryCapacityService.LocationRequest(
                                                branch,
                                                "226001",
                                                26.85,
                                                80.94,
                                                TODAY,
                                                LocalTime.of(12, 30)))
                                .availableNow())
                .isFalse();
        var pausedZone =
                zones.configure(
                        branch,
                        new DeliveryZoneService.Configuration(
                                "Other area",
                                "226001",
                                LocalTime.of(10, 0),
                                LocalTime.of(20, 0),
                                true,
                                true,
                                List.of(product)));
        when(boundaries.containsReviewed(pausedZone.id(), 26.85, 80.94)).thenReturn(true);
        assertThat(duringService.locationAvailability(location).availableNow()).isTrue();
        when(stock.forQuote(anyLong(), any(), anyList(), anyLong()))
                .thenReturn(
                        new DeliveryStockCheck.QuoteStock(
                                new DeliveryStockCheck.Check(false, "No stock"),
                                (start, end) -> false));
        assertThat(duringService.locationAvailability(location))
                .isEqualTo(new DeliveryCapacityService.LocationAvailability(true, false));
        flags.setDeliveryAddressBoundaries(true);
        flags.setFuturisticStorefrontV2(true);
        when(stock.forQuote(anyLong(), any(), anyList(), anyLong()))
                .thenReturn(
                        new DeliveryStockCheck.QuoteStock(
                                new DeliveryStockCheck.Check(true, null),
                                (start, end) -> true,
                                TODAY.atTime(11, 0),
                                0,
                                (from, until) -> List.of()));
        assertThat(duringService.locationAvailability(location))
                .isEqualTo(new DeliveryCapacityService.LocationAvailability(true, false));
        flags.setDeliveryAddressBoundaries(false);
        flags.setFuturisticStorefrontV2(false);
        when(stock.forQuote(anyLong(), any(), anyList(), anyLong()))
                .thenReturn(
                        new DeliveryStockCheck.QuoteStock(
                                new DeliveryStockCheck.Check(true, null), (start, end) -> true));
        jdbc.update("DELETE FROM delivery_zones WHERE id=?", pausedZone.id());
        jdbc.update("DELETE FROM delivery_capacity_windows WHERE id=?", laterWindow.id());
        when(boundaries.containsReviewed(zone.id(), 26.85, 80.94)).thenReturn(false);

        assertThat(service.menuPreview(quote, null).availableProductIds()).containsExactly(product);
        assertThat(service.menuPreview(quote, LocalTime.of(10, 30)).availableProductIds())
                .containsExactly(product);
        assertThat(service.menuPreview(quote, LocalTime.of(11, 0)).availableProductIds()).isEmpty();
        when(stock.forQuote(anyLong(), any(), anyList(), anyLong()))
                .thenReturn(
                        new DeliveryStockCheck.QuoteStock(
                                new DeliveryStockCheck.Check(true, null),
                                (start, end) -> true,
                                TODAY.atTime(10, 42)));
        assertThat(service.quote(quote).provisionalWindows())
                .singleElement()
                .extracting(DeliveryCapacityService.Window::earliestArrivalAt)
                .isEqualTo(TODAY.atTime(10, 42));
        assertThat(service.menuPreview(quote, LocalTime.of(10, 30)).availableProductIds())
                .isEmpty();
        assertThat(service.menuPreview(quote, LocalTime.of(10, 45)).availableProductIds())
                .containsExactly(product);
        var early =
                new DeliveryCapacityService.QuoteRequest(
                        branch,
                        "Hazratganj",
                        "226001",
                        TODAY,
                        items,
                        null,
                        null,
                        LocalTime.of(10, 30));
        assertThat(service.quote(early).provisionalWindows()).isEmpty();
        flags.setDeliveryDispatchPilot(true);
        var withoutRider = service.quote(quote);
        assertThat(withoutRider.provisionalWindows()).isEmpty();
        assertThat(withoutRider.notice()).contains("No rider is available");
        assertThat(service.menuPreview(quote, null).availableProductIds()).isEmpty();
        long rider =
                jdbc.queryForObject(
                        "INSERT INTO delivery_pilot_riders(branch_id,display_name) VALUES (?,?)"
                                + " RETURNING id",
                        Long.class,
                        branch,
                        "Capacity rider");
        jdbc.update(
                "INSERT INTO delivery_rider_availability(rider_id,window_id,available)"
                        + " VALUES (?,?,true)",
                rider,
                window.id());
        assertThat(service.quote(quote).provisionalWindows()).hasSize(1);
        flags.setDeliveryDispatchPilot(false);
        flags.setDeliveryAddressBoundaries(true);
        assertThat(service.quote(quote).provisionalWindows()).isEmpty();
        when(boundaries.containsReviewed(zone.id(), 26.85, 80.94)).thenReturn(true);
        var pinned =
                new DeliveryCapacityService.QuoteRequest(
                        branch, "HAZRATGANJ", "226001", TODAY, items, 26.85, 80.94);
        assertThat(service.quote(pinned).provisionalWindows()).hasSize(1);
        var nearby =
                new DeliveryCapacityService.QuoteRequest(
                        branch, "Nearby hamlet", "226001", TODAY, items, 26.85, 80.94);
        var wrongPinnedPostal =
                new DeliveryCapacityService.QuoteRequest(
                        branch, "Nearby hamlet", "226002", TODAY, items, 26.85, 80.94);
        assertThat(service.quote(nearby).provisionalWindows()).hasSize(1);
        assertThat(service.quote(wrongPinnedPostal).provisionalWindows()).isEmpty();
        var road =
                new ZoneLookupService.Offer(
                        branch,
                        "Delivery branch",
                        UUID.randomUUID(),
                        1,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        30,
                        60,
                        0,
                        false);
        assertThat(service.quote(pinned, road).provisionalWindows()).hasSize(1);
        when(stock.forQuote(anyLong(), any(), anyList(), anyLong()))
                .thenReturn(
                        new DeliveryStockCheck.QuoteStock(
                                new DeliveryStockCheck.Check(true, null),
                                (start, end) -> false,
                                TODAY.atTime(10, 25),
                                5 * 60,
                                (from, until) ->
                                        List.of(
                                                new DeliveryTiming.Interval(
                                                        TODAY.atTime(10, 15),
                                                        TODAY.atTime(10, 55)))));
        var midWindow =
                new DeliveryCapacityService(
                        flags,
                        zones,
                        jdbc,
                        Clock.fixed(
                                TODAY.atTime(10, 20).atZone(IST.getZone()).toInstant(),
                                IST.getZone()),
                        stock,
                        boundaries,
                        mock(PaymentRoutingService.class),
                        new PhonePeProperties(),
                        new DeliveryEconomicsService(flags, IST));
        var planned = midWindow.quote(pinned, road).provisionalWindows().getFirst();
        assertThat(planned.id()).isEqualTo(window.id());
        assertThat(planned.earliestArrivalAt()).isAfterOrEqualTo(TODAY.atTime(10, 26));
        assertThat(planned.endsAt()).isEqualTo(LocalTime.of(10, 55));
        assertThat(DeliveryCapacityService.latestPaymentAt(planned, road))
                .isEqualTo(TODAY.atTime(10, 49));
        when(stock.forQuote(anyLong(), any(), anyList(), anyLong()))
                .thenReturn(
                        new DeliveryStockCheck.QuoteStock(
                                new DeliveryStockCheck.Check(true, null),
                                (start, end) -> false,
                                TODAY.atTime(10, 35),
                                5 * 60,
                                (from, until) ->
                                        List.of(
                                                new DeliveryTiming.Interval(
                                                        TODAY.atTime(10, 30),
                                                        TODAY.atTime(10, 55)))));
        assertThat(midWindow.quote(pinned, road).provisionalWindows()).isEmpty();
        var later =
                new DeliveryCapacityService.QuoteRequest(
                        branch,
                        "HAZRATGANJ",
                        "226001",
                        TODAY,
                        items,
                        26.85,
                        80.94,
                        LocalTime.of(10, 45));
        assertThat(midWindow.quote(later, road).provisionalWindows()).hasSize(1);
        when(stock.forQuote(anyLong(), any(), anyList(), anyLong()))
                .thenReturn(
                        new DeliveryStockCheck.QuoteStock(
                                new DeliveryStockCheck.Check(true, null),
                                (start, end) -> true,
                                TODAY.atTime(10, 42)));
        var longRoute =
                new ZoneLookupService.Offer(
                        branch,
                        "Delivery branch",
                        UUID.randomUUID(),
                        1,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        30,
                        20 * 60L,
                        45,
                        false);
        var routing = mock(PaymentRoutingService.class);
        when(routing.activeProvider()).thenReturn(PaymentProviderType.PHONEPE);
        var phonePe = new PhonePeProperties();
        var cutoff = TODAY.atTime(9, 55).atZone(IST.getZone()).toInstant();
        var payable = cutoff.minusSeconds(phonePe.minimumCheckoutSeconds() + 60);
        var atCutoff =
                new DeliveryCapacityService(
                        flags,
                        zones,
                        jdbc,
                        Clock.fixed(payable, IST.getZone()),
                        stock,
                        boundaries,
                        routing,
                        phonePe,
                        new DeliveryEconomicsService(flags, IST));
        assertThat(atCutoff.quote(pinned, longRoute).provisionalWindows()).hasSize(1);
        var tooLate =
                new DeliveryCapacityService(
                        flags,
                        zones,
                        jdbc,
                        Clock.fixed(payable.plusMillis(1), IST.getZone()),
                        stock,
                        boundaries,
                        routing,
                        phonePe,
                        new DeliveryEconomicsService(flags, IST));
        assertThat(tooLate.quote(pinned, longRoute).provisionalWindows()).isEmpty();
        assertThat(tooLate.quote(pinned, longRoute).notice()).contains("too late to pay");
        when(boundaries.containsReviewed(zone.id(), 26.85, 80.94)).thenReturn(false);
        assertThat(service.quote(pinned, road).provisionalWindows()).isEmpty();
        flags.setDeliveryAddressBoundaries(false);
        assertThat(service.quote(pinned, road).provisionalWindows()).isEmpty();
        when(boundaries.containsReviewed(zone.id(), 26.85, 80.94)).thenReturn(true);
        assertThat(service.quote(pinned, road).provisionalWindows()).hasSize(1);
        when(boundaries.containsReviewed(zone.id(), 26.85, 80.94)).thenReturn(false);
        flags.setDeliveryAddressBoundaries(true);
        var otherZone =
                zones.configure(
                        branch,
                        new DeliveryZoneService.Configuration(
                                "Other locality",
                                "226001",
                                LocalTime.of(10, 0),
                                LocalTime.of(20, 0),
                                true,
                                false,
                                List.of(product)));
        var otherWindow =
                service.configure(
                        branch,
                        otherZone.id(),
                        new DeliveryCapacityService.WindowConfiguration(
                                TODAY, LocalTime.of(10, 0), LocalTime.of(11, 0), 2, false));
        when(boundaries.containsReviewed(otherZone.id(), 26.85, 80.94)).thenReturn(true);
        assertThat(service.quote(pinned, road).provisionalWindows())
                .extracting(DeliveryCapacityService.Window::id)
                .containsExactly(otherWindow.id());
        when(boundaries.containsReviewed(zone.id(), 26.85, 80.94)).thenReturn(true);
        assertThat(service.quote(pinned, road).provisionalWindows()).isEmpty();
        flags.setDeliveryAddressBoundaries(false);
        jdbc.update("UPDATE branches SET opening_time=NULL, closing_time=NULL WHERE id=?", branch);
        assertThat(service.quote(quote).provisionalWindows()).isEmpty();
        assertThatThrownBy(
                        () ->
                                service.configure(
                                        branch,
                                        zone.id(),
                                        new DeliveryCapacityService.WindowConfiguration(
                                                TODAY,
                                                LocalTime.of(10, 0),
                                                LocalTime.of(11, 0),
                                                2,
                                                false)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("branch business hours");
        assertThat(
                        service.configure(
                                        branch,
                                        zone.id(),
                                        new DeliveryCapacityService.WindowConfiguration(
                                                TODAY,
                                                LocalTime.of(10, 0),
                                                LocalTime.of(11, 0),
                                                2,
                                                true))
                                .paused())
                .isTrue();
        jdbc.update(
                "UPDATE branches SET opening_time='09:00', closing_time='21:00' WHERE id=?",
                branch);
        jdbc.update("UPDATE delivery_capacity_windows SET paused=false WHERE id=?", window.id());
        jdbc.update("UPDATE branches SET closing_time='10:30' WHERE id=?", branch);
        assertThat(service.quote(quote).provisionalWindows()).isEmpty();
        assertThat(service.quote(quote).notice()).contains("No open delivery times");
        assertThatThrownBy(
                        () ->
                                service.configure(
                                        branch,
                                        zone.id(),
                                        new DeliveryCapacityService.WindowConfiguration(
                                                TODAY,
                                                LocalTime.of(11, 0),
                                                LocalTime.NOON,
                                                1,
                                                false)))
                .isInstanceOf(IllegalArgumentException.class);
        jdbc.update("UPDATE branches SET closing_time='21:00' WHERE id=?", branch);
        when(stock.forQuote(anyLong(), any(), anyList(), anyLong()))
                .thenReturn(
                        new DeliveryStockCheck.QuoteStock(
                                new DeliveryStockCheck.Check(true, null), (start, end) -> false));
        assertThat(service.quote(quote).provisionalWindows()).isEmpty();
        assertThat(service.quote(quote).notice()).contains("Your items cannot be prepared");
        when(stock.forQuote(anyLong(), any(), anyList(), anyLong()))
                .thenReturn(
                        new DeliveryStockCheck.QuoteStock(
                                new DeliveryStockCheck.Check(false, "Insufficient stock."),
                                (start, end) -> false));
        assertThat(service.quote(quote).provisionalWindows()).isEmpty();
        when(stock.forQuote(anyLong(), any(), anyList(), anyLong()))
                .thenReturn(
                        new DeliveryStockCheck.QuoteStock(
                                new DeliveryStockCheck.Check(true, null), (start, end) -> true));
        assertThat(
                        service.quote(
                                        new DeliveryCapacityService.QuoteRequest(
                                                branch, "Hazratganj", "226002", TODAY, items))
                                .provisionalWindows())
                .isEmpty();
        assertThat(
                        service.quote(
                                        new DeliveryCapacityService.QuoteRequest(
                                                branch, "Nearby hamlet", "226001", TODAY, items))
                                .provisionalWindows())
                .isEmpty();

        jdbc.update(
                "UPDATE delivery_capacity_windows SET reserved_count = rider_capacity WHERE id = ?",
                window.id());
        assertThat(service.quote(quote).provisionalWindows()).isEmpty();
        assertThatThrownBy(
                        () ->
                                service.configure(
                                        branch,
                                        zone.id(),
                                        new DeliveryCapacityService.WindowConfiguration(
                                                TODAY,
                                                LocalTime.of(10, 0),
                                                LocalTime.of(11, 0),
                                                1,
                                                false)))
                .isInstanceOf(IllegalArgumentException.class);
        jdbc.update(
                "UPDATE delivery_capacity_windows SET reserved_count = 0, paused = true WHERE id ="
                        + " ?",
                window.id());
        assertThat(service.quote(quote).provisionalWindows()).isEmpty();
        jdbc.update(
                "UPDATE delivery_capacity_windows SET paused = false WHERE id = ?", window.id());
        zones.configure(
                branch,
                new DeliveryZoneService.Configuration(
                        "Hazratganj",
                        "226001",
                        LocalTime.of(10, 0),
                        LocalTime.of(20, 0),
                        true,
                        true,
                        List.of(product),
                        zones.list(branch).getFirst().revision()));
        assertThat(service.quote(quote).provisionalWindows()).isEmpty();
    }

    @Test
    void missingFlagsAndIstBoundaryFailClosed() {
        var flags = flags();
        var zones = new DeliveryZoneService(flags, jdbc, branches);
        var service =
                new DeliveryCapacityService(
                        flags,
                        zones,
                        jdbc,
                        IST,
                        mock(DeliveryStockCheck.class),
                        mock(DeliveryBoundaryService.class),
                        mock(PaymentRoutingService.class),
                        new PhonePeProperties(),
                        new DeliveryEconomicsService(flags, IST));
        var request =
                new DeliveryCapacityService.QuoteRequest(
                        1,
                        "Hazratganj",
                        "226001",
                        TODAY.minusDays(1),
                        List.of(new CreateOrderItemRequest(1L, 1, null)));
        assertThat(service.quote(request).provisionalWindows()).isEmpty();
        flags.setDeliveryCapacity(false);
        assertThatThrownBy(() -> service.quote(request))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }

    @Test
    void futureWindowNeedsPlannedProductionFlagAndWindowSpecificApproval() {
        var flags = flags();
        var zones = new DeliveryZoneService(flags, jdbc, branches);
        var stock = mock(DeliveryStockCheck.class);
        var service =
                new DeliveryCapacityService(
                        flags,
                        zones,
                        jdbc,
                        IST,
                        stock,
                        mock(DeliveryBoundaryService.class),
                        mock(PaymentRoutingService.class),
                        new PhonePeProperties(),
                        new DeliveryEconomicsService(flags, IST));
        var key = UUID.randomUUID().toString().substring(0, 8);
        Long branch =
                jdbc.queryForObject(
                        "INSERT INTO branches(code,name,opening_time,closing_time)"
                                + " VALUES (?,?,'09:00','21:00') RETURNING id",
                        Long.class,
                        "PDC-" + key,
                        "Delivery " + key);
        Long category =
                jdbc.queryForObject(
                        "INSERT INTO categories(code, name) VALUES (?, ?) RETURNING id",
                        Long.class,
                        "PDC-C-" + key,
                        "Category " + key);
        Long product =
                jdbc.queryForObject(
                        "INSERT INTO products(code, category_id, name, base_price) VALUES (?, ?, ?,"
                                + " 100) RETURNING id",
                        Long.class,
                        "PDC-P-" + key,
                        category,
                        "Product " + key);
        jdbc.update(
                "INSERT INTO branch_products(branch_id, product_id) VALUES (?, ?)",
                branch,
                product);
        var zone =
                zones.configure(
                        branch,
                        new DeliveryZoneService.Configuration(
                                "Hazratganj",
                                "226001",
                                LocalTime.of(10, 0),
                                LocalTime.of(20, 0),
                                true,
                                false,
                                List.of(product)));
        var date = TODAY.plusDays(1);
        var early =
                service.configure(
                        branch,
                        zone.id(),
                        new DeliveryCapacityService.WindowConfiguration(
                                date, LocalTime.of(10, 0), LocalTime.of(11, 0), 1, false));
        var late =
                service.configure(
                        branch,
                        zone.id(),
                        new DeliveryCapacityService.WindowConfiguration(
                                date, LocalTime.of(12, 0), LocalTime.of(13, 0), 1, false));
        var items = List.of(new CreateOrderItemRequest(product, 1, null));
        var quote =
                new DeliveryCapacityService.QuoteRequest(
                        branch, "Hazratganj", "226001", date, items);
        assertThat(service.quote(quote).provisionalWindows()).isEmpty();
        verifyNoInteractions(stock);
        flags.setPlannedDeliveryProduction(true);
        when(stock.forQuote(branch, date, items, 0L))
                .thenReturn(
                        new DeliveryStockCheck.QuoteStock(
                                new DeliveryStockCheck.Check(true, null),
                                (start, end) -> start.equals(late.startsAt())));
        assertThat(service.quote(quote).provisionalWindows())
                .extracting(DeliveryCapacityService.Window::id)
                .containsExactly(late.id());
    }

    private static EnhancementProperties flags() {
        var flags = new EnhancementProperties();
        flags.setCustomerOtpIdentity(true);
        flags.setCustomerConsentControls(true);
        flags.setDeliveryLocalityCheck(true);
        flags.setDeliveryZones(true);
        flags.setDeliveryCapacity(true);
        return flags;
    }
}
