package com.gokulsweets.restaurant.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.gokulsweets.restaurant.branch.Branch;
import com.gokulsweets.restaurant.branch.BranchRepository;
import com.gokulsweets.restaurant.branchproduct.BranchProduct;
import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.delivery.topology.ZoneLookupService;
import com.gokulsweets.restaurant.order.dto.CreateOrderItemRequest;
import com.gokulsweets.restaurant.order.service.OrderCalculationService;
import com.gokulsweets.restaurant.order.service.OrderValidationService;
import com.gokulsweets.restaurant.order.service.model.ValidatedOrderItem;
import com.gokulsweets.restaurant.product.Product;
import com.gokulsweets.restaurant.product.ProductSaleMode;
import com.gokulsweets.restaurant.tax.TaxCategory;

import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.math.BigDecimal;
import java.sql.Connection;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;

import javax.sql.DataSource;

class DeliveryOrderPreparationServiceTest {
    @Test
    void selectedWindowPricesValidatedWeightWithBranchOverrideAndTax() throws Exception {
        var flags = new EnhancementProperties();
        flags.setDeliveryRiderHolds(true);
        flags.setDeliveryAddressBoundaries(true);
        var capacity = mock(DeliveryCapacityService.class);
        var branches = mock(BranchRepository.class);
        var validation = mock(OrderValidationService.class);
        var calculation = new OrderCalculationService();
        var taxSetting = mock(com.gokulsweets.restaurant.tax.TaxCollectionSettings.class);
        when(taxSetting.enabled()).thenReturn(true, false);
        calculation.setTaxSettings(taxSetting);
        var economics =
                new DeliveryEconomicsService(
                        flags, java.time.Clock.system(java.time.ZoneId.of("Asia/Kolkata")));
        var dataSource = mock(DataSource.class);
        var connection = mock(Connection.class);
        when(dataSource.getConnection()).thenReturn(connection);
        var transactions = new DataSourceTransactionManager(dataSource);
        var proxyFactory = new ProxyFactory(validation);
        proxyFactory.setProxyTargetClass(true);
        var advice =
                new TransactionInterceptor(
                        transactions, new AnnotationTransactionAttributeSource());
        proxyFactory.addAdvice(advice);
        var transactionalValidation = (OrderValidationService) proxyFactory.getProxy();
        var service =
                new DeliveryOrderPreparationService(
                        flags,
                        capacity,
                        branches,
                        transactionalValidation,
                        calculation,
                        economics,
                        transactions);
        var branch = new Branch();
        branch.setId(7L);
        branch.setOnlinePaymentFeeEnabled(true);
        branch.setOnlinePaymentFeeRate(new BigDecimal("2.00"));
        branch.setOnlinePaymentFeeTaxRate(new BigDecimal("18.00"));
        var product = new Product();
        product.setId(8L);
        product.setBasePrice(new BigDecimal("1000.00"));
        var tax = new TaxCategory();
        tax.setCgstRate(new BigDecimal("2.50"));
        tax.setSgstRate(new BigDecimal("2.50"));
        product.setTaxCategory(tax);
        var branchProduct = new BranchProduct();
        branchProduct.setPriceOverride(new BigDecimal("800.00"));
        var item = new ValidatedOrderItem(product, branchProduct, ProductSaleMode.WEIGHT, 1, 500);
        var cart = List.of(new CreateOrderItemRequest(8L, null, 500));
        var date = LocalDate.of(2026, 10, 1);
        var request =
                new DeliveryCapacityService.QuoteRequest(
                        7L, "Hazratganj", "226001", date, cart, 26.85, 80.94);
        var window =
                new DeliveryCapacityService.Window(
                        25L, 15L, date, LocalTime.of(11, 0), LocalTime.of(12, 0), 2, 0, false);
        when(capacity.enabled()).thenReturn(true);
        when(capacity.quote(request))
                .thenReturn(
                        new DeliveryCapacityService.Quote(List.of(window), false, "Provisional"));
        when(branches.findByIdAndActiveTrue(7L)).thenReturn(Optional.of(branch));
        when(validation.validatePickupCart(7L, cart)).thenReturn(List.of(item));

        var prepared = service.prepare(request, 25L);

        assertThat(prepared.price().subtotal()).isEqualByComparingTo("400.00");
        assertThat(prepared.price().taxAmount()).isEqualByComparingTo("20.00");
        assertThat(prepared.price().priorityCharge()).isEqualByComparingTo("0.00");
        assertThat(prepared.price().totalAmount()).isEqualByComparingTo("428.40");
        assertThat(prepared.price().paymentFeeTax()).isEqualByComparingTo("1.28");
        verify(taxSetting, times(1)).enabled();
        assertThat(prepared.validated().pickupSlot()).isNull();
        assertThatThrownBy(() -> service.prepare(request, 26L)).hasMessageContaining("unavailable");
        verify(validation, times(1)).validatePickupCart(7L, cart);
        var quote = capacity.quote(request);
        var estimate = service.withPriceEstimate(request, quote);
        assertThat(estimate.priceStatus()).isEqualTo(DeliveryCapacityService.PriceStatus.AVAILABLE);
        assertThat(estimate.priceEstimate().subtotal()).isEqualByComparingTo("400.00");
        assertThat(estimate.priceEstimate().deliveryFee())
                .isEqualByComparingTo(prepared.economics().fee());
        verify(capacity, times(3)).quote(request);
        flags.setDeliveryEconomics(true);
        ReflectionTestUtils.setField(economics, "version", "test");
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
                        "minimumContribution"))
            ReflectionTestUtils.setField(economics, field, BigDecimal.ZERO);
        ReflectionTestUtils.setField(economics, "feeFloor", new BigDecimal("30"));
        ReflectionTestUtils.setField(economics, "feeCap", new BigDecimal("40"));
        var road =
                new ZoneLookupService.Offer(
                        7L,
                        "Branch",
                        java.util.UUID.randomUUID(),
                        1,
                        BigDecimal.TEN,
                        BigDecimal.ZERO,
                        20,
                        600,
                        10,
                        false);
        var routed =
                new DeliveryCapacityService.Quote(
                        List.of(window), false, "Provisional", List.of(), null, null, road);
        assertThat(service.withPriceEstimate(request, routed).priceEstimate().deliveryFee())
                .isEqualByComparingTo("30.00");
        when(capacity.quote(request)).thenReturn(routed);
        ReflectionTestUtils.setField(economics, "paymentRate", new BigDecimal("0.02"));
        var pricedDelivery = service.prepare(request, 25L);
        assertThat(pricedDelivery.economics().fee()).isEqualByComparingTo("30.00");
        assertThat(pricedDelivery.price().totalAmount().add(pricedDelivery.economics().fee()))
                .isEqualByComparingTo("438.60");
        assertThat(pricedDelivery.economics().paymentCost()).isEqualByComparingTo("8.77");
        ReflectionTestUtils.setField(economics, "feeCap", new BigDecimal("25"));
        var unavailable = service.withPriceEstimate(request, routed);
        assertThat(unavailable.priceEstimate()).isNull();
        assertThat(unavailable.priceStatus())
                .isEqualTo(DeliveryCapacityService.PriceStatus.DELIVERY_UNAVAILABLE);
        var minimumRoad =
                new ZoneLookupService.Offer(
                        7L,
                        "Branch",
                        java.util.UUID.randomUUID(),
                        1,
                        BigDecimal.TEN,
                        new BigDecimal("500"),
                        20,
                        600,
                        10,
                        false);
        var minimumQuote =
                new DeliveryCapacityService.Quote(
                        List.of(window), false, "Provisional", List.of(), null, null, minimumRoad);
        assertThat(service.withPriceEstimate(request, minimumQuote).priceStatus())
                .isEqualTo(DeliveryCapacityService.PriceStatus.MINIMUM_NOT_MET);
        // A REQUIRED validation proxy marks the advisory transaction rollback-only.
        // The caller must receive a safe outcome, not UnexpectedRollbackException.
        clearInvocations(connection);
        when(validation.validatePickupCart(7L, cart))
                .thenAnswer(
                        ignored -> {
                            assertThat(
                                            org.springframework.transaction.support
                                                    .TransactionSynchronizationManager
                                                    .isActualTransactionActive())
                                    .isTrue();
                            throw new IllegalArgumentException("Product no longer available");
                        });
        assertThat(service.withPriceEstimate(request, routed).priceStatus())
                .isEqualTo(DeliveryCapacityService.PriceStatus.CART_CHANGED);
        verify(connection).rollback();
        flags.setDeliveryRiderHolds(false);
        assertThat(service.withPriceEstimate(request, quote).priceEstimate()).isNull();
        assertThatThrownBy(() -> service.prepare(request, 25L)).hasMessageContaining("disabled");
    }
}
