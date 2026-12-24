# Architecture

## Today (1.1.0)

One Gradle module, native Kotlin and Compose, no backend.

```
ui (Compose, one ViewModel) -> data (Repository, SolanaRpc, CoinGecko, ResponseCache, WatchData) -> core (pure Kotlin rules)
watch (WorkManager, about hourly) --^
MainActivity: Mobile Wallet Adapter (connect, sign message, sign and send)
```

**A check runs in stages**, each shown as soon as it is ready:

1. *Basic*: epoch, validators, stake accounts.
2. *Payouts*: the last closed epoch first, then three older ones. This gives the charged commission and the actual rewards.
3. *Full*: transaction history of the withdraw authority as evidence, tokens and prices.

**Cache.** `ResponseCache` keeps compressed RPC answers (20 MB, oldest removed first). Closed epochs and transactions
are kept for good and never requested again. Other answers are used only to show the last report when offline.

**Rate limits.** The public RPC allows 10 `getTransaction` and 5 `getInflationReward` calls per window and IP address. One
limiter per method is shared by all screens and covers retries. A custom RPC has no such limits, and its network is checked
by genesis hash.

Weak points that remain: a large ViewModel, no state after process death, untyped warnings.

## Proposed for 2.0

```
:sdk      pure Kotlin/JVM. Parsers, commission rules, rewards, score. No Android, no HTTP library.
:data     RPC client with one shared pacer, price clients, database, repositories.
:app      Compose screens, one ViewModel per screen, navigation with deep links.
:monitor  WorkManager jobs, alert rules, notifications, alert history.
:widget   Glance widgets reading only the database.
```

**Flow.** Screens and widgets read the database only. Refresh jobs write to it. This gives cached data at once, offline
mode, partial results and an honest "last updated" from one mechanism.

**What makes the main check fast** (in place since 1.1.0). The main answer needs, per validator:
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
