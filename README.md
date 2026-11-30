# SmartTrade Android

Android control app for PannuLabs's SmartTrade System engine. It does what the Windows control panel does:
dashboard with open positions (close one / close all, pause new trades), scanner signals, activity log,
trade history, the Excel View (trade journal, monthly/yearly summaries, .xlsx export) and all settings
(connection, trading, scanner, Binance API keys). Settings is the gear icon at the top right.

Bundles the PannuLabs logo and the Inter font (SIL Open Font License, see `Inter-LICENSE.txt`).

## Position chart
Each open position has a **Chart** button. It shows the coin's candles with the trade drawn on them: entry line and
marker, stop-loss, and a position box: red risk zone from entry to stop-loss, a faint green zone from entry to the
best price reached since entry (plus a little room), and a brighter fill from entry to the current price. Candles come straight from Binance's public futures data on the phone (no API key, so the engine's Binance
limits are not used): Binance Demo for demo trades, live Binance for live and paper trades. The current candle and
price update live over a WebSocket while the chart is open; it disconnects when the chart closes. If the phone's network blocks
Binance (common on mobile data), the chart asks the engine instead and polls it every 2 seconds (needs a production
engine with the `candles` command). Drag to move,
pinch to zoom, drag the price scale to stretch prices, double-tap (or tap "A") to fit again.

## Production engines (PannuLabs SmartTrade 2.x)
With the production engine the strategy runs on the PannuLabs signal server. The app then shows a **Licence** tab
(instead of Scanner settings) to paste the `PLLIC1-...` licence code and see its status, the Signals page shows the
signal service and licence, and Trading has the "Only trades with a stop under" setting. Older engines still get the
Scanner tab.

## Connect
On the server running the engine, create a code for the phone:

    sudo smarttrade-admin pair my-phone --host YOUR_SERVER_PUBLIC_IP

Paste the `PLST1-...` code into Settings > Connection. The connection is TLS, accepted only when the server's
certificate matches the fingerprint inside the code (checked before the token is sent). The code is stored
encrypted with the Android Keystore. Revoke a phone with `smarttrade-admin revoke my-phone`.

## Build
- GitHub Actions builds the APK on every push (Actions tab > latest run > artifact `SmartTrade-apk`).
- Or open this folder in Android Studio and use Build > Build APK(s).

The release APK is signed with a fixed key stored in the repo secrets `SIGNING_KEYSTORE_B64` (base64 of the .jks)
and `SIGNING_PASSWORD` (key alias `smarttrade`), so each new build installs as an update. Keep a backup of the
.jks file and password: an app signed with a different key cannot update an installed one.

Test fixtures in `app/src/test/resources` were recorded from the engine's test suite with fake data and a fake
token; they contain no real keys or account data.
