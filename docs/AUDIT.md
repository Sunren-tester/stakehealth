# Stake Health 0.2.1: technical audit

> This audit describes version 0.2.1. What 1.1.0 fixes: [KNOWN_ISSUES.md](KNOWN_ISSUES.md).

Russian summary: [AUDIT_RU.md](AUDIT_RU.md). Open defects: [KNOWN_ISSUES.md](KNOWN_ISSUES.md). Commission rules: [COMMISSION_RESEARCH.md](COMMISSION_RESEARCH.md).

Repo `this repository`, branch `stake-health-v2`, commit `16c5aa4`. Audited 2026-12-23. The repo was not modified. All 29 main and 23 test Kotlin files were read.

**How to read the evidence**
- **[RUN]**: executed. Either the repo's Gradle tasks, a scratch copy in `/tmp/shaudit/copy` with extra tests added, or read-only RPC calls to `api.mainnet-beta.solana.com` (epoch 1123, node 4.5.1).
- **[READ]**: concluded from source only. External protocol sources are Agave `master` and SIMD-0249.
- Nothing was signed or sent. No physical device was used.
- Paths are relative to `app/src/main/java/app/stakehealth/seeker/` unless they start with `app/`. `core/Watch.kt` (logic) and `watch/Watch.kt` (Android) are different files.

## 0. Protocol facts that the code gets wrong or does not know

| Fact | How checked | Effect on the app |
|---|---|---|
| SIMD-0249 (delay commission updates) is active since epoch 991. Rewards of epoch E use the commission stored at the **start of E-1**. | [RUN] feature account; [READ] SIMD text and Agave reward code | A raise made in epoch N first affects rewards of N+2, paid at the start of N+3. It does **not** apply at the coming boundary. |
| SIMD-0249 also removes the "raise only in the first half of the epoch" rule. | [READ] SIMD text | Raises are now possible at any slot. |
| The rug by `5AC692sp…` still works. It lowers about 450 slots *after* each boundary, so every start-of-epoch snapshot is 100%. | [RUN] withdrawer signatures for epochs 1092-1123; its four largest active stakes got `null` rewards in 1119 and 1122 | The detector's cycle idea still finds it. The timing text and the lost-epoch attribution are wrong. |
| Slot time is about 215 ms, not 400 ms; the 200 ms feature is active since epoch 1052. `slots_per_year` was raised with it. | [RUN] performance samples (279 slots per 60 s), feature account; [READ] Agave `slot_params.rs` | Reward estimate is 2x too high (H1). Blockhash life is about 32 s (H8). The 400 ms fallback is wrong. |
| `getInflationReward` returns `commission: null`. | [RUN] 631 of 631 non-null rewards, epoch 1122 | The "commission raised" health rule never fires (H3). |
| Vote credits now scale with stake (median 147,478 credits per SOL; 5th-95th percentile band is narrow). | [RUN] `getVoteAccounts` | "Credits per staked SOL" (`core/Health.kt:21-25`) is a sensible metric today. 156 of 640 staked validators fall below the 95% line. |
| Only the authorized withdrawer can sign a commission update. | [READ] Agave `vote_state/mod.rs`, `update_commission` | Reading the withdrawer's signatures is the right source, but only for the *current* withdrawer (M1). |
| No validator uses a non-whole-percent commission today (0 of 690). Block revenue sharing (SIMD-0123) is not active. | [RUN] | Bps truncation and commission-kind bugs are latent, not live (M3, M4). |

## A. Feature table

