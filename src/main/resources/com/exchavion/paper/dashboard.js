"use strict";

const demoSymbols = {
    ABC: { start: 98.2, movement: 0.78, seed: 2026 },
    XYZ: { start: 50.4, movement: 0.44, seed: 6022 }
};
const money = new Intl.NumberFormat("en-US", { style: "currency", currency: "USD" });

function demoSessions({ last, start, movement, seed }) {
    let close = start;
    const sessions = [];
    const day = new Date(Date.UTC(2026, 8, 1, 13, 30));
    const random = () => {
        seed = (Math.imul(seed, 1664525) + 1013904223) >>> 0;
        return seed / 4294967296;
    };
    while (sessions.length < 22) {
        if (day.getUTCDay() !== 0 && day.getUTCDay() !== 6) {
            const bars = [];
            for (let i = 0; i < 24; i++) {
                const open = close;
                close += (random() - 0.5) * movement;
                bars.push({
                    timestamp: day.getTime() + i * 15 * 60_000,
                    open,
                    high: Math.max(open, close) + random() * movement * 0.5,
                    low: Math.min(open, close) - random() * movement * 0.5,
                    close
                });
            }
            sessions.push(bars);
        }
        day.setUTCDate(day.getUTCDate() + 1);
    }
    const adjustment = last - close;
    return sessions.map(session => session.map(bar => ({
        timestamp: bar.timestamp,
        open: bar.open + adjustment,
        high: bar.high + adjustment,
        low: bar.low + adjustment,
        close: bar.close + adjustment
    })));
}

function combine(bars) {
    return {
        timestamp: bars[0].timestamp,
        open: bars[0].open,
        high: Math.max(...bars.map(bar => bar.high)),
        low: Math.min(...bars.map(bar => bar.low)),
        close: bars.at(-1).close
    };
}

function sampleQuote(sessions) {
    const last = sessions.at(-1).at(-1).close;
    const previous = sessions.at(-2).at(-1).close;
    const change = (last / previous - 1) * 100;
    return { price: money.format(last), change: `${change >= 0 ? "+" : ""}${change.toFixed(2)}%`, rising: change >= 0 };
}

function setQuote(price, change, quote) {
    price.textContent = quote.price;
    change.textContent = quote.change;
    change.classList.toggle("buy", quote.rising);
    change.classList.toggle("sell", !quote.rising);
}

const panel = document.querySelector(".chart-panel");
const canvas = document.querySelector("#price-chart");
const detail = document.querySelector("#chart-detail");
const rangeButtons = [...document.querySelectorAll("[data-range]")];
const watchSymbols = [...document.querySelectorAll(".symbols [data-symbol]")];
const sessionsBySymbol = Object.fromEntries(watchSymbols.map(({ dataset }) =>
    [dataset.symbol, demoSessions({ ...demoSymbols[dataset.symbol], last: Number(dataset.demoPrice) })]));
const sessions = sessionsBySymbol[panel.dataset.chartSymbol];
const ranges = {
    "1D": { bars: sessions.at(-1), interval: "15-minute candles · UTC" },
    "1W": {
        bars: sessions.slice(-5).flatMap(session =>
            Array.from({ length: 6 }, (_, i) => combine(session.slice(i * 4, i * 4 + 4)))),
        interval: "Hourly candles · UTC"
    },
    "1M": { bars: sessions.map(combine), interval: "Daily candles · UTC" }
};

setQuote(document.querySelector("#chart-price"), document.querySelector("#chart-change"), sampleQuote(sessions));
for (const link of watchSymbols) {
    setQuote(link.querySelector(".watch-quote"), link.querySelector(".watch-change"),
        sampleQuote(sessionsBySymbol[link.dataset.symbol]));
}

const chart = new PriceChart(canvas, detail, money, "UTC");
for (const button of rangeButtons) {
    button.addEventListener("click", () => selectRange(button));
}
function selectRange(button) {
    for (const choice of rangeButtons) choice.setAttribute("aria-pressed", String(choice === button));
    const range = ranges[button.dataset.range];
    const axis = button.dataset.range === "1D" ? "time" : button.dataset.range === "1W" ? "week" : "day";
    document.querySelector("#chart-interval").textContent = range.interval;
    chart.setSeries(range.bars, axis);
}
selectRange(rangeButtons[0]);

const tabList = document.querySelector("#portfolio-tabs");
const tabs = [...tabList.querySelectorAll("button")];
tabList.setAttribute("role", "tablist");
tabList.setAttribute("aria-label", "Trading activity");

function showTab(selectedTab) {
    for (const tab of tabs) {
        const active = selectedTab === tab;
        tab.setAttribute("aria-selected", String(active));
        tab.tabIndex = active ? 0 : -1;
        document.getElementById(tab.getAttribute("aria-controls")).hidden = !active;
    }
}

tabs.forEach((tab, index) => {
    tab.setAttribute("role", "tab");
    const section = document.getElementById(tab.getAttribute("aria-controls"));
    section.setAttribute("role", "tabpanel");
    section.setAttribute("aria-labelledby", tab.id);
    tab.addEventListener("click", () => showTab(tab));
    tab.addEventListener("keydown", event => {
        const positions = { ArrowLeft: index - 1, ArrowRight: index + 1, Home: 0, End: tabs.length - 1 };
        if (!Object.hasOwn(positions, event.key)) return;
        event.preventDefault();
        const next = tabs[(positions[event.key] + tabs.length) % tabs.length];
        showTab(next);
        next.focus();
    });
});
showTab(tabs[0]);
tabList.hidden = false;
