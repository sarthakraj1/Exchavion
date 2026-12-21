"use strict";

class PriceChart {
    constructor(canvas, detail, currency, zone) {
        this.canvas = canvas;
        this.detail = detail;
        this.context = canvas.getContext("2d");
        this.setFormatting(currency, zone);
        this.bars = [];
        this.axis = "time";
        this.active = null;
        canvas.addEventListener("pointermove", event => {
            const { left, right } = this.bounds();
            const position = event.clientX - canvas.getBoundingClientRect().left;
            const index = Math.floor((position - left) / (right - left) * this.bars.length);
            this.select(index >= 0 && index < this.bars.length ? index : null);
        });
        canvas.addEventListener("pointerleave", () => this.select(null));
        canvas.addEventListener("keydown", event => {
            if (!this.bars.length || !["ArrowLeft", "ArrowRight"].includes(event.key)) return;
            event.preventDefault();
            const index = this.active ?? this.bars.length - 1;
            const step = event.key === "ArrowLeft" ? -1 : 1;
            this.select(Math.max(0, Math.min(this.bars.length - 1, index + step)));
        });
        new ResizeObserver(() => this.draw()).observe(canvas);
    }

    setFormatting(currency, zone) {
        this.currency = currency;
        this.time = new Intl.DateTimeFormat("en-GB", {
            hour: "2-digit", minute: "2-digit", timeZone: zone
        });
        this.date = new Intl.DateTimeFormat("en-US", {
            month: "short", day: "numeric", timeZone: zone
        });
    }

    setSeries(bars, axis, reset = true) {
        this.bars = bars;
        this.axis = axis;
        if (reset || this.active >= bars.length) this.active = null;
        this.select(this.active);
    }

    select(index) {
        this.active = index;
        const candle = this.bars[index ?? this.bars.length - 1];
        if (candle) {
            const date = this.date.format(candle.timestamp);
            const stamp = this.axis === "day" ? date : `${date} ${this.time.format(candle.timestamp)}`;
            const { open, high, low, close } = candle;
            this.detail.textContent = `${stamp} · O ${this.currency.format(open)}  H ${this.currency.format(high)}  L ${this.currency.format(low)}  C ${this.currency.format(close)}`;
        } else {
            this.detail.textContent = "";
        }
        this.draw();
    }

    bounds() {
        return {
            left: 13, right: this.canvas.clientWidth - 72,
            top: 14, bottom: this.canvas.clientHeight - 27
        };
    }

    line(x1, y1, x2, y2, color) {
        const ctx = this.context;
        ctx.beginPath();
        ctx.strokeStyle = color;
        ctx.moveTo(x1, y1);
        ctx.lineTo(x2, y2);
        ctx.stroke();
    }

    draw() {
        const { canvas, bars, context: ctx } = this;
        if (!ctx) return;
        const scale = window.devicePixelRatio || 1;
        canvas.width = Math.round(canvas.clientWidth * scale);
        canvas.height = Math.round(canvas.clientHeight * scale);
        ctx.scale(scale, scale);
        const { left, right, top, bottom } = this.bounds();
        if (!bars.length || right <= left || bottom <= top) return;
        const high = Math.max(...bars.map(bar => bar.high));
        const low = Math.min(...bars.map(bar => bar.low));
        const padding = Math.max((high - low) * 0.12, 0.05);
        const max = high + padding;
        const min = low - padding;
        const y = price => bottom - (price - min) / (max - min) * (bottom - top);
        const step = (right - left) / bars.length;
        const x = index => left + (index + 0.5) * step;
        const body = Math.min(13, Math.max(2, step * 0.58));
        ctx.font = "11px Segoe UI, system-ui, sans-serif";
        ctx.textBaseline = "middle";

        for (let tick = 0; tick <= 5; tick++) {
            const price = max - (max - min) * tick / 5;
            const row = y(price);
            this.line(left, row, right, row, "#253247");
            ctx.fillStyle = "#a9b8cf";
            ctx.fillText(price.toFixed(2), right + 9, row);
        }

        let previousLabelEnd = left;
        let previousLabel;
        const interval = Math.ceil(bars.length / 5);
        const labels = this.axis === "time" ? this.time : this.date;
        for (let i = 0; i < bars.length; i += interval) {
            const position = x(i);
            const label = labels.format(bars[i].timestamp);
            const width = ctx.measureText(label).width;
            if (label !== previousLabel && position >= previousLabelEnd && position + width < right) {
                this.line(position, top, position, bottom, "#253247");
                ctx.fillStyle = "#a9b8cf";
                ctx.fillText(label, position, bottom + 15);
                previousLabelEnd = position + width + 8;
                previousLabel = label;
            }
        }

        bars.forEach((bar, i) => {
            const color = bar.close >= bar.open ? "#38d4ad" : "#f27d8b";
            this.line(x(i), y(bar.high), x(i), y(bar.low), color);
            ctx.fillStyle = color;
            ctx.fillRect(x(i) - body / 2, Math.min(y(bar.open), y(bar.close)),
                body, Math.max(1, Math.abs(y(bar.open) - y(bar.close))));
        });

        const last = bars.at(-1);
        ctx.setLineDash([4, 4]);
        this.line(left, y(last.close), right, y(last.close), "#7186ac");
        if (this.active !== null) {
            const candle = bars[this.active];
            this.line(x(this.active), top, x(this.active), bottom, "#b1c5e7");
            ctx.beginPath();
            ctx.arc(x(this.active), y(candle.close), 3, 0, 2 * Math.PI);
            ctx.fillStyle = "#eef4ff";
            ctx.fill();
        }
        ctx.setLineDash([]);
    }
}
