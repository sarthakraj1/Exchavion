package com.exchavion.engine;

import com.exchavion.model.Order;
import com.exchavion.model.OrderSide;
import com.exchavion.model.OrderStatus;
import com.exchavion.model.OrderType;
import com.exchavion.model.Trade;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Single-threaded matching for one symbol. */
public final class MatchingEngine {
    private final String symbol;
    private final OrderBook book;
    private final Set<String> acceptedIds = new HashSet<>();

    public MatchingEngine(String symbol) {
        this.book = new OrderBook(symbol);
        this.symbol = symbol;
    }

    /**
     * Accept a new order and return its trades in execution order.
     * The engine owns the submitted order's lifecycle from this point on.
     */
    public List<Trade> submit(Order incoming) {
        validateNewOrder(incoming);
        acceptedIds.add(incoming.getOrderId());

        List<Trade> trades = new ArrayList<>();
        while (incoming.isOpen()) {
            Optional<Trade> trade = executeOne(book, incoming);
            if (trade.isEmpty()) {
                if (incoming.getType() == OrderType.MARKET) {
                    incoming.cancel();
                } else {
                    book.addResting(incoming);
                }
                break;
            }
            trades.add(trade.get());
        }
        return List.copyOf(trades);
    }

    /** Preview fills for a new order against the current book without accepting it. */
    public List<Trade> preview(Order incoming) {
        validateNewOrder(incoming);
        List<Trade> trades = new ArrayList<>();
        long remaining = incoming.getRemainingQuantity();
        for (Order resting : book.oppositeOrdersInPriority(incoming)) {
            if (!LimitOrderMatcher.canMatch(incoming, resting)) {
                break;
            }
            Trade trade = execution(incoming, resting, remaining);
            trades.add(trade);
            remaining -= trade.quantity();
            if (remaining == 0) {
                break;
            }
        }
        return List.copyOf(trades);
    }

    private void validateNewOrder(Order incoming) {
        if (!symbol.equals(incoming.getSymbol()) || incoming.getStatus() != OrderStatus.NEW) {
            throw new IllegalArgumentException("Expected a new order for " + symbol);
        }
        if (acceptedIds.contains(incoming.getOrderId())) {
            throw new IllegalArgumentException("Duplicate order ID: " + incoming.getOrderId());
        }
    }

    /** Cancel an open resting order, returning false when none has that ID. */
    public boolean cancel(String orderId) {
        return book.cancel(orderId);
    }

    /** Execute against at most one resting order. Leave any incoming remainder unbooked. */
    static Optional<Trade> executeOne(OrderBook book, Order incoming) {
        var match = book.bestMatch(incoming);
        if (match.isEmpty()) {
            return Optional.empty();
        }

        Order resting = match.get();
        Trade trade = execution(incoming, resting, incoming.getRemainingQuantity());
        incoming.fill(trade.quantity());
        resting.fill(trade.quantity());
        return Optional.of(trade);
    }

    private static Trade execution(Order incoming, Order resting, long incomingQuantity) {
        long quantity = Math.min(incomingQuantity, resting.getRemainingQuantity());
        Order buy = incoming.getSide() == OrderSide.BUY ? incoming : resting;
        Order sell = incoming.getSide() == OrderSide.SELL ? incoming : resting;
        return new Trade(incoming.getSymbol(), buy.getOrderId(), sell.getOrderId(),
                resting.getPrice(), quantity);
    }
}
