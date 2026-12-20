package com.exchavion.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class OrderTest {

    private static final Instant TIMESTAMP = Instant.parse("2026-01-01T00:00:00Z");

    private Order limitOrder(long quantity) {
        return new Order("O1", "U1", "ABC", OrderSide.BUY, OrderType.LIMIT,
                new BigDecimal("100.00"), quantity, TIMESTAMP);
    }

    @Test
    void newOrderPreservesOriginalDetails() {
        Order order = limitOrder(100);

        assertEquals("O1", order.getOrderId());
        assertEquals("U1", order.getTraderId());
        assertEquals("ABC", order.getSymbol());
        assertEquals(OrderSide.BUY, order.getSide());
        assertEquals(OrderType.LIMIT, order.getType());
        assertEquals(new BigDecimal("100.00"), order.getPrice());
        assertEquals(TIMESTAMP, order.getTimestamp());
        assertEquals(100L, order.getQuantity());
        assertEquals(100L, order.getRemainingQuantity());
        assertEquals(0L, order.getFilledQuantity());
        assertEquals(OrderStatus.NEW, order.getStatus());
        assertTrue(order.isOpen());
    }

    @Test
    void marketOrderHasNoSpecifiedPrice() {
        Order order = new Order("O2", "U2", "ABC", OrderSide.SELL, OrderType.MARKET,
                null, 10, TIMESTAMP);

        assertNull(order.getPrice());
        assertEquals(OrderSide.SELL, order.getSide());
        assertEquals(OrderType.MARKET, order.getType());
    }

    @Test
    void partialFillUpdatesRemainingQuantityAndStatus() {
        Order order = limitOrder(100);

        order.fill(40);

        assertEquals(100L, order.getQuantity());
        assertEquals(60L, order.getRemainingQuantity());
        assertEquals(40L, order.getFilledQuantity());
        assertEquals(OrderStatus.PARTIALLY_FILLED, order.getStatus());
        assertTrue(order.isOpen());
    }

    @Test
    void fullFillClosesOrder() {
        Order order = limitOrder(100);

        order.fill(100);

        assertEquals(0L, order.getRemainingQuantity());
        assertEquals(100L, order.getFilledQuantity());
        assertEquals(OrderStatus.FILLED, order.getStatus());
        assertFalse(order.isOpen());
    }

    @Test
    void multipleFillsCanCompleteOrder() {
        Order order = limitOrder(100);
        order.fill(40);
        order.fill(30);
        order.fill(30);

        assertEquals(0L, order.getRemainingQuantity());
        assertEquals(100L, order.getFilledQuantity());
        assertEquals(OrderStatus.FILLED, order.getStatus());
    }

    @Test
    void cancellationClosesUnfilledOrder() {
        Order order = limitOrder(100);

        order.cancel();

        assertEquals(OrderStatus.CANCELLED, order.getStatus());
        assertEquals(100L, order.getRemainingQuantity());
        assertEquals(0L, order.getFilledQuantity());
        assertFalse(order.isOpen());
    }

    @Test
    void cancellationPreservesPriorExecution() {
        Order order = limitOrder(100);
        order.fill(40);

        order.cancel();

        assertEquals(OrderStatus.CANCELLED, order.getStatus());
        assertEquals(60L, order.getRemainingQuantity());
        assertEquals(40L, order.getFilledQuantity());
        assertFalse(order.isOpen());
    }

    @Test
    void overfillIsRejectedWithoutChangingState() {
        Order order = limitOrder(100);
        order.fill(60);

        assertThrows(IllegalArgumentException.class, () -> order.fill(50));

        assertEquals(40L, order.getRemainingQuantity());
        assertEquals(60L, order.getFilledQuantity());
        assertEquals(OrderStatus.PARTIALLY_FILLED, order.getStatus());
    }

    @Test
    void nonPositiveFillIsRejected() {
        Order order = limitOrder(100);

        assertThrows(IllegalArgumentException.class, () -> order.fill(0));
        assertThrows(IllegalArgumentException.class, () -> order.fill(-1));
        assertEquals(100L, order.getRemainingQuantity());
        assertEquals(OrderStatus.NEW, order.getStatus());
    }

    @Test
    void filledOrderCannotBeFilledOrCancelled() {
        Order order = limitOrder(100);
        order.fill(100);

        assertThrows(IllegalStateException.class, () -> order.fill(1));
        assertThrows(IllegalStateException.class, order::cancel);
        assertEquals(OrderStatus.FILLED, order.getStatus());
    }

    @Test
    void cancelledOrderCannotBeFilledOrCancelledAgain() {
        Order order = limitOrder(100);
        order.cancel();

        assertThrows(IllegalStateException.class, () -> order.fill(1));
        assertThrows(IllegalStateException.class, order::cancel);
        assertEquals(OrderStatus.CANCELLED, order.getStatus());
    }

    @Test
    void nonPositiveOrderQuantityIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> limitOrder(0));
        assertThrows(IllegalArgumentException.class, () -> limitOrder(-1));
    }

    @Test
    void limitOrderRequiresPositivePrice() {
        assertThrows(IllegalArgumentException.class, () -> new Order(
                "O1", "U1", "ABC", OrderSide.BUY, OrderType.LIMIT, null, 10, TIMESTAMP));
        assertThrows(IllegalArgumentException.class, () -> new Order(
                "O1", "U1", "ABC", OrderSide.BUY, OrderType.LIMIT, BigDecimal.ZERO, 10, TIMESTAMP));
        assertThrows(IllegalArgumentException.class, () -> new Order(
                "O1", "U1", "ABC", OrderSide.BUY, OrderType.LIMIT, new BigDecimal("-1"), 10, TIMESTAMP));
    }

    @Test
    void marketOrderRejectsSpecifiedPrice() {
        assertThrows(IllegalArgumentException.class, () -> new Order(
                "O1", "U1", "ABC", OrderSide.BUY, OrderType.MARKET, BigDecimal.ONE, 10, TIMESTAMP));
    }

    @Test
    void blankIdentifiersAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Order(
                "", "U1", "ABC", OrderSide.BUY, OrderType.MARKET, null, 10, TIMESTAMP));
        assertThrows(IllegalArgumentException.class, () -> new Order(
                "O1", " ", "ABC", OrderSide.BUY, OrderType.MARKET, null, 10, TIMESTAMP));
        assertThrows(IllegalArgumentException.class, () -> new Order(
                "O1", "U1", "", OrderSide.BUY, OrderType.MARKET, null, 10, TIMESTAMP));
    }

    @Test
    void missingRequiredFieldsAreRejected() {
        assertThrows(NullPointerException.class, () -> new Order(
                null, "U1", "ABC", OrderSide.BUY, OrderType.MARKET, null, 10, TIMESTAMP));
        assertThrows(NullPointerException.class, () -> new Order(
                "O1", null, "ABC", OrderSide.BUY, OrderType.MARKET, null, 10, TIMESTAMP));
        assertThrows(NullPointerException.class, () -> new Order(
                "O1", "U1", null, OrderSide.BUY, OrderType.MARKET, null, 10, TIMESTAMP));
        assertThrows(NullPointerException.class, () -> new Order(
                "O1", "U1", "ABC", null, OrderType.MARKET, null, 10, TIMESTAMP));
        assertThrows(NullPointerException.class, () -> new Order(
                "O1", "U1", "ABC", OrderSide.BUY, null, null, 10, TIMESTAMP));
        assertThrows(NullPointerException.class, () -> new Order(
                "O1", "U1", "ABC", OrderSide.BUY, OrderType.MARKET, null, 10, null));
    }
}
