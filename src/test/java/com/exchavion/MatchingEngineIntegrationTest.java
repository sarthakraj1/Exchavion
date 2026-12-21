package com.exchavion;

import com.exchavion.engine.MatchingEngine;
import com.exchavion.model.Order;
import com.exchavion.model.OrderSide;
import com.exchavion.model.OrderStatus;
import com.exchavion.model.OrderType;
import com.exchavion.model.Trade;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static com.exchavion.model.OrderSide.*;
import static com.exchavion.model.OrderType.*;
import static org.junit.jupiter.api.Assertions.*;

class MatchingEngineIntegrationTest {
    @Test
    void limitFillThenCancellationChangesWhatTheNextMarketOrderCanTrade() {
        MatchingEngine engine = new MatchingEngine("ABC");
        Order first = order("S1", SELL, LIMIT, "100.00", 10);
        Order second = order("S2", SELL, LIMIT, "100.00", 5);
        engine.submit(first);
        engine.submit(second);

        Order bid = order("B1", BUY, LIMIT, "101.00", 4);
        List<Trade> limitTrades = engine.submit(bid);
        assertEquals(List.of(new Trade("ABC", "B1", "S1", new BigDecimal("100.00"), 4)),
                limitTrades);
        assertEquals(OrderStatus.FILLED, bid.getStatus());
        assertEquals(OrderStatus.PARTIALLY_FILLED, first.getStatus());
        assertTrue(engine.cancel("S1"));

        Order market = order("B2", BUY, MARKET, null, 8);
        assertEquals(List.of(new Trade("ABC", "B2", "S2", new BigDecimal("100.00"), 5)),
                engine.submit(market));
        assertEquals(OrderStatus.CANCELLED, market.getStatus());
        assertEquals(3, market.getRemainingQuantity());
        assertEquals(OrderStatus.FILLED, second.getStatus());
        assertEquals(OrderStatus.CANCELLED, first.getStatus());
        assertEquals(6, first.getRemainingQuantity());
        assertEquals(4, limitTrades.getFirst().quantity());
        assertThrows(UnsupportedOperationException.class, limitTrades::clear);
    }

    private static Order order(String id, OrderSide side, OrderType type, String price, long quantity) {
        return new Order(id, "trader-" + id, "ABC", side, type,
                price == null ? null : new BigDecimal(price), quantity, Instant.EPOCH);
    }
}
