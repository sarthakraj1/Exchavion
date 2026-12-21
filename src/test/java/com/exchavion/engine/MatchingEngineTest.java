package com.exchavion.engine;

import com.exchavion.model.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class MatchingEngineTest {
    private final OrderBook book = new OrderBook("ABC");
    private final Order buy = new Order("B1", "buyer", "ABC", OrderSide.BUY,
            OrderType.LIMIT, new BigDecimal("105"), 30, Instant.EPOCH);
    private final Order sell = new Order("S1", "seller", "ABC", OrderSide.SELL,
            OrderType.LIMIT, new BigDecimal("100"), 50, Instant.EPOCH);

    @Test
    void incomingBuyerPaysRestingAsk() {
        book.addResting(sell);
        Trade trade = MatchingEngine.executeOne(book, buy).orElseThrow();
        assertEquals(new Trade("ABC", "B1", "S1", new BigDecimal("100"), 30), trade);
        assertEquals(OrderStatus.FILLED, buy.getStatus());
        assertEquals(OrderStatus.PARTIALLY_FILLED, sell.getStatus());
        assertEquals(20, sell.getRemainingQuantity());
        assertTrue(MatchingEngine.executeOne(book, buy).isEmpty());
    }

    @Test
    void incomingSellerReceivesRestingBidAndOnlyRemainingSharesTrade() {
        buy.fill(10);
        book.addResting(buy);
        Trade trade = MatchingEngine.executeOne(book, sell).orElseThrow();
        assertEquals(new Trade("ABC", "B1", "S1", new BigDecimal("105"), 20), trade);
        assertEquals(OrderStatus.FILLED, buy.getStatus());
        assertEquals(30, sell.getRemainingQuantity());
        assertTrue(MatchingEngine.executeOne(book, sell).isEmpty());
    }

    @Test
    void incompatiblePricesLeaveBothOrdersUntouched() {
        Order lowBid = new Order("B2", "buyer", "ABC", OrderSide.BUY,
                OrderType.LIMIT, new BigDecimal("99"), 10, Instant.EPOCH);
        book.addResting(sell);
        assertTrue(MatchingEngine.executeOne(book, lowBid).isEmpty());
        assertEquals(OrderStatus.NEW, lowBid.getStatus());
        assertEquals(OrderStatus.NEW, sell.getStatus());
    }
}
