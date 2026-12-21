# Setup guide – MRBALI83 AI SCALPER

## 1. Install the APK
1. Open the repo's **Releases** page in the GitHub app or browser and download
   `MRBALI83_AI_SCALPER-debug.apk`.
2. Tap the file → allow "Install unknown apps" for your browser/files app when Android asks.
3. Open the app, accept the risk notice and allow notifications.

The app starts in **Paper** mode: a simulated 1,000 USDT account trading on live OKX prices. No keys
are needed. Let it run for a few days and review the trades before going further.

## 2. Choose your OKX region
Settings → OKX region. Accounts registered in Austria/EU are **Europe (EEA)** (`eea.okx.com`).
API keys only work on the region where your account is registered.

## 3. Connect OKX demo trading (recommended next step)
1. On OKX switch to **Demo trading** (Trade → Demo trading).
2. Create a **Demo trading API key** with permissions **Read + Trade** only. Write down the passphrase.
3. In the app: Settings → *OKX demo API keys* → paste API key, secret key, passphrase → **SAVE** →
   **TEST** (should show your demo USDT balance).
4. Control → **OKX DEMO** → **START BOT**.

## 4. Live trading (only after demo results you are happy with)
1. On OKX create a normal API key: **Read + Trade** only. **Never enable Withdraw.**
2. Bind your IP address if you have a fixed one. Note: OKX can delete trade-enabled keys without an
   IP binding after a period of inactivity – just create a new one if that happens.
3. Settings → *OKX live API keys* → save → test.
4. Control → **LIVE** → confirm twice (type `LIVE`) → START BOT.

Keys are encrypted with the Android Keystore on the device, never logged and never sent anywhere
except OKX.

## 5. Running in the background
While the bot runs, a foreground service keeps it alive with the app closed (notification "Running").
For reliability: Settings → *Battery settings* → allow unrestricted battery use. The phone must stay
on and online. In OKX modes stop-loss/take-profit sit **on OKX** (OCO), so open positions stay
protected even if the phone dies.

## 6. Strategy modes
| Mode | Entry | Min score | Stop | Target | Risk |
|---|---|---|---|---|---|
| Conservative | 5m | ≥ 80 | 1.8×ATR | ≥ 1.8R | 60 % of setting |
| Balanced | 3m | ≥ 75 | 1.5×ATR | 1.5R | 100 % |
| Aggressive | 1m | ≥ 70 | 1.2×ATR | 1.5R | 100 % |

With OKX's standard 0.10 % taker fee, 1-minute targets are usually smaller than the round-trip costs,
so **Aggressive will rarely trade** – the fee filter blocks those trades on purpose. Use the Backtest
tab to compare modes on real OKX history; a mode is only "approved" if it stays profitable out of
sample with enough trades.

## 7. Release signing & Google Play
The CI signs the release only if these repository secrets exist (GitHub → Settings → Secrets →
Actions): `SIGNING_KEYSTORE_BASE64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`,
`SIGNING_KEY_PASSWORD`. Without them you get the installable debug APK plus an unsigned release.

Google Play notes:
- Trading apps are "financial products and services": Google requires an **organization** developer
  account and the Financial Features declaration; crypto exchange/wallet features need licences
  (MiCA in the EU). Google may reject automated crypto-trading apps.
- Upload the `.aab` (signed with your upload key) in Play Console yourself; target SDK may need to be
  raised to Google's current minimum before submission.
- Installing the APK directly (step 1) needs none of this.

## 8. Troubleshooting
- *Exchange not verified*: check region, keys, passphrase, and that demo keys are used in Demo mode.
- *No trades*: normal in sideways/bearish markets or when targets don't beat fees – check the
  "AI market analysis" card for the reason.
- *Trading paused – review required*: three losses in a row; review, then Control → ACKNOWLEDGE.
- Everything the bot does is in Trades → Event log; export trades as CSV from the Trades tab.
