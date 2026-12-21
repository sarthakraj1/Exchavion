package com.exchavion.model;

import com.exchavion.engine.MatchingEngine;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import static com.exchavion.model.OrderSide.BUY;
import static com.exchavion.model.OrderSide.SELL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PaperAccountTest {
    private static final Trade TRADE = new Trade("ABC", "B1", "S1", new BigDecimal("0.125"), 4);

    @Test
    void usesTheMatchingEnginesExecutionPriceAndQuantityForBothAccounts() {
        MatchingEngine engine = new MatchingEngine("ABC");
        engine.submit(new Order("S1", "seller", "ABC", SELL, OrderType.LIMIT,
                new BigDecimal("4.25"), 7, Instant.EPOCH));
        Trade fill = engine.submit(new Order("B1", "buyer", "ABC", BUY, OrderType.LIMIT,
                new BigDecimal("5.00"), 3, Instant.EPOCH)).getFirst();
        PaperAccount buyer = new PaperAccount(new BigDecimal("30.00"), Map.of());
        PaperAccount seller = new PaperAccount(new BigDecimal("2.00"), Map.of("ABC", 7L, "XYZ", 2L));

        PaperAccount buyerAfter = buyer.applyTrade(fill, BUY);
        PaperAccount sellerAfter = seller.applyTrade(fill, SELL);

        assertEquals(new BigDecimal("17.25"), buyerAfter.cash());
        assertEquals(Map.of("ABC", 3L), buyerAfter.positions());
        assertEquals(new BigDecimal("14.75"), sellerAfter.cash());
        assertEquals(Map.of("ABC", 4L, "XYZ", 2L), sellerAfter.positions());
        assertEquals(new BigDecimal("30.00"), buyer.cash());
        assertEquals(0, buyer.shares("ABC"));
        assertEquals(new BigDecimal("2.00"), seller.cash());
        assertEquals(7, seller.shares("ABC"));
    }

    @Test
    void acceptsExactCashAndRemovesAnExitedPosition() {
        PaperAccount account = new PaperAccount(new BigDecimal("0.500"), Map.of("ABC", 2L));

        PaperAccount afterBuy = account.applyTrade(TRADE, BUY);
        assertEquals(new BigDecimal("0.000"), afterBuy.cash());
        assertEquals(6, afterBuy.shares("ABC"));

        PaperAccount afterExit = new PaperAccount(BigDecimal.ZERO, Map.of("ABC", 4L))
                .applyTrade(TRADE, SELL);
        assertEquals(new BigDecimal("0.500"), afterExit.cash());
        assertEquals(Map.of(), afterExit.positions());
        assertEquals(0, afterExit.shares("ABC"));
    }

    @Test
    void rejectsInsufficientCashOrShares() {
        PaperAccount account = new PaperAccount(new BigDecimal("0.499"), Map.of("ABC", 3L));

        assertThrows(IllegalStateException.class, () -> account.applyTrade(TRADE, BUY));
        assertThrows(IllegalStateException.class, () -> account.applyTrade(TRADE, SELL));
        assertEquals(new BigDecimal("0.499"), account.cash());
        assertEquals(3, account.shares("ABC"));
    }

    @Test
    void rejectsShareCountOverflow() {
        PaperAccount account = new PaperAccount(BigDecimal.ONE, Map.of("ABC", Long.MAX_VALUE));

        assertThrows(ArithmeticException.class, () -> account.applyTrade(TRADE, BUY));
    }

    @Test
    void copiesOpeningPositionsAndExposesAnUnmodifiableMap() {
        var openingPositions = new HashMap<>(Map.of("ABC", 1L));
        PaperAccount account = new PaperAccount(BigDecimal.ZERO, openingPositions);

        openingPositions.put("ABC", 2L);
        assertEquals(1, account.shares("ABC"));
        assertThrows(UnsupportedOperationException.class, () -> account.positions().clear());
    }

    @Test
    void rejectsInvalidOpeningBalancesAndPositions() {
        assertThrows(IllegalArgumentException.class,
                () -> new PaperAccount(BigDecimal.ONE.negate(), Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new PaperAccount(BigDecimal.ZERO, Map.of("ABC", 0L)));
        assertThrows(IllegalArgumentException.class,
                () -> new PaperAccount(BigDecimal.ZERO, Map.of("ABC", -1L)));
        assertThrows(IllegalArgumentException.class,
                () -> new PaperAccount(BigDecimal.ZERO, Map.of(" ", 1L)));
    }
}
