# Architecture

## Today (0.2.1)

One Gradle module, native Kotlin and Compose, no backend. 24 main source files.

```
ui (Compose, one ViewModel) -> data (Repository, SolanaRpc, CoinGecko, WatchData) -> core (pure Kotlin rules)
watch (WorkManager, hourly) ----^
MainActivity: Mobile Wallet Adapter (connect, sign message, sign and send)
```

Sound: clear layers, interfaces that make it testable, 162 passing unit tests, simulation before signing. **No rewrite is
needed.** Weak: no cache, a 529-line ViewModel, no state after process death, untyped warnings, retries that bypass pacing.

## Proposed for 2.0

```
:sdk      pure Kotlin/JVM. Parsers, commission rules, rewards, score. No Android, no HTTP library.
:data     RPC client with one shared pacer, price clients, Room database, repositories.
:app      Compose screens, one ViewModel per screen, navigation with deep links.
:monitor  WorkManager jobs, alert rules, notifications, alert history.
:widget   Glance widgets reading only the database.
```

**Flow.** Screens and widgets read the database only. Refresh jobs write to it. This gives cached data at once, offline
mode, partial results and an honest "last updated" from one mechanism.

**What makes the main check fast.** The current check reads up to 25 transactions per validator (25 s or more at the
public limit). The new check needs, per validator:
1. the vote account: 64 epochs of gross rewards and the displayed commission, batched with `getMultipleAccounts`;
2. `getInflationReward` for the vote accounts, 32 per call. Closed epochs never change, so each is fetched once.

Transaction history becomes optional evidence, loaded when the user opens it.

| Data | Lifetime |
|---|---|
| Transactions, payouts of closed epochs | Forever |
| Commission at the start of each epoch | Forever, recorded by the app from the first run |
| Vote accounts, stake accounts | Until refresh |
| Prices | 1-5 minutes |

**RPC.** Public endpoint by default, the user's own as an option, checked by genesis hash. A sponsored endpoint must not
ship as a key in the APK.

**Optional backend (off by default, V1.3 or later).** Publishes one public file per epoch: charged and displayed
commission for every validator. The phone downloads the whole file, so no wallet address is sent. The `research/` script
already produces this data in about 90 seconds.
