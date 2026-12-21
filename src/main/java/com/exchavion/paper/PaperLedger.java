package com.exchavion.paper;

import com.exchavion.model.Order;
import com.exchavion.model.OrderSide;
import com.exchavion.model.PaperAccount;
import com.exchavion.model.Trade;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Settles fills against virtual accounts on one thread, using one matching
 * engine's order IDs per symbol for the life of the ledger.
 */
public final class PaperLedger {
    // Each match completes at least one order, so a pair can only trade once.
    private record ExecutionKey(String symbol, String buyOrderId, String sellOrderId) {}

    private final Map<String, PaperAccount> accounts;
    private final Set<ExecutionKey> settled = new HashSet<>();

    public PaperLedger(Map<String, PaperAccount> openingAccounts) {
        accounts = new HashMap<>(Map.copyOf(openingAccounts));
        for (String traderId : accounts.keySet()) {
            if (traderId.isBlank()) {
                throw new IllegalArgumentException("Trader ID must not be blank");
            }
        }
    }

    public PaperAccount account(String traderId) {
        PaperAccount account = accounts.get(traderId);
        if (account == null) {
            throw new IllegalArgumentException("Unknown paper trader: " + traderId);
        }
        return account;
    }

    /**
     * Settles an engine fill using its original orders. Returns true on first
     * settlement and false when the execution has already been settled.
     * A fill between orders from the same trader has zero net effect.
     */
    public boolean settle(Trade trade, Order buy, Order sell) {
        requireMatchingOrder(buy, trade.symbol(), trade.buyOrderId(), OrderSide.BUY);
        requireMatchingOrder(sell, trade.symbol(), trade.sellOrderId(), OrderSide.SELL);

        String buyerId = buy.getTraderId();
        String sellerId = sell.getTraderId();
        PaperAccount buyer = account(buyerId);
        PaperAccount seller = account(sellerId);
        var execution = new ExecutionKey(trade.symbol(), trade.buyOrderId(), trade.sellOrderId());
        if (settled.contains(execution)) {
            return false;
        }

        if (!buyerId.equals(sellerId)) {
            PaperAccount buyerAfter = buyer.applyTrade(trade, OrderSide.BUY);
            PaperAccount sellerAfter = seller.applyTrade(trade, OrderSide.SELL);
            accounts.put(buyerId, buyerAfter);
            accounts.put(sellerId, sellerAfter);
        }
        settled.add(execution);
        return true;
    }

    private static void requireMatchingOrder(Order order, String symbol, String orderId, OrderSide side) {
        if (order.getSide() != side || !order.getOrderId().equals(orderId)
                || !order.getSymbol().equals(symbol)) {
            throw new IllegalArgumentException("Expected " + side + " order " + orderId + " for " + symbol);
        }
    }
}