| Feature | Status | Evidence |
|---|---|---|
| Address check, wallet vs vote routing | Implemented and verified | `data/Repository.kt:239-247`; `RepositoryTest` [RUN]. A pasted stake-account or identity address is treated as a wallet (L3). |
| Stake account decoding | Implemented and verified | `core/Accounts.kt:63-86`; real-account fixtures [RUN]; live run found 3 accounts [RUN] |
| Vote account decoding (V1_14_11, V3, V4) | Implemented and verified | `core/Accounts.kt:103-126`; live V4 fixture [RUN] |
| Commission-rug: completed raise/lower cycle | Partially implemented | `core/RugDetector.kt:54-65`. Real pattern found on fixtures [RUN]; easy to evade (H4) |
| Commission-rug: "ACTIVE" verdict | Broken | `core/RugDetector.kt:67-76`. Any ordinary raise is a rug [RUN] (C1); timing text wrong (C2) |
| Rug check on the default public RPC | Partially implemented | See H6 for live results |
| Health score | Partially implemented | `core/Health.kt:83-134`. Rules run as coded [RUN]; one rule is dead (H3), scale is misleading at 100% commission (H5) |
| Lost-rewards estimate | Broken | `core/RewardsLost.kt:47-71`, `data/Repository.kt:341-349,366` [RUN] (H1, H2) |
| Yield / APY shown to the user | Missing | The yield exists only inside `RewardModel` (`core/RewardsLost.kt:29-30`); no APY, no reward history |
| Rewards read for last epoch | Implemented and verified | `data/SolanaRpc.kt:248-264`; unknown is kept apart from zero, `Repository.kt:312-322` [RUN in tests] |
| MWA connect | Implemented but unverified | `MainActivity.kt:97-117`. README screenshots show it on a Seeker; not re-run here |
| Seed Vault | Implemented but unverified | No direct integration; it is reached only as the MWA wallet (`MainActivity.kt:83-91`) |
| Sign message and verify | Partially implemented | `core/WalletProof.kt`, `ui/StakeHealthViewModel.kt:238-263`. Ed25519 check passes an RFC 8032 vector [RUN]. The proof protects nothing (M7) |
| Unstake transaction build and simulation | Implemented and verified | `core/StakeTx.kt:41-73`, `data/StakeActions.kt:66-89`. Byte vector test [RUN]; live mainnet simulation `err=null`, 11,189 units [RUN] |
| Unstake sign, send, confirm | Implemented but unverified | `MainActivity.kt:136-144`, `StakeActions.kt:92-105`. Only faked in tests |
| Withdraw / redelegate after unstake | Missing | Only `Deactivate` exists (`core/StakeTx.kt:12`) |
| Watch list (max 5) | Implemented and verified | `core/Watch.kt:271-279`; tests [RUN] |
| Hourly background check | Implemented but unverified | `watch/Watch.kt:57-86`. Logic is tested; scheduling is not |
| Local notifications | Implemented but unverified | `watch/Watch.kt:105-128`; no Android test |
| Healthy-epoch streak | Partially implemented | `core/Watch.kt:294-302`. Skipped epochs still count as "in a row" (L6) |
| LST detection and exit estimate | Partially implemented | `Repository.kt:197-233`. Price-band heuristic only (M9) |
| SKR balance and staked SKR | Implemented but unverified | `data/SkrStaking.kt`. Real fixtures decode [RUN]; the layout is reverse-engineered, unpublished |
| Seeker Genesis Token check | Implemented but unverified | `Repository.kt:459-464`; mocked test only |
| CoinGecko / GeckoTerminal prices | Implemented and verified | `data/CoinGecko.kt`; mock tests [RUN]; live endpoints not called here |
| Custom RPC URL | Partially implemented | https and host only, `ui/Format.kt:53-56`; no cluster check (M6) |
| Home, report, validator, settings, unstake screens | Implemented but unverified | `ui/App.kt:80-91`; no Compose UI tests |
| Notification tap opens the address | Implemented but unverified | `MainActivity.kt:76-80` |
| Deep links (URL scheme / app links) | Missing | Only MAIN/LAUNCHER, `app/src/main/AndroidManifest.xml:19-22` |
| State after process death | Missing | No `SavedStateHandle` or `rememberSaveable` anywhere (grep) |
| Offline / cached report | Missing | Only recents, RPC URL and watch state are stored |
| Localisation | Partially implemented | Strings are in resources, English only; several hard-coded (L1) |
| Accessibility | Partially implemented | Colour contrast is good (5.2:1 or better, computed); semantics missing (L2) |
| Privacy policy and terms links | Missing | No match in `app/src/main` |

## B. Defects


### Critical

