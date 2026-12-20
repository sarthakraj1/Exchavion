package com.exchavion.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

public final class Order {

    private final String orderId;
    private final String traderId;
    private final String symbol;
    private final OrderSide side;
    private final OrderType type;
    private final BigDecimal price;
    private final long quantity;
    private final Instant timestamp;

    private long remainingQuantity;
    private OrderStatus status;

    /**
     * Creates an order. Limit orders require a positive price;
     * market orders have no specified price (null).
     */
    public Order(String orderId, String traderId, String symbol,
                 OrderSide side, OrderType type, BigDecimal price,
                 long quantity, Instant timestamp) {
        this.orderId = requireNonBlank(orderId, "orderId");
        this.traderId = requireNonBlank(traderId, "traderId");
        this.symbol = requireNonBlank(symbol, "symbol");
        this.side = Objects.requireNonNull(side, "side");
        this.type = Objects.requireNonNull(type, "type");
        this.timestamp = Objects.requireNonNull(timestamp, "timestamp");

        if (quantity <= 0) {
            throw new IllegalArgumentException("Quantity must be positive");
        }
        if (type == OrderType.LIMIT && (price == null || price.signum() <= 0)) {
            throw new IllegalArgumentException("Limit orders require a positive price");
        }
        if (type == OrderType.MARKET && price != null) {
            throw new IllegalArgumentException("Market orders must not specify a price");
        }

        this.price = price;
        this.quantity = quantity;
        this.remainingQuantity = quantity;
        this.status = OrderStatus.NEW;
    }

    private static String requireNonBlank(String value, String field) {
        Objects.requireNonNull(value, field);
        if (value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }

    public String getOrderId() {
        return orderId;
    }

    public String getTraderId() {
        return traderId;
    }

    public String getSymbol() {
        return symbol;
    }

    public OrderSide getSide() {
        return side;
    }

    public OrderType getType() {
        return type;
    }

    public BigDecimal getPrice() {
        return price;
    }

    public long getQuantity() {
        return quantity;
    }

    public Instant getTimestamp() {
        return timestamp;
    }

    public long getRemainingQuantity() {
        return remainingQuantity;
    }

    public long getFilledQuantity() {
        return quantity - remainingQuantity;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public boolean isOpen() {
        return status == OrderStatus.NEW || status == OrderStatus.PARTIALLY_FILLED;
    }

    /**
     * Records an execution of some or all of the remaining quantity.
     */
    public void fill(long executedQuantity) {
        if (!isOpen()) {
            throw new IllegalStateException("Cannot fill a closed order");
        }
        if (executedQuantity <= 0 || executedQuantity > remainingQuantity) {
            throw new IllegalArgumentException("Execution quantity must be positive and at most the remaining quantity");
        }

        remainingQuantity -= executedQuantity;
        status = remainingQuantity == 0 ? OrderStatus.FILLED : OrderStatus.PARTIALLY_FILLED;
    }

    /**
     * Cancels the unexecuted portion while preserving execution history.
     */
    public void cancel() {
        if (!isOpen()) {
            throw new IllegalStateException("Cannot cancel a closed order");
        }
        status = OrderStatus.CANCELLED;
    }
}
