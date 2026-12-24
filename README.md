# Stake Health

An Android app for the Solana Seeker phone that answers one question: **is your staked SOL actually earning?**
It reads your stake accounts and your liquid staking tokens (LSTs) straight from the chain, scores each validator,
and notifies you when a validator you watch raises its commission or goes offline. Built for the "Long Tail: Seeker
Mobile Apps with CoinGecko Data" hackathon (Superteam Earn).

**Demo video (Seeker, mainnet):** https://youtube.com/shorts/2uPSAvL8y2E

**Download APK:** [apk/stake-health-0.2.1.apk](apk/stake-health-0.2.1.apk) (signed release 0.2.1, SHA-256 `e51507cb5afbcafe62de1b5b6cfc78854f510949aa6f362be449d02e3ad235c0`). 0.2.x adds the Seeker card (SKR in the wallet and staked to Guardians, Seeker Genesis Token). The demo video shows 0.1.0, which is still in `apk/`.

Package `app.stakehealth.seeker`. No keys in the app, no backend. The wallet signs
only in two flows the user starts, and the app shows exactly what will be signed before each.

## Known errors in 0.2.1

Corrected on 2026-12-24 after an audit of our own release. The APK in this repository still contains these errors; a
fixed version is in development.

1. **Wrong timing.** The app, the demo video and earlier versions of this README said that a commission raise takes the
   rewards paid at the end of the same epoch. That is wrong. Since epoch 991
   ([SIMD-0249](https://github.com/solana-foundation/solana-improvement-documents/blob/main/proposals/0249-delay-commission-updates.md))
   a raise made in epoch N first applies to the rewards of epoch N+2. Ignore the "rewards are paid in ~X h" text in
   alerts. A validator that keeps toggling its commission may already be charging the higher rate.
2. **Ordinary raises are called a "commission rug".** Any raise in the current epoch, even 0% to 5%, gets the ACTIVE
   verdict and a score of 10 at most. A raise alone is not evidence of abuse.
3. **"Rewards lost" is about 2x too high.** It assumes 400 ms slots; mainnet has targeted 200 ms since epoch 1052. It
   also counts cycles instead of reading what was paid, so treat the figure as unreliable.
4. **"Commission raised since your last reward" never appears**, because the RPC no longer returns that field.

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

Stake Health checks the commission *history*, not only the current number.

## Features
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
- **Rewards lost (estimate, [unreliable in 0.2.1](#known-errors-in-021)).** For stake at a validator with detected cycles
  (one epoch per cycle), or with no reward last epoch: stake × staker inflation rate (`getInflationRate().validator`) ÷ staked share of supply (sum of
  `activatedStake` / `getSupply().total`) × epoch length in years (slots × a fixed 400 ms / 365.25 days) ×
  epochs lost. Shown as "≈ X SOL ≈ $Y lost in the last N epochs (estimate; price: CoinGecko)".
- **Per-stake-account health score (0-100)** with plain-language flags: offline validator, weak voting, commission
  raised, high commission, no reward paid last epoch, one of the largest validators, not earning.
- **Commission cycle check (called "commission rug" in 0.2.1).** Reads the validator's withdraw authority from its vote account, then the
  authority's recent transactions, and finds raise-before / lower-after-the-epoch-boundary cycles. Verdicts: none,
  warning, systematic, active. A verdict describes a pattern, not intent.
- **Validator detail.** Commission timeline with raise/lower pairs highlighted, and Solscan links.
- **LST exit check.** For LSTs in the wallet: price in SOL, USD value, top pool and an *estimated* exit price impact.
- **Watch list (up to 5 addresses).** An hourly background check posts local notifications when a validator goes
  offline, raises its commission, or when the verdict turns active. The "rewards are paid in ~X h" text in these alerts is
  [wrong](#known-errors-in-021). Alerts are deduplicated per validator, epoch and kind.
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
rewards-lost estimate, Seeker card) has a tappable "Price data by CoinGecko" link to https://www.coingecko.com. Every LST card
has "Pool data: GeckoTerminal by CoinGecko". Settings credits CoinGecko, GeckoTerminal and Solana JSON-RPC. All
endpoints are keyless, and the APK contains no API key.

## Health score rules

Applied per stake account (`core/Health.kt`; a port of our Rust research prototype's `assess`).
Integers only.

| Situation | Result |
|---|---|
| Not delegated / fully deactivated | No score ("not earning") |
| Validator not in current validator list | Score 0 |
| Validator delinquent (offline) | Score 0 |
| Otherwise | Start at 100, then subtract below, clamp to 0-100 |
| Credits per SOL last epoch below 95% of the median | minus (95 - pct) x 2, capped at 40 |
| Commission higher than at the last reward (never fires, see known errors) | minus 30 |
| Commission 50% or more | minus 30 |
| Fully active last epoch but no reward paid (skipped while rewards cannot be read) | minus 20 |
| Validator is in the superminority (smallest set of top validators holding over 1/3 of stake) | minus 10 |

Activating and deactivating accounts get an informational flag, no penalty.

**Rug adjustment** (`core/RugScore.kt`): verdict SYSTEMATIC or ACTIVE caps the score at 10. Verdict WARNING
subtracts 30. NONE changes nothing.

**Rug verdict** (`core/RugDetector.kt`): a cycle is a commission raise in epoch N followed by a lower in epoch N+1
within the first 100,000 slots (23.1% of an epoch). One cycle is WARNING, two or more is SYSTEMATIC. ACTIVE means
the latest change is a raise in the current epoch with no lowering yet, which wrongly includes ordinary raises (see
[known errors](#known-errors-in-021)).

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
 | ui/ (Compose): Home, Report, Validator, Settings, epoch |
 |        |                        ^                       |
 |        v                        | local notifications   |
 | ViewModel                 watch/ (WorkManager, hourly)  |
 |        |                        |                       |
 |        v                        v                       |
 | data/ Repository, SolanaRpc, CoinGecko                  |
 |        |                                                |
 |        v                                                |
 | core/ (pure Kotlin, unit-tested): Health, RugScore,     |
 |   RugDetector, CommissionHistory, Accounts, Watch       |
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
  a commission raise or an offline validator, plus a healthy-epoch streak.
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
- **Speed.** The free public RPC is rate-limited. A full check takes about 30 s, and up to a minute under load. On
  the public RPC `getTransaction` calls are paced at about one per second. A private RPC (Settings) is much faster.
- **History depth.** Rug detection reads only the last 25 transactions of the withdraw authority. If the oldest
  change in that window has an unknown previous value, it counts as a raise only when the next change lowers it.
- **Reward data.** Public RPC nodes prune old epochs, and right after an epoch starts last-epoch rewards cannot be
  read; the "no reward" rule is skipped then.
- **Wallets with more than 200 stake accounts** are refused (they look like stake pools or custodians).
- **Background alerts** use WorkManager, which is not exact. Doze can delay checks, so an alert is not
  guaranteed to arrive by a given time. Alerts are checked about hourly, not instantly.
- A low score is a prompt to look, not proof of intent.

## License
MIT. See `LICENSE`.