**C1. Any ordinary commission raise is reported as a commission rug.** `core/RugDetector.kt:67-76`, `core/RugScore.kt:24`, `core/Watch.kt:208-220`
- ACTIVE needs only "the latest change is a raise, in the current epoch". Size, history and prior cycles are ignored.
- [RUN] `0 -> 5%` this epoch gives ACTIVE, score 100 becomes 10. `5 -> 6%` gives the same. The existing test `legitRaiseInCurrentEpochIsActiveOnlyWhenPreviousKnown` asserts this behaviour.
- The user sees a red banner "has raised its commission … right before rewards are paid. It did this 0 times before" (`strings.xml:116`) and a push titled "Commission rug in progress" (`strings.xml:141`). This publicly accuses honest validators.
- Related: `5->6->5` twice gives SYSTEMATIC and a score of 10 [RUN]. The size of the raise never matters.
- Fix: split into `RAISED` (neutral notice), `SUSPICIOUS` (large raise, or raise after earlier cycles) and `SYSTEMATIC`. Require a minimum size. Reword all rug texts to facts.

**C2. Reward timing is wrong since SIMD-0249, so alerts state a false deadline.** `core/Watch.kt:27-35,112-120,212-228`, `ui/Texts.kt:86-99`, `strings.xml:116,140,143,158,192`; README lines 17-18 and 184
- The app says rewards are paid "at epoch end in ~X h" at the raised rate. A raise in epoch N first counts for rewards of epoch N+2.
- Scenario: a validator goes 0 -> 100% today. The app says the user has about 13 h. In fact, deactivating before the end of N+1 avoids the raised rate entirely.
- The "late in epoch" test is also wrong for the known case. Its raises land at slot index 211,688-212,140, just under half of 432,000. [RUN] `isSecondHalfOfCurrentEpoch` returns false for 211,728, so the "late" text never fires for the validator it was written for. The passing test uses `211_700 + 10_000`.
- Fix: model the effective commission per epoch from start-of-epoch snapshots. Show "applies to rewards of epoch N+2" and the last safe epoch to leave. Remove `lateInEpoch`.

### High

**H1. Lost-reward estimate is about 2x too high.** `data/Repository.kt:347-348,493`, `core/RewardsLost.kt:25-30`
- The model fixes 400 ms per slot. The chain now uses `slots_per_year` for 200 ms slots.
- [RUN] Model: 0.0295% per epoch. Three real accounts, epochs 1120-1122: 0.0137%-0.0155%. With 200 ms the model gives 0.0147%, which matches.
- README line 60 says "measured slot time"; the code does not do that.
- Fix: take the rate from real rewards of a 0%-commission reference, or a slot-parameter table by epoch.

**H2. Lost rewards = current stake x number of cycles.** `core/RewardsLost.kt:55-71`, `Repository.kt:366`
- Activation epoch is ignored. [RUN] Stake activated in 1122 at a validator with 12 cycles shows 12 epochs lost, 0.353 SOL per 100 SOL. The true loss so far is zero.
- A raise from 5% to 10% counts as a 100% loss. The validator's normal commission is not deducted.
- A cycle does not equal a lost epoch under SIMD-0249. The text "in the last N epochs" (`strings.xml:70`) is false when cycles are old or non-consecutive.
- Actual rewards are never consulted, even when last epoch paid normally.
- Fix: per epoch, compare the real reward with the expected one, for epochs after activation only. If history is pruned, show nothing.

**H3. The "commission raised since your last reward" rule never fires.** `core/Health.kt:114-118`, `data/SolanaRpc.kt:260`
- It depends on `commission` in `getInflationReward`, which is now always null. [RUN] 5% -> 10% with a null reward commission scores 100 with no flags.
- Tests pass because the mock returns `commission` (`MockChain.kt:188-189`).
- Fix: compare with stored commission history or last-seen values. Read `commissionBps` if a node supplies it.

**H4. The rug detector is easy to evade and misses real cases.** `core/RugDetector.kt:55-65`, `Repository.kt:37,416`
- [RUN] Sending the 100% update twice gives NONE, because only adjacent changes are compared and the repeat is not a raise.
- [RUN] Lowering at slot index 100,000 or later gives NONE. Holding across two boundaries is not a cycle either. Withdrawer signatures suggest that the real validator held from 1109 to 1111; the transaction contents were not checked.
- [RUN] A single 0 -> 100% change with unknown prior value gives NONE on the report screen, although the current commission is known.
- Only the last 25 signatures of the withdrawer are read. Any 25 transactions that mention that address push the history out; anyone can send them. There is no paging, and failed transactions use up the limit.
- Fix: rebuild the commission at each epoch start and flag "high at boundary, low in between". Page with `before` until a target epoch. State the coverage on screen.

