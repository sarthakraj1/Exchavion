package com.exchavion.paper;

import com.exchavion.engine.MatchingEngine;
import com.exchavion.model.Order;
import com.exchavion.model.OrderSide;
import com.exchavion.model.OrderType;
import com.exchavion.model.PaperAccount;
import com.exchavion.model.Trade;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static com.exchavion.model.OrderSide.BUY;
import static com.exchavion.model.OrderSide.SELL;
import static org.junit.jupiter.api.Assertions.*;

class PaperLedgerTest {
    @Test
    void settlesEachFillOfAnOrderAndIgnoresRedelivery() {
        var engine = new MatchingEngine("ABC");
        var ledger = new PaperLedger(Map.of(
                "buyer", account("20.00", 0), "seller", account("0.00", 5)));
        Order firstSell = order("S1", "seller", SELL, "2.00", 2);
        Order secondSell = order("S2", "seller", SELL, "3.00", 3);
        Order buy = order("B1", "buyer", BUY, "4.00", 5);
        engine.submit(firstSell);
        engine.submit(secondSell);
        var fills = engine.submit(buy);

        assertTrue(ledger.settle(fills.getFirst(), buy, firstSell));
        var firstHistory = ledger.tradeHistory("buyer");
        assertTrue(ledger.settle(fills.getLast(), buy, secondSell));
        assertFalse(ledger.settle(fills.getFirst(), buy, firstSell));
        assertEquals(fills, ledger.tradeHistory("buyer"));
        assertEquals(fills, ledger.tradeHistory("seller"));
        assertEquals(List.of(fills.getFirst()), firstHistory);
        assertThrows(UnsupportedOperationException.class, firstHistory::clear);
        assertThrows(IllegalArgumentException.class, () -> ledger.tradeHistory("unknown"));
        assertEquals(account("7.00", 5), ledger.account("buyer"));
        assertEquals(account("13.00", 0), ledger.account("seller"));
    }

    @Test
    void failedSettlementLeavesBothAccountsAvailableForRetry() {
        var engine = new MatchingEngine("ABC");
        var ledger = new PaperLedger(Map.of(
                "buyer", account("10.00", 0),
                "seller", account("4.00", 0),
                "supplier", account("0.00", 2)));
        Order sell = order("S1", "seller", SELL, "2.00", 2);
        Order buy = order("B1", "buyer", BUY, "2.00", 2);
        Trade fill = execute(engine, buy, sell);

        assertThrows(IllegalStateException.class, () -> ledger.settle(fill, buy, sell));
        assertTrue(ledger.tradeHistory("buyer").isEmpty());
        assertTrue(ledger.tradeHistory("seller").isEmpty());
        assertEquals(account("10.00", 0), ledger.account("buyer"));
        assertEquals(account("4.00", 0), ledger.account("seller"));

        Order replenish = order("B2", "seller", BUY, "2.00", 2);
        Order supply = order("S2", "supplier", SELL, "2.00", 2);
        Trade replenishment = execute(engine, replenish, supply);
        assertTrue(ledger.settle(replenishment, replenish, supply));
        assertTrue(ledger.settle(fill, buy, sell));
        assertEquals(List.of(fill), ledger.tradeHistory("buyer"));
        assertEquals(List.of(replenishment, fill), ledger.tradeHistory("seller"));
        assertEquals(List.of(replenishment), ledger.tradeHistory("supplier"));
        assertEquals(account("6.00", 2), ledger.account("buyer"));
        assertEquals(account("4.00", 0), ledger.account("seller"));
    }

    @Test
    void rejectsMismatchedOrdersAndUnknownTraders() {
        var engine = new MatchingEngine("ABC");
        var ledger = new PaperLedger(Map.of("buyer", account("10.00", 0)));
        Order buy = order("B1", "buyer", BUY, "2.00", 2);
        Order sell = order("S1", "seller", SELL, "2.00", 2);
        Trade fill = execute(engine, buy, sell);

        assertThrows(IllegalArgumentException.class, () -> ledger.settle(fill, sell, buy));
        assertThrows(IllegalArgumentException.class, () -> ledger.settle(fill, buy, sell));
        assertEquals(account("10.00", 0), ledger.account("buyer"));
    }

    @Test
    void recordsASelfTradeWithoutMovingCashOrShares() {
        var engine = new MatchingEngine("ABC");
        var ledger = new PaperLedger(Map.of("trader", account("1.00", 1)));
        Order buy = order("B1", "trader", BUY, "2.00", 1);
        Order sell = order("S1", "trader", SELL, "2.00", 1);
        Trade fill = execute(engine, buy, sell);

        assertTrue(ledger.settle(fill, buy, sell));
        assertFalse(ledger.settle(fill, buy, sell));
        assertEquals(List.of(fill), ledger.tradeHistory("trader"));
        assertEquals(account("1.00", 1), ledger.account("trader"));
    }

    private static Trade execute(MatchingEngine engine, Order buy, Order sell) {
        engine.submit(sell);
        return engine.submit(buy).getFirst();
    }

    private static Order order(String id, String trader, OrderSide side, String price, long shares) {
        return new Order(id, trader, "ABC", side, OrderType.LIMIT, new BigDecimal(price), shares, Instant.EPOCH);
    }

    private static PaperAccount account(String cash, long shares) {
        return new PaperAccount(new BigDecimal(cash), shares == 0 ? Map.of() : Map.of("ABC", shares));
    }
}
