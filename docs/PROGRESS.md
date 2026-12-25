# Progress

Statuses: TODO, IN_PROGRESS, BLOCKED, IMPLEMENTED, VERIFIED, DONE.

| Task ID | Priority | Status | Details | Changed files | Tests performed | Known limitations | Next steps |
|---|---|---|---|---|---|---|---|
| P0-1 Baseline | Critical | DONE | Branch `stake-health-v2`, tag `baseline-0.2.1` | - | 165 unit tests: 162 passed, 3 skipped | - | - |
| P0-2 Code audit | Critical | DONE | Features, defects, dependencies | `docs/AUDIT*.md`, `docs/KNOWN_ISSUES.md` | Unit tests, lint, dependency scan, scratch reproductions, live unstake simulation (unsigned) | No physical device | V1.1 |
| P0-3 Competitors | High | DONE | 8 products plus RugAlert | Not in this repository | Public pages only | Several fields unknown | Check Seed Vault Wallet on a device |
| P0-4 Grant and store rules | High | DONE | Requirement table | Not in this repository | - | Application form not readable | Owner copies the questions |
| P0-5 Architecture, roadmap | High | DONE | Proposal | `docs/ARCHITECTURE.md`, `ROADMAP.md`, `DECISIONS.md` | - | Needs owner approval | - |
| P1-1 Commission rules | Critical | VERIFIED | SIMD text, Agave 4.5.1 source, feature gates, payouts | `docs/COMMISSION_RESEARCH*.md`, `research/` | One raise followed over 7 epochs; 632 validators in epoch 1122 | One clean single-raise case | Check epoch 1124 payouts from epoch 1125 |
| P1-2 Case study | Critical | VERIFIED | 43 transactions, payouts per epoch | `docs/VALIDATOR_CASE_STUDY.md`, `research/` | Payouts against credits | MEV not included | Use as demo case |
| P1-3 Reward formula | Critical | VERIFIED | In the app since 1.1.0 | `docs/REWARD_CALCULATION.md`, `research/stake_share_check.py` | Commission side on 626 validators; stake side on 36 accounts of 4 validators | Estimate uses today's validator stake; MEV not included | - |
| T-101 to T-103 Commission model, charged rate, evidence | Critical | VERIFIED | Replaces the rug detector | `core/Commission.kt`, `core/CommissionHistory.kt`, `ui/Texts.kt` | Unit tests; live: known toggler found, charged 100% in 1119-1122, confirmed by payout | History covers 25 transactions of the current withdraw authority | Check epoch 1124 payouts from epoch 1125 |
| T-104 Rewards | Critical | IMPLEMENTED | Actual, expected, missed, at risk | `core/Rewards.kt`, `ui/ReportScreen.kt` | Unit tests on real payouts | N1 in KNOWN_ISSUES | N1 in V1.2 |
| T-105 Score caps | High | IMPLEMENTED | Same rules for every validator | `core/CommissionScore.kt` | Unit tests | Weights not tested on the whole network | T-204 |
| T-106, T-121 RPC limits, partial results | High | VERIFIED | Shared limiter, three stages | `data/Http.kt`, `data/SolanaRpc.kt`, `data/Repository.kt` | Unit tests; live runs without refusals | - | - |
| T-107 Fresh blockhash | High | IMPLEMENTED | - | `data/StakeActions.kt`, `MainActivity.kt` | Unit tests; live simulation of an unsigned transaction | Signing not tested on a device | Device test |
| T-108 Texts and README | Critical | DONE | Public README corrected (`1aed744`); README for 1.1.0 in this branch | `README.md`, `strings.xml` | - | Published APK is still 0.2.1 | Owner decides on publishing |
| T-109 Tests | Critical | DONE | - | `app/src/test` | At 1.1.0: 199 unit and live tests: 198 passed, 1 skipped (timing only, run separately) | No UI tests | - |
| T-110 Bouncy Castle 1.87, no test activities | Medium | VERIFIED | - | `app/build.gradle.kts` | Checked in the release APK | - | - |
| T-120 Cache, updated time, offline | High | VERIFIED | Files instead of Room (D9) | `data/ResponseCache.kt` | Unit tests; saved report in 44-65 ms | - | Device test |
| T-122 Measurements | High | DONE, owner's RPC open | See below | `LiveSmokeTest.kt` | - | From a server, not a phone | Measure on the Seeker |
| T-123 RPC network check | Medium | IMPLEMENTED | Genesis hash | `ui/StakeHealthViewModel.kt` | Unit tests | - | - |
| V1.2-1 Alerts that are not lost, history, settings | High | IMPLEMENTED | T-202, M2, M5 | `core/AlertPolicy.kt`, `watch/Watch.kt`, `ui/AlertsScreen.kt` | Unit tests | Not on a device | Device test, 24 h |
| V1.2-2 Interrupted signing, rotation | High | IMPLEMENTED | M8 | `ui/StakeHealthViewModel.kt`, `MainActivity.kt` | Unit tests | Not on a device | Device test |
| V1.2-3 Accounts created by a split | Medium | IMPLEMENTED | N1 | `data/Repository.kt`, `core/Rewards.kt` | Unit tests; live run | First 10 unpaid accounts of a wallet | - |
| V1.2-4 Disclosure of the SUNREN link | High | DONE | README and Settings | `README.md`, `strings.xml` | - | - | - |
| V1.2-5 New design, five tabs | High | IMPLEMENTED | Home, Validators, Rewards, Alerts, Settings; mock-up approved by the owner | `ui/` | Every tab is drawn in `ScreensTest`; the pictures were looked at | Not on a device. No animations or haptics yet | Device test |
| V1.2-6 Hide amounts and wallet addresses | High | IMPLEMENTED | Also in notifications; signing screens always show everything | `ui/Privacy.kt` | Home, Rewards, Report and Alerts are searched for personal values | Validator addresses stay visible | - |
| V1.2-7 Validator names and search | High | VERIFIED | Names from the config program, weekly | `data/Directory.kt` | Unit tests; live: 690 validators, 524 names, 0.4 s | Names are self-declared; the screen says so | - |
| V1.2-8 Not in this step | Medium | TODO | Comparison of validators, MEV commission, network median, history beyond 4 epochs, score 2.0, demo mode | - | - | - | T-204, T-205, T-301 |

## Measurements (T-122)

2026-12-24, epoch 1123, public RPC `api.mainnet-beta.solana.com`, Linux server, empty cache, 11 s pause between runs. Times in ms.

| Stage | Target | Validator, p50 / p95 | Wallet with 3 stake accounts, p50 / p95 | Runs |
|---|---|---|---|---|
| Saved report | < 1000 | 44-47 | 44-65 | 2-3 |
| First information | 3000 | 301 / 500 | 565 / 587 | 10 |
| Charged commission and rewards | 5000 | 4290 / **7252** | **5345 / 6439** | 10 |
| Full, with history | 15000 with a suitable RPC | **27971** | **28280** | 1 |

Bold values miss the target. The payout request alone takes the public RPC 3-6 s; the app now sends the most important one
first. History is bound by the limit of about one `getTransaction` per second. No other RPC was measured.