**H5. A validator that takes everything can score 50-70.** `core/Health.kt:119-128`
- [RUN] Openly at 100% with no reward: score 50 (band FAIR). With rewards unknown: 70. At 49%: 100 with no flags. 73 of 690 validators are at 100% [RUN].
- The same cause is penalised by several rules: HighCommission -30, NoReward -20, then a possible rug penalty.
- Fix: commission as one graded component. Cap at 0-10 when commission is 95% or more. Return "insufficient data" instead of a high score when inputs are missing.

**H6. The rug check depends on a tiny shared quota and discards everything on one failure.** `Repository.kt:415-420`, `data/SolanaRpc.kt:139,449`
- Up to 25 `getTransaction` calls per withdrawer at 1.05 s spacing. The free limit is 10 per 10 s per IP [RUN: `x-ratelimit-method-limit: 10`].
- If one of the 25 fails, `awaitAll` drops all 25 and the verdict becomes null ("skipped").
- [RUN] App code against `5AC692sp...` on the default RPC, in a scratch copy: 7 attempts, 1 verdict (SYSTEMATIC, 12 cycles, 57 s, 50 requests, 20 of them HTTP 429). The 6 null results took 81-87 s; the 5 with request counts made 116-131 requests, 101-119 of them 429.
- Caveat: 4 of the 7 attempts overlapped another script on the same IP, and contention is not excluded for the other 3. This is not a clean failure rate.
- [RUN] Control from the same IP, later: strictly sequential `getTransaction` at 1.05 s gave 25 of 25 OK in each of 2 runs, with no 429. So the quota itself allows the check.
- Likely amplifier, from reading and not proven: only the first attempt is paced (`SolanaRpc.kt:165`). Retries in `Http.kt:48-73` bypass the pacing, so one 429 can start a retry storm.
- Minimum time is about 25 s per distinct withdrawer: 3 validators about 78 s, 10 validators about 4.4 min. The UI promises "up to a minute" (`strings.xml:30`).
- A new `SolanaRpc` is built per check (`MainActivity.kt:46,50`; `watch/Watch.kt:78`), so pacing is not shared with the worker or the unstake flow.
- Fix: send retries through the same pacer, or fetch sequentially; keep partial results; cache transactions by signature for good (they never change); share one client; load history lazily per validator.

**H7. The wallet is told the app is `https://github.com`.** `MainActivity.kt:86-87,160`
- The identity URI is a domain the project does not own, and the relative icon `favicon.ico` resolves to GitHub's icon.
- Wallets cannot verify the app, and the approval screen is misleading. It is also a likely store-review question.
- Fix: own domain, own icon, and Digital Asset Links for the release certificate. Needs an owner decision on the domain

**H8. The unstake review can hold an almost expired blockhash.** `ui/StakeHealthViewModel.kt:176,310`, `data/StakeActions.kt:92-105`
- [RUN] A new blockhash is valid for about 149 more blocks. At 215 ms that is about 32 s. The app accepts a plan up to 30 s old, *then* opens the wallet.
- Scenario: the user reads the review for 25 s and approves in the wallet after 10 s. The transaction expires unless the wallet replaces the blockhash.
- `lastValidBlockHeight` is stored but never used, so an expired transaction shows a vague "not confirmed within 60 s".
- Fix: always fetch a new blockhash just before opening the wallet; use block height to report "expired, safe to retry".

**H9. History fails on version 1 transactions.** `data/SolanaRpc.kt` `getTransactionParsed` (added by the lead after the code audit)
- The app sends `maxSupportedTransactionVersion: 0`. Mainnet already has version 1 transactions, and the RPC answers -32015 for them.
- [RUN] Seen while reading the withdraw-authority history of validator `Ec55Bot…`. Together with H6, one such transaction drops the whole rug check for that validator.
- Fix: send 1, and treat an unreadable transaction as a gap in coverage.

### Medium

