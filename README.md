# MRBALI83 AI SCALPER

Native Android (Kotlin · Jetpack Compose · Material 3) spot trend-scalping bot for **OKX**.
Package `eu.mrbali83.aiscalper` · APK `MRBALI83_AI_SCALPER.apk`

> No profit is guaranteed. The strategy optimises for risk-adjusted results **after fees, spread and
> slippage**, and it refuses trades whose target is too small to beat the costs. Always start in
> **Paper**, then **OKX Demo**. Not financial advice.

## Download / build
Every push to `main` builds on GitHub Actions (tests → debug APK → release APK + AAB) and publishes a
GitHub **Release** with:

| File | Use |
|---|---|
| `MRBALI83_AI_SCALPER-debug.apk` | install directly on your phone/tablet |
| `MRBALI83_AI_SCALPER.apk` | signed release (only when signing secrets are configured) |
| `MRBALI83_AI_SCALPER.aab` | Google Play bundle |
| `test-results.tgz`, `SHA256SUMS.txt` | unit-test results, checksums |

Version = `1.0.<build number>`; builds are reproducible from the tagged commit.

## Architecture
```
core/   pure Kotlin (JVM) trading engine – no Android, fully unit-tested
  indicators/   EMA 9/21/50/200, RSI 14, MACD, Bollinger, ATR, session VWAP, ADX/DI, volume ratio, S/R pivots
  analysis/     "AI" market analysis: 6-regime classifier, breakouts, false breakouts, pullbacks, reversals
  strategy/     multi-timeframe signal scoring 0–100 (entry 1m/3m/5m · confirm 15m · trend 1h)
  risk/         position sizing, ATR stop, max-loss cap, 1.5R target, break-even, trailing, all limits
  execution/    broker interface, order verification, state machine, paper broker
  engine/       TradingCore – positions, daily risk state, halts, actions
  backtest/     bar-by-bar backtester, metrics, 60/20/20 walk-forward validation
  okx/          request signing, regional endpoints (Global / EEA / US)
app/    Android app (MVVM)
  okx/          REST client (signing, demo header, rate-limit back-off), WebSocket (heartbeat, reconnect), OKX broker
  engine/       BotRuntime orchestrator, MarketData, foreground TradingService, backtest runner
  data/         Room database (trades, positions, orders, signals, events, snapshots, candles), settings
  security/     Android Keystore AES-GCM credential store
  ui/           Dashboard · Control · Trades · Backtest · Settings (black / charcoal / gold)
```

## How a trade happens
1. Completed candle closes on the entry timeframe (never a forming candle → no repainting).
2. Signal engine scores BUY/SELL 0–100 from 9 components; a fresh EMA9×EMA21 cross plus ≥5 of 8
   conditions and score ≥ 75 (default) are required – never a single indicator.
3. Market analysis vetoes dangerous volatility, bearish/unsuitable regimes, wide spread, thin books.
4. Risk engine sizes the trade from equity × risk % ÷ (stop distance + round-trip costs) and applies
   every cap (max order, position %, total exposure, positions, daily loss, losing streak, stale data).
5. Market order → **verified** by polling the order until filled/cancelled (timeouts cancel the rest).
6. OKX modes: an exchange-side **OCO stop-loss + take-profit** is placed immediately; if that fails the
   position is closed. Break-even/trailing raise the exchange stop (throttled). Paper: engine-managed.
7. Exit on stop, target, bearish signal or time stop; P&L recorded net of all fees.

## Safety rules built in
- Spot only, `tdMode=cash`: no leverage, no shorting, no martingale, no averaging down.
- Size never grows after losses; 3 consecutive losses pause trading until you acknowledge a review.
- Daily loss circuit breaker (2 %), emergency STOP ALL, stale-data/disconnect protection.
- LIVE needs two confirmations and is never re-armed automatically after a restart; the bot always
  restarts STOPPED.
- Reconciliation with OKX on start/reconnect; only orders with the bot's `mrb…` client id are touched.
- API keys encrypted with Android Keystore, never logged; backups disabled; HTTPS only.

## Tests
`./gradlew :core:test` – 57 unit tests: indicator maths (cross-checked against the `ta` Python
library), signals, position sizing, fees, stop logic, order verification, duplicate-order prevention,
API failures, emergency stop, daily-loss breaker, restart behaviour, backtest look-ahead and accounting.

## Not included yet
- Python/FastAPI 24/7 server engine + PostgreSQL (the on-device foreground service runs the engine
  while the app is closed, but the phone must stay on and online).
- Machine-learning models (the analysis module is rule-based until a model is validated out of sample).

See **docs/SETUP_GUIDE.md** for installation and connecting OKX.
