package com.exchavion.engine;

import com.exchavion.model.Order;
import com.exchavion.model.OrderSide;
import com.exchavion.model.OrderType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static com.exchavion.model.OrderSide.*;
import static org.junit.jupiter.api.Assertions.*;

class OrderBookTest {
    private final OrderBook book = new OrderBook("ABC");

    private Order limit(String id, OrderSide side, String price, long quantity) {
        return new Order(id, "T" + id, "ABC", side, OrderType.LIMIT,
                new BigDecimal(price), quantity, Instant.EPOCH);
    }

    @Test
    void lowestAskFirstThenArrivalOrderAtEqualPrices() {
        Order s1 = limit("S1", SELL, "102", 50);
        Order s2 = limit("S2", SELL, "100", 30);
        Order s3 = limit("S3", SELL, "100.00", 40);
        book.addResting(s1);
        book.addResting(s2);
        book.addResting(s3);
        Order buy = limit("B", BUY, "105", 60);

        assertSame(s2, book.bestMatch(buy).orElseThrow());
        assertEquals(30, MatchingEngine.executeOne(book, buy).orElseThrow().quantity());
        assertSame(s3, book.bestMatch(buy).orElseThrow());
        assertEquals(30, MatchingEngine.executeOne(book, buy).orElseThrow().quantity());
        assertEquals(0, buy.getRemainingQuantity());
        assertTrue(book.bestMatch(buy).isEmpty());
        assertEquals(10, s3.getRemainingQuantity());
        assertEquals(50, s1.getRemainingQuantity());
    }

    @Test
    void highestBidFirstAndPartialFillKeepsItsPlace() {
        Order first = limit("Z", BUY, "101", 10);
        Order second = limit("A", BUY, "101", 10);
        book.addResting(limit("B", BUY, "99", 10));
        book.addResting(first);
        book.addResting(second);
        Order sell = limit("S", SELL, "98", 10);
        assertSame(first, book.bestMatch(sell).orElseThrow());
        first.fill(4);
        assertSame(first, book.bestMatch(sell).orElseThrow());
        first.cancel();
        assertSame(second, book.bestMatch(sell).orElseThrow());
    }

    @Test
    void noMatchLeavesRestingOrdersAvailable() {
        Order buy = limit("B", BUY, "100", 1);
        assertTrue(book.bestMatch(buy).isEmpty());
        Order ask = limit("S", SELL, "101", 1);
        book.addResting(ask);
        assertTrue(book.bestMatch(buy).isEmpty());
        assertSame(ask, book.bestMatch(limit("B2", BUY, "101", 1)).orElseThrow());
    }

    @Test
    void rejectsIneligibleRestingOrders() {
        Order closed = limit("C", SELL, "100", 1);
        closed.cancel();
        Order market = new Order("M", "T", "ABC", BUY, OrderType.MARKET, null, 1, Instant.EPOCH);
        Order other = new Order("X", "T", "XYZ", BUY, OrderType.LIMIT, BigDecimal.ONE, 1, Instant.EPOCH);
        assertThrows(IllegalArgumentException.class, () -> book.addResting(closed));
        assertThrows(IllegalArgumentException.class, () -> book.addResting(market));
        assertThrows(IllegalArgumentException.class, () -> book.addResting(other));
    }
}