**M1. Background check can lose or miss commission changes.** `data/WatchData.kt:28,217-232`
- The withdrawer is cached forever. After the withdraw authority changes, the app keeps watching the old key.
- Only 5 signatures are read. If more arrived, the cursor still jumps to the newest and the gap is never read.
- A `null` transaction (not yet available) is treated as "no change" and skipped for good.
- The `getVoteAccounts` comparison (`core/Watch.kt:203`) still catches raises that last until the next check.
- Fix: re-read the vote account each run, page to the cursor, stop the cursor at the first unread signature.

**M2. Alerts can be lost without notice.** `watch/Watch.kt:82-84,105-106`, `core/Watch.kt:250-254`
- An alert is marked as seen before posting. If permission is missing, or the process dies, it never appears.
- `canPost` (`watch/Watch.kt:101-103`) ignores disabled app notifications on Android 12 and lower, and disabled channels.
- Fix: mark as seen after posting; use `areNotificationsEnabled` and channel importance; keep an in-app alert list.

**M3. Block-revenue commission is read as inflation commission.** `core/CommissionHistory.kt:44-50`
- [RUN] `updateCommissionBps` with `commissionKind: BlockRevenue` and 10,000 bps becomes "commission 100%". It would trigger a false rug once SIMD-0123 is activated.
- Fix: keep only inflation-reward updates here; track block revenue separately.

**M4. Basis points are truncated.** `core/CommissionHistory.kt:49`, `core/Accounts.kt:41`
- [RUN] 500 -> 599 bps reads as 5 -> 5: no change seen. RPC rounds *up* to 6%, so history and current value disagree.
- Fix: use bps everywhere, including `inflationRewardsCommissionBps`.

**M5. No visible sign that monitoring is alive.** `watch/Watch.kt:63-81`
- Periodic work needs a network and is subject to Doze and app-standby limits, so gaps can be many hours for a rarely opened app. README line 212 says "tens of minutes".
- State is saved only at the end of a run. One stuck RPC call can take 8 attempts of up to 90 s (`data/Http.kt:20`, `SolanaRpc.kt:471`), longer than WorkManager's 10-minute limit. Then nothing is saved.
- After two retries the worker reports success (`watch/Watch.kt:80`), so failures are hidden.
- Reboot is covered by WorkManager's own receiver (present in the APK manifest [RUN]).
- Fix: show "last checked", save per entry, shorter background retry policy, battery guidance.

**M6. A custom RPC is trusted completely.** `ui/Format.kt:53-56`, `StakeHealthViewModel.kt:414-422`, `data/Http.kt:56`
- No genesis-hash check: a devnet URL is accepted and shown as mainnet data. No connection test on save.
- Response size is unlimited. Accounts returned are not checked against the requested owner. JSON-RPC `id` is ignored.
- A valid-JSON but unexpected `result` causes a cast or JSON exception that `runCatchingRpc` does not catch (`Repository.kt:479-486`). The whole report fails with "Could not reach the network".
- Positive: https only, and error messages never contain the URL [RUN in tests].
- The URL, which may hold an API key, is in plain SharedPreferences (`StakeHealthViewModel.kt:44-51`). `allowBackup` is false.
- Fix: verify genesis hash, cap body size, typed parsing errors.

**M7. "Verify wallet" proves something, but protects nothing.** `core/WalletProof.kt:29-30`, `StakeHealthViewModel.kt:238-279`
- The nonce is created and checked on the same phone. It is not recorded, has no expiry, and is reused after a failure (`:242`).
- There is no domain, URI, chain or issue time in the message.
- The only result is a local `verified` flag. Alerts work without it (`ui/WatchUi.kt:35-50`), although the message says "Enable stake alerts".
- Fix: drop it, or use MWA Sign In With Solana and give it a purpose. If a server is ever added, the nonce must come from the server.

**M8. Wallet flows do not survive rotation or process death.** `MainActivity.kt:57,83,97-98`, `StakeHealthViewModel.kt:246-262,307-327`
- Connect runs in `lifecycleScope`, so recreating the activity cancels it.
- Signing runs in `viewModelScope` but keeps the old activity as `signer`. The old activity leaks, and its result callback is lost. [READ]
- If the process dies while the wallet is open, a sent transaction's signature is lost and Home is shown.
- Leaving a signing screen and opening another unstake lets the first flow overwrite the second one's state (`:319-325` update without checking the account).
- Fix: `SavedStateHandle`, stored pending transaction, per-account state.

