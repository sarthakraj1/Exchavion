# Exchavion

Exchavion is a Java project for exploring how stock exchanges match orders
and how trading strategies perform with virtual money.

**Current status:** The console application prints a welcome message to
verify the Java setup. It does not process orders, connect to a market
data feed, or place real trades.

## Run locally

Use a Java Development Kit (JDK) with `javac` and `java` on your PATH.
Tested with Oracle JDK 27 on Windows.

From the project root (the folder containing this README), run:

```sh
javac -d out src/Exchavion.java
java -cp out Exchavion
```

Expected output:

```text
Welcome to Exchavion!
```

The compiler writes generated files to `out/`, which Git ignores.

## Roadmap

1. **Order matching** — Match buy and sell orders by price, then by arrival
   time for orders at the same price.
2. **Paper trading** — Track virtual cash, positions, and simulated trades
   in a web dashboard using market data licensed for that use.
3. **Historical replay** — Replay market events and test strategies against
   historical data.
4. **Simulation and analytics** — Explore alternative market scenarios and
   measure portfolio performance and risk.
