# Stake Health

An Android app for the Solana Seeker phone that answers one question: **is your staked SOL actually earning?**
It reads your stake accounts and your liquid staking tokens (LSTs) straight from the chain, scores each validator,
shows the commission that was *really charged*, and notifies you when a validator you watch schedules an increase or goes
offline. Started for the "Long Tail: Seeker
Mobile Apps with CoinGecko Data" hackathon (Superteam Earn).

**Demo video (Seeker, mainnet):** https://youtube.com/shorts/2uPSAvL8y2E

**This branch is in development** (code: 1.2.0). Test build of 1.2.0, not yet checked on a device:
[apk/stake-health-1.2.0-test.apk](apk/stake-health-1.2.0-test.apk) (SHA-256
`a483b9460f22c51105dba94976a7854e1831545027a70ef3e2e8488b95970571`). The
current release is [0.2.1](apk/stake-health-0.2.1.apk) (SHA-256
`e51507cb5afbcafe62de1b5b6cfc78854f510949aa6f362be449d02e3ad235c0`). It has [known errors](#errors-in-021-fixed-in-110).
The demo video shows 0.1.0.

**Who makes it:** Stake Health is made by the operator of the SUNREN validator. SUNREN is scored by the same public rules as
everyone else.

Package `app.stakehealth.seeker`. No keys in the app, no backend. The wallet signs
only in two flows the user starts, and the app shows exactly what will be signed before each.

## Errors in 0.2.1, fixed in 1.1.0

1. **Wrong timing.** The app and the demo video said that a commission raise takes the rewards paid at the end of the same
   epoch. Since epoch 991
   ([SIMD-0249](https://github.com/solana-foundation/solana-improvement-documents/blob/main/proposals/0249-delay-commission-updates.md))
   a raise made in epoch N first applies to the rewards of epoch N+2.
2. **Ordinary raises were called a "commission rug".** Now one raise is only a "scheduled increase".
3. **"Rewards lost" was about 2x too high** and did not use payouts. It is replaced by what was actually paid.
4. **"Commission raised since your last reward" never appeared**, because the RPC no longer returns that field.

Everything still open: [docs/KNOWN_ISSUES.md](docs/KNOWN_ISSUES.md).

## The problem

Wallets show a validator's commission as it is *right now*. The commission that applies to an epoch's rewards is the one
the validator had at the **start of the previous epoch** (SIMD-0249). A validator that changes its commission during
the epoch can therefore show one number and charge another.

**Evidence from mainnet (on-chain, read on 2026-12-23):**

- Validator [`5AC692sp...`](https://solscan.io/account/5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1xU) was at 100%
  commission at the start of every epoch from 1102 to 1123. In epochs 1102-1122, except 1110 when it stayed at 100%,
  it was set to 0% shortly after the start and back to 100% near the middle of the epoch, so it showed 0% about half of
  the time.
  The changes are signed by its withdraw authority
  [`mAjUnn5g...`](https://solscan.io/account/mAjUnn5gtF4wWkMMRSKpaYntZmdFas9eRVGs8Uxr9uu).
- For the rewards of epochs 1103-1122 the vote account received the whole gross amount, 26.10 SOL. Delegators received
  nothing.
- 187 active stake accounts with 9,387 SOL were delegated to it.

This shows what was set and what was paid. It does not show why, and we make no claim about intent.

Stake Health compares what was charged with what is shown.

## Features
- **Your wallet on Home.** Score, risks, total stake, last reward, a 30-day estimate and the state of the background check.
  Five tabs: Home, Validators, Rewards, Alerts, Settings (1.2.0).
- **Hide amounts.** One tap masks balances, rewards and wallet addresses, also in notifications.
- **Find a validator by name.** Names come from the chain; validators choose them themselves, so the address is always shown.
- **Check any address.** Paste a wallet to see its stake accounts, or paste a validator vote address to check that
  validator alone. No wallet app is needed for this.
- **Connect wallet (MWA).** One authorize call reads your public key. Connecting signs nothing.
- **Verify wallet (MWA sign message).** After connecting, the report shows the exact text
  `Stake Health: I own <pubkey>. Enable stake alerts. Epoch <n>. Nonce <random>`. "Sign to verify this wallet"
  sends it to `signMessagesDetached`. The app checks the Ed25519 signature on the device (BouncyCastle
  `Ed25519Signer`) and shows "Verified ✓" with a short signature. The wallet is then added to stake alerts and
  marked verified. Works with any wallet, including Solana Mobile's Fake Wallet.
- **Leave this validator (MWA sign and send).** On a stake account where the connected wallet is the stake
  authority (`staker`) and the stake is delegated and not deactivating, "Unstake (deactivate)" builds a legacy
  transaction with one Stake program `Deactivate` instruction (`core/StakeTx.kt`). It uses a fresh blockhash and
  runs `simulateTransaction` (`sigVerify=false`, `replaceRecentBlockhash=true`). A review screen explains it in
  plain English and lists the program, instruction, accounts, fee payer, blockhash and message hash. Signing is
  blocked if the simulation fails. A review older than 30 s is rebuilt and re-simulated before the wallet opens.
  After `signAndSendTransactions`, the app polls `getSignatureStatuses` until confirmed (60 s timeout) and links
  the transaction on Solscan.
- **Seeker card.** If the wallet holds SKR or has SKR staked to Guardians, the report shows the total, the staked
  part and the USD value (CoinGecko
  `simple/token_price/solana` for mint `SKRbvo6Gf7GondiT3BbTfuRDPqLWei4j2Qy2NPGZhW3`, with attribution). If it holds a
  Seeker Genesis Token, the card shows "Seeker Genesis Token ✓ (verified on-chain)". The check reads the wallet's
  Token-2022 NFTs with `getMultipleAccounts` and looks for a `tokenGroupMember` extension whose group is the Seeker
  Genesis Token collection `GT22s89nU4iWFkNXj1Bw6uYhJJWDRPpShHt4Bk8f99Te`. Staked SKR is read from the SKR staking
  program `SKRskrmtL83pcL4YqLWt6iPefDqwXQWHSw9S9vz94BZ` (`getProgramAccounts` on the user's stake accounts, shares ×
  the config's share price; the raw layout was decoded from mainnet accounts, see `data/SkrStaking.kt`).
- **Commission really charged.** For each of the last 4 closed epochs: commission paid to the vote account
  (`getInflationReward`) divided by its gross reward (`epochCredits`). It needs no transaction history and no
  trust in what the validator displays. If the commission goes to another account, the app says it cannot tell.
- **Your rewards.** Kept apart on screen: *actual* (paid), *expected* and *missed* (estimates, only when a validator repeatedly
  showed less than it charged), and *at risk* (a forecast, not a loss). Method and accuracy:
  [docs/REWARD_CALCULATION.md](docs/REWARD_CALCULATION.md).
- **Per-stake-account health score (0-100)** with plain-language flags: offline validator, weak voting, high
  commission, scheduled increase, repeated commission pattern, no reward paid last epoch, one of the largest validators, not earning.
- **Evidence instead of accusations.** Six kinds of statement: commission changed, scheduled increase, effective increase,
  repeated pattern, confirmed reward reduction, insufficient data. Each has its source, epoch and confidence. They describe
  numbers, not intent.
- **Validator detail.** Shown, charged and already fixed next rates, commission changes, and Solscan links.
- **LST exit check.** For LSTs in the wallet: price in SOL, USD value, top pool and an *estimated* exit price impact.
- **Watch list (up to 5 addresses).** A background check, about hourly, posts local notifications when a validator goes
  offline or its commission rises. The alert says from which epoch the new rate applies and the last epoch in which
  unstaking still avoids it. Alerts are deduplicated per validator, epoch and kind. The Alerts screen shows when the last
  complete check ran, keeps a history, and has a minimum raise size, quiet hours and a test notification (1.2.0).
- **Works with partial data.** Results appear in stages, closed epochs are cached on the phone, and the last report opens
  without a network, marked with its time. Missing data is shown as unavailable, never as 0.
- **Epoch card and healthy streak.** "Epoch N, ends in ~X h", plus a counter of consecutive epochs in which every
  earning stake account of a watched wallet scored 80 or more.

## How CoinGecko data is used

| Data | Source | Use |
|---|---|---|
| SOL/USD | CoinGecko `simple/price` (keyless) | USD totals for stake and holdings |
| SKR/USD | CoinGecko `simple/token_price/solana` (keyless) | Value of the wallet's SKR on the Seeker card |
| Token price, symbol, name | GeckoTerminal `tokens/multi` (keyless) | Identify LSTs among the wallet's tokens |
| LST price in SOL, pool list and reserves | GeckoTerminal token pools (keyless) | Price in SOL from the largest SOL pool; pool liquidity |

A token counts as an LST if its price in SOL is between 1.0 and 2.5.

**Exit-impact figure is an estimate.** It models the top SOL pool as a constant-product pool whose SOL side is half
of the pool's USD reserve and computes `value / (reserve/2 + value)`. It ignores fees, concentrated liquidity, other
pools and aggregator routing, so the real impact can be lower or higher. The UI labels it "(estimate)" and flags an
exit as risky when the estimate exceeds 1% or no pool liquidity data exists. It is not a quote.

Attribution (CoinGecko attribution guide): every place that shows a CoinGecko price (USD totals, LST section,
rewards in USD, Seeker card) has a tappable "Price data by CoinGecko" link to https://www.coingecko.com. Every LST card
has "Pool data: GeckoTerminal by CoinGecko". Settings credits CoinGecko, GeckoTerminal and Solana JSON-RPC. All
endpoints are keyless, and the APK contains no API key.

## Health score rules

Applied per stake account (`core/Health.kt`, `core/CommissionScore.kt`). The rules are the same for every
validator.
Integers only.

| Situation | Result |
|---|---|
| Not delegated / fully deactivated | No score ("not earning") |
| Validator not in current validator list | Score 0 |
| Validator delinquent (offline) | Score 0 |
| Otherwise | Start at 100, then subtract below, clamp to 0-100 |
| Credits per SOL last epoch below 95% of the median | minus (95 - pct) x 2, capped at 40 |
| Fully active last epoch but no reward paid (skipped while rewards cannot be read) | minus 20 |
| Validator is in the superminority (smallest set of top validators holding over 1/3 of stake) | minus 10 |

Activating and deactivating accounts get an informational flag, no penalty.

Then the commission that applies is taken into account, not the one displayed:

| Commission | Result |
|---|---|
| Charged 90% or more, or a repeated pattern | Score at most 10 |
| Charged 50% or more | Score at most 40 |
| Increase to 50% or more is scheduled | minus 30 |
| Increase by 10 points or more is scheduled | minus 15 |
| Smaller increase, or no payout data | Note, no penalty |

A **repeated pattern** needs at least 3 epochs that started at a rate 10 points or more above the lowest one shown later in the same
epoch, and at least 2 raises of that size.

**Healthy streak:** +1 per new epoch in which every earning stake account scores 80 or more, otherwise reset to 0.

## Privacy and safety
- No private keys are ever handled. All signing happens in the wallet app over MWA.
- The app asks for exactly two kinds of signature, each started by the user after the full content is shown:
  the verify-wallet message, and the simulated Stake `Deactivate` transaction. Nothing else is ever sent to the
  wallet. No durable nonces, and nothing is pre-signed.
- No server and no Firebase. Nothing is sent anywhere except the data APIs below.
- Network calls go from the phone to the Solana JSON-RPC (default `https://api.mainnet-beta.solana.com`,
  configurable in Settings) and to keyless CoinGecko / GeckoTerminal endpoints.
- The RPC URL (which may contain a private API key) stays on the phone, and URLs are never included in logs or
  error messages.
- Permissions: `INTERNET`, `POST_NOTIFICATIONS` (plus what WorkManager adds).

## Architecture

```
 Seeker phone (everything runs here)
 +---------------------------------------------------------+
 | ui/ (Compose): Home, Validators, Rewards, Alerts, ...   |
 |        |                        ^                       |
 |        v                        | local notifications   |
 | ViewModel                 watch/ (WorkManager, hourly)  |
 |        |                        |                       |
 |        v                        v                       |
 | data/ Repository, SolanaRpc, CoinGecko, ResponseCache   |
 |        |                                                |
 |        v                                                |
 | core/ (pure Kotlin, unit-tested): Commission, Rewards,  |
 |   Health, CommissionScore, Accounts, Watch              |
 +--------|----------------------------|-------------------+
          v                            v
   Solana public RPC            CoinGecko / GeckoTerminal
   (configurable)               (keyless)
```

## Setup, build and test
Requirements: JDK 17 and the Android SDK (platform 35, build-tools 35). No API keys are needed;
`.env.example` lists the only optional settings.

```
export ANDROID_HOME=~/android-sdk          # your SDK path
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

The debug APK is written to `app/build/outputs/apk/debug/`. Live tests that call the real public RPC and
CoinGecko are skipped by default. To run them:

```
STAKEHEALTH_LIVE=1 ./gradlew :app:testDebugUnitTest
```

A signed release build reads its keystore from a properties file outside the repo
(`STAKEHEALTH_KEYSTORE_PROPERTIES=/path/keystore.properties ./gradlew :app:assembleRelease`).

## How Solana Mobile is used
- **Mobile Wallet Adapter** (`com.solanamobile:mobile-wallet-adapter-clientlib-ktx`, the library the official Kotlin
  template wires up): *Connect wallet* (authorize, read the public key), *Sign to verify this wallet*
  (`signMessagesDetached`, verified on the device with Ed25519), and *Unstake (deactivate)*
  (`signAndSendTransactions` of a Stake program Deactivate transaction that is simulated and explained first).
  On a Seeker the wallet is Seed Vault; any MWA wallet works, including Solana Mobile's Fake Wallet for testing.
- **Phone-only features:** local push notifications from an hourly background check (WorkManager) that report
  a scheduled commission raise or an offline validator, plus a healthy-epoch streak.
- **Seeker-specific:** SKR balance (wallet + staked to Guardians) valued with CoinGecko and an on-chain check for the Seeker Genesis Token
  (Token-2022 group membership).
- **On-chain data:** stake and vote accounts decoded from raw bytes, commission-change transactions of the
  validator's withdraw authority, inflation rewards, epoch timing, all read from Solana JSON-RPC on the phone.

## Screenshots
Taken on a Solana Seeker (mainnet, 15 Dec 2026).

| Commission cycle detected (0.1.0 wording) | Sign to verify (MWA) | Stake report + unstake |
|---|---|---|
| <img src="screenshots/Screenshot_3.png" width="260"> | <img src="screenshots/Screenshot_11.png" width="260"> | <img src="screenshots/Screenshot_22.png" width="260"> |

## What was built during the hackathon
Everything in this repository was written from 5 Dec 2026 onward. It started as a stake-health research
prototype in Rust (not included) on 5 Dec; the Android app was built 7–15 Dec. We did not scaffold it with
`npx solana-mobile create` (our build machine has no Node and the current Kotlin template needs a newer
toolchain), so the project uses its own Gradle setup with the same official MWA client library.

## Limitations
- **Speed.** Measured from a server on the free public RPC, 10 cold checks each, 2026-12-24 (p50 / p95): first information
  0.3 / 0.5 s for a validator and 0.6 / 0.6 s for a wallet with 3 stake accounts; charged commission and rewards
  4.3 / 7.3 s and 5.3 / 6.4 s. The transaction history takes about 30 s, because the public RPC limits those calls. A saved report opens
  in about 0.05 s. Times on a phone will differ.
- **History depth.** The commission history covers the last 25 transactions of the current withdraw authority. The charged
  rate does not depend on it.
- **Excluding MEV.** Jito tips and their separate commission are not included.
- **Reward data.** Public RPC nodes prune old epochs, and right after an epoch starts last-epoch rewards cannot be
  read; the "no reward" rule is skipped then.
- **Wallets with more than 200 stake accounts** are refused (they look like stake pools or custodians).
- **Background alerts** use WorkManager, which is not exact. Doze can delay checks, so an alert is not
  guaranteed to arrive by a given time. Alerts are checked about hourly, not instantly.
- A low score is a prompt to look, not proof of intent.

## License
MIT. See `LICENSE`.