**M9. LSTs are identified by price only.** `Repository.kt:198-207`, `data/CoinGecko.kt:83-84`
- Any token priced at 1.0-2.5 SOL in a SOL pool is called a liquid staking token.
- A real LST trading at 0.98 SOL disappears, exactly when the exit check matters.
- A failed pools call returns null without a warning (`CoinGecko.kt:113-117`).
- Fix: mint allow-list or stake-pool program check. Keep price for valuation only.

**M10. Bouncy Castle 1.77 has a known flaw in the function used.** `app/build.gradle.kts:99`, `core/WalletProof.kt:10-20`
- CVE-2024-30172: crafted Ed25519 signature and key can cause an infinite loop. Fixed in 1.78. Here the input comes from the wallet app the user picked, so practical risk is low.
- Fix: upgrade to a current release.

**M11. The release APK contains test components.** APK manifest [RUN]
- Three exported `androidx.test.core.app.InstrumentationActivityInvoker$…` activities and `REORDER_TASKS`. They come from `mobile-wallet-adapter-clientlib-ktx:2.0.7`, through `androidx.test.ext:junit-ktx` [RUN: dependency tree].
- Fix: exclude `androidx.test*` and `junit`, or upgrade the client library; add a manifest check to the build.

**M12. No code shrinking.** `app/build.gradle.kts:44`
- `isMinifyEnabled = false`. APK is 11.0 MB with 25.7 MB of dex, including all of Bouncy Castle.
- Fix: enable R8 and resource shrinking; test MWA and WorkManager afterwards.

**M13. Validators the user already left still cost time and raise banners.** `Repository.kt:305,325`, `ui/ReportScreen.kt:189-194`
- "Delegated" includes fully deactivated accounts, because their voter field stays set. Each costs up to 25 paced calls and can show "takes 100% of your rewards".
- Fix: skip deactivated accounts.

**M14. Credits are compared with the wrong epoch's stake.** `core/Health.kt:21-25`, `SolanaRpc.kt:64-65`
- Credits are from the last epoch, stake is from the current one. If a validator's stake doubles, its result reads about 50% and costs the full 40 points.
- Fix: use previous-epoch stake, stored locally, or skip after large stake changes.

**M15. The rug banner can state the wrong percentage.** `ui/Format.kt:116-117`
- [RUN] Old cycle at 100%, new raise to 10%: the text says "raised its commission to 100% this epoch".
- Fix: for a current raise, use the latest change.

**M16. "Leave this validator" stops halfway.** `strings.xml:88,90`, `core/StakeTx.kt:41`
- After deactivation the SOL earns nothing, and the app offers neither withdraw nor redelegate, nor says so clearly.
- Fix: add a warning now (). Withdraw and redelegate as a feature ().

### Low

- **L1. Hard-coded English.** `StakeActions.kt:38-40,67-72`; `Repository.kt:43-44,313-320,430,475`; `StakeHealthViewModel.kt:253`; `MainActivity.kt:127,140,148`; units in `Format.kt:78,82`; fixed comma grouping `Format.kt:119-127`; "432,000" in `strings.xml:178`. Ten plural warnings from lint.
- **L2. Accessibility.** Score badge has no label (`Theme.kt:52-67`), so a reader says only "10". The watch switch is not merged with its label (`WatchUi.kt:46-50`). No headings or live regions. Attribution links are visually short (`WalletUi.kt:36-42`).
- **L3. Unhelpful input handling.** A stake-account address shows "No stake accounts found" (`Repository.kt:240-246`).
- **L4. Status bar icons.** `enableEdgeToEdge()` with defaults (`MainActivity.kt:60`) follows the system theme, but the app is always dark (`Theme.kt:39`). Dark icons on a dark bar are likely in light mode.
- **L5. Exported entry with an address extra.** Any app can start a check of any address and add it to recents (`MainActivity.kt:76-80`). No funds at risk.
- **L6. Streak counts skipped epochs.** 101 then 104 counts as consecutive (`core/Watch.kt:297-300`, asserted in `StreakLogicTest`).
- **L7. "Total staked" includes idle and unstaked accounts.** `ui/Format.kt:62`.
- **L8. Same-slot changes are reversed.** Input is newest first and the sort is stable by slot only (`CommissionHistory.kt:58-59`).
- **L9. Delinquency alerts.** One per epoch, no recovery notice, and no alert when a validator disappears from the list (`core/Watch.kt:184-186`).
- **L10. Staked SKR failure looks like zero.** `Repository.kt:457`; only a note is added. Tokens being unstaked are not modelled.
- **L11. Disk write on the main thread.** `commit()` in `watch/Watch.kt:43`, called from `StakeHealthViewModel.kt:354-383`.
- **L12. Redundant RPC calls.** Four sequential `getProgramAccounts` per report (count, then data, `Repository.kt:280-283`).
- **L13. RPC error mapping.** -32004 ("block not available", often temporary) is treated as pruned (`SolanaRpc.kt:437`). A rate limit inside an HTTP 200 body is not retried.
- **L14. Wrong comment.** `RugDetector.kt:6` says 100,000 slots is about 6 h at 400 ms; that is 11.1 h (about 6 h at the real 215 ms).
- **L15. Only the first wallet account is used.** `MainActivity.kt:110`. Tokens are not saved between launches and there is no disconnect button.


