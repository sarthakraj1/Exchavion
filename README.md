# Exchavion

Exchavion is a Java project for exploring how stock exchanges match orders
and how trading strategies perform with virtual money.

**Current status:** The console application verifies the Java setup, and
the order model represents market and limit orders with lifecycle tracking.
Order matching, market data integration, and simulated trade execution are
planned. Exchavion does not place real trades.

## Run locally

Install a Java Development Kit (JDK) 21 or later and Apache Maven 3.9 or
later. Ensure `java` and `mvn` are on your PATH.
Tested with Oracle JDK 27 and Maven 3.9.16 on Windows, targeting Java 21.

From the project root (the folder containing this README), run:

```sh
mvn compile
java -cp target/classes com.exchavion.Exchavion
```

Expected output:

```text
Welcome to Exchavion!
```

Maven writes generated files to `target/`, which Git ignores.

## Run tests

```sh
mvn test
```

The JUnit tests cover order creation, partial and full execution,
cancellation, and rejection of invalid inputs and state transitions.

## Roadmap

1. **Order matching** — Match buy and sell orders by price, then by arrival
   time for orders at the same price.
2. **Paper trading** — Track virtual cash, positions, and simulated trades
   in a web dashboard using market data licensed for that use.
3. **Historical replay** — Replay market events and test strategies against
   historical data.
4. **Simulation and analytics** — Explore alternative market scenarios and
   measure portfolio performance and risk.
