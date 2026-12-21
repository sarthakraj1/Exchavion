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
        if (!symbol.equals(incoming.getSymbol()) || incoming.getStatus() != OrderStatus.NEW) {
            throw new IllegalArgumentException("Expected a new order for " + symbol);
        }
        if (!acceptedIds.add(incoming.getOrderId())) {
            throw new IllegalArgumentException("Duplicate order ID: " + incoming.getOrderId());
        }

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
        long quantity = Math.min(incoming.getRemainingQuantity(), resting.getRemainingQuantity());
        Order buy = incoming.getSide() == OrderSide.BUY ? incoming : resting;
        Order sell = incoming.getSide() == OrderSide.SELL ? incoming : resting;
        Trade trade = new Trade(incoming.getSymbol(), buy.getOrderId(), sell.getOrderId(),
                resting.getPrice(), quantity);

        incoming.fill(quantity);
        resting.fill(quantity);
        return Optional.of(trade);
    }
}