## Topic notes

**Architecture.** One module with clear layers: `core` (pure Kotlin), `data`, `ui`, `watch`. Interfaces (`ReportSource`, `StakeTxSource`, `WatchStore`, `SettingsStore`, `WalletSigner`) make it testable. No rewrite is needed. Weak points: no cache or database, no dependency container, a 529-line view model covering five concerns, and stringly typed warnings. `core` uses `org.json` and Bouncy Castle, so a future SDK split needs a parser boundary.

**Navigation.** A list of `Screen` values in the view model (`StakeHealthViewModel.kt:59-67,107`). It survives rotation, not process death.

**RPC use per full report** (V validators, W withdrawers, n delegated accounts)

| Calls | Count |
|---|---|
| `getAccountInfo` | 1 + V |
| `getEpochInfo`, `getVoteAccounts`, performance samples, inflation rate, supply | 5 |
| `getProgramAccounts` (stake) | 4, sequential |
| `getTokenAccountsByOwner` | 2 |
| `getInflationReward` | one per 32 accounts |
| `getSignaturesForAddress` | W |
| `getTransaction` | up to 25 x W |
| SKR staking | 1-2, plus group checks |

- At most 4 requests in flight. No JSON-RPC batching. Vote accounts could use `getMultipleAccounts`.
- Retries: 7, exponential, `Retry-After` in seconds honoured, 20 s cap (`Http.kt:18-25,67-72`). Timeouts: 15 s connect, 60 s read, 90 s call. There is no overall deadline.
- Commitment is mostly the default (finalized). That is safe for scoring.
- `getVoteAccounts` is 315 KB (148 KB compressed) [RUN]: about 3.5 MB a day for hourly checks.

**CoinGecko / GeckoTerminal.** Keyless, 2 concurrent calls, failures become warnings, attribution shown. Limits are per IP, so shared mobile networks may be throttled. The comment "never routed through Double" (`CoinGecko.kt:19`) is not true for JSON numbers.

**Unstake safety.** Good: account re-read, owner and authority checked, simulation required, same-account check in the wallet session (`MainActivity.kt:146-150`), exact content shown. The app never sees keys.

**Secrets and logs.** No logging calls in main sources (grep). No API keys in repo files (grep); a pattern scan of the dex files found only library names. Release signing reads from outside the repo.

**Permissions in the APK.** INTERNET and POST_NOTIFICATIONS declared. WAKE_LOCK, ACCESS_NETWORK_STATE, RECEIVE_BOOT_COMPLETED and FOREGROUND_SERVICE come from WorkManager; REORDER_TASKS from the test library (M11).

**dApp Store gaps (code side).** The APK is signed (v2, RSA 4096) and its SHA-256 matches the README [RUN]. Before submission: H7, M11, C1/C2 wording, privacy policy and terms on public HTTPS pages (required by the submission docs) plus in-app links, open-source notices, and R8. Three APKs (33 MB) sit in git; use releases instead.

**Test quality.** Coverage of pure logic is good. Two mocks hide live defects: reward `commission` present (H3) and tests that assert C1 behaviour. There are no Android, Compose, WorkManager or MWA tests, and no CI configuration.

