package com.exchavion.engine;

import com.exchavion.model.Order;
import com.exchavion.model.OrderSide;
import com.exchavion.model.OrderType;

/** Checks an incoming order against a resting limit order without changing either. */
final class LimitOrderMatcher {

    private LimitOrderMatcher() {}

    static boolean canMatch(Order incoming, Order resting) {
        if (!incoming.isOpen() || !resting.isOpen()
                || resting.getType() != OrderType.LIMIT
                || !incoming.getSymbol().equals(resting.getSymbol())
                || incoming.getSide() == resting.getSide()) {
            return false;
        }

        if (incoming.getType() == OrderType.MARKET) {
            return true;
        }

        Order buy = incoming.getSide() == OrderSide.BUY ? incoming : resting;
        Order sell = incoming.getSide() == OrderSide.SELL ? incoming : resting;
        return buy.getPrice().compareTo(sell.getPrice()) >= 0;
    }
}
