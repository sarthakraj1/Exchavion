package com.exchavion.engine;

import com.exchavion.model.Order;
import com.exchavion.model.OrderSide;
import com.exchavion.model.OrderType;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.stream.Stream;

/** Resting limit orders for one symbol, managed by a single engine thread. */
final class OrderBook {
    private record Entry(Order order, long sequence) {}

    private final String symbol;
    private final PriorityQueue<Entry> bids = queue(Comparator.reverseOrder());
    private final PriorityQueue<Entry> asks = queue(Comparator.naturalOrder());
    private long nextSequence;

    OrderBook(String symbol) {
        if (symbol == null || symbol.isBlank()) {
            throw new IllegalArgumentException("Symbol is required");
        }
        this.symbol = symbol;
    }

    private static PriorityQueue<Entry> queue(Comparator<BigDecimal> prices) {
        return new PriorityQueue<>(Comparator
                .comparing((Entry entry) -> entry.order().getPrice(), prices)
                .thenComparingLong(Entry::sequence));
    }

    /** The engine adds each unmatched order once, after checking for matches. */
    void addResting(Order order) {
        if (!symbol.equals(order.getSymbol()) || !order.isOpen()
                || order.getType() != OrderType.LIMIT) {
            throw new IllegalArgumentException("Expected an open limit order for " + symbol);
        }
        var side = order.getSide() == OrderSide.BUY ? bids : asks;
        side.add(new Entry(order, nextSequence++));
    }

    boolean cancel(String orderId) {
        var order = Stream.concat(bids.stream(), asks.stream())
                .map(Entry::order)
                .filter(candidate -> candidate.isOpen() && candidate.getOrderId().equals(orderId))
                .findFirst();
        order.ifPresent(Order::cancel);
        return order.isPresent();
    }

    Optional<Order> bestMatch(Order incoming) {
        var opposite = oppositeSide(incoming);
        // Partial fills retain priority. Only closed orders leave the queue.
        while (!opposite.isEmpty() && !opposite.peek().order().isOpen()) {
            opposite.remove();
        }
        return Optional.ofNullable(opposite.peek())
                .map(Entry::order)
                .filter(order -> LimitOrderMatcher.canMatch(incoming, order));
    }

    List<Order> oppositeOrdersInPriority(Order incoming) {
        var opposite = oppositeSide(incoming);
        return opposite.stream()
                .filter(entry -> entry.order().isOpen())
                .sorted(opposite.comparator())
                .map(Entry::order)
                .toList();
    }

    private PriorityQueue<Entry> oppositeSide(Order incoming) {
        return incoming.getSide() == OrderSide.BUY ? asks : bids;
    }
}
