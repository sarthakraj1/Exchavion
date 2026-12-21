# Order model

## Responsibilities

`Order` represents a request to buy or sell a specified instrument.
It stores the original quantity, remaining quantity, price (for limit
orders), identifiers, side, type, timestamp and status.

The original order details are immutable. `fill()` updates the remaining
quantity and status together, while `cancel()` changes only the status.

## Lifecycle

| Current status | Operation | Resulting status |
| --- | --- | --- |
| NEW | Partial execution | PARTIALLY_FILLED |
| NEW or PARTIALLY_FILLED | Execute all remaining shares | FILLED |
| PARTIALLY_FILLED | Execute some remaining shares | PARTIALLY_FILLED |
| NEW or PARTIALLY_FILLED | Cancel | CANCELLED |

FILLED and CANCELLED are terminal states. Cancellation preserves the
original quantity and the unexecuted remainder for execution history.

## Invariants

- Quantity must be positive, and the remaining quantity must stay between zero and the original quantity.
- Limit orders require a positive decimal price. Market orders have no specified price.
- An execution must be positive and cannot exceed the remaining quantity.
- A closed order cannot be filled or cancelled again.
- Identifiers cannot be null or blank. Required enum and timestamp values cannot be null.

Prices use `BigDecimal` for precise decimal representation.

## Scope

This model records order state transitions. It does not perform matching,
calculate execution prices, validate instrument-specific tick sizes, enforce
ID uniqueness across orders or reserve cash and holdings.

The [matching engine](matching-engine.md) assigns an arrival sequence to
determine priority and makes cancellation and execution decisions for
submitted orders. The engine and model are designed for single-threaded use.

Run the order lifecycle and validation tests with `mvn test`.