## C. Test and lint results

| Check | Result |
|---|---|
| `:app:testDebugUnitTest` [RUN] | 165 tests in 22 classes: 162 passed, 0 failed, 3 skipped (`LiveSmokeTest`, opt-in) |
| `:app:lintDebug` [RUN] | 0 errors, 20 warnings: PluralsCandidate 10, GradleDependency 7, ApplySharedPref 1, DataExtractionRules 1, ObsoleteSdkInt 1 |
| Live `deactivateTransactionSimulates` (scratch copy) [RUN] | Passed: simulation OK, 175-byte message, not signed |
| Live `voteAccountCheckOpensTheValidatorReport` (scratch copy) [RUN] | Failed: verdict null after 82.7 s, while another process used the same IP quota |
| Live rug check through app code, `AuditLive` (scratch copy) [RUN] | 1 verdict in 6 runs; 1 in 7 with the row above. Quota was shared for at least 4 of the 7. Sequential control: 25 of 25 OK in both runs. See H6 |
| Live `reportForAWalletStakedWithTheRugger` | Not run (it calls CoinGecko, outside the agreed scope) |
| Scratch reproduction test (20 printed cases) [RUN] | Results are quoted in section B |

## D. Dependencies

Versions are as resolved for `releaseRuntimeClasspath` [RUN]. "Newer" is from lint or the Maven metadata; for some it is a preview. Known vulnerabilities come from an OSV query of 129 resolved modules [RUN]: only Bouncy Castle had entries. "None in OSV" is not proof of safety.

| Dependency | Declared -> resolved | Newer available | Known vulnerabilities |
|---|---|---|---|
| Android Gradle Plugin | 8.7.0 | 9.x | Not checked |
| Gradle | 8.9 | Not checked | Not checked |
| Kotlin plugin / stdlib | 2.0.20 / 2.1.10 | Not checked | None in OSV (stdlib) |
| Compose BOM (ui 1.7.0, material3 1.3.0) | 2024.09.00 | 2026.12.00 | None in OSV |
| activity-compose | 1.9.2 -> 1.10.1 | 1.13.1 | None in OSV |
| core-ktx | 1.13.1 -> 1.15.0 | 1.20.0 | None in OSV |
| lifecycle | 2.8.4 | 2.11.1 | None in OSV |
| work-runtime-ktx | 2.9.1 | 2.12.0 | None in OSV |
| okhttp / okio | 4.12.0 / 3.6.0 | 5.5.1 | None in OSV |
| coroutines-android | 1.7.3 | 1.12.0-rc01 | None in OSV |
| MWA clientlib-ktx | 2.0.7 | 2.2.1 | None in OSV; brings test libraries (M11) |
| web3-solana (through MWA) | 0.3.0-beta4 | Not checked | None in OSV |
| bcprov-jdk18on | 1.77 | 1.87 | 11 entries. In code used here: CVE-2024-30172 (Ed25519 loop, fixed 1.78). Others affect unused features (TLS host names, RSA, GOST, LDAP, ASN.1, certificates) by their titles: CVE-2024-29857, -30171, -34447; CVE-2025-8885, -14813; CVE-2026-0636, -5598, -8763, -12860, -13506 |

`compileSdk` and `targetSdk` are 35, `minSdk` 26.

## E. Checks that need a physical Seeker

1. MWA connect with Seed Vault Wallet: approval screen name, domain and icon (H7); second request without a new prompt.
2. Sign message with Seed Vault and at least one other wallet: is the signature over the raw bytes?
3. Real unstake with a small test stake, **only with the owner's approval**: slow approval over 32 s (H8), cancel, wallet error.
4. Rotate, or kill the process, during connect, sign and send (M8).
5. Background check over 24-48 h with the screen off: real intervals, after reboot, after force stop, in battery saver.
6. Notifications: permission denied then granted, channel off, tap from cold start and while the app is open.
7. Report time on mobile data with 1, 3 and 10 validators on the public RPC (H6).
8. Light system theme: status bar icons (L4). Large font, TalkBack, one-handed use.
9. Seeker Genesis Token and SKR values against the official wallet and staking site.
10. Install the release APK over 0.1.0 and 0.2.0; repeat after enabling R8.
