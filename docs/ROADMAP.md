# Roadmap

Order follows the owner's plan. Detailed defects: [KNOWN_ISSUES.md](KNOWN_ISSUES.md).

## Effort

"Agent time" is the working time of the AI agent doing the development, including builds, tests and network waits. It is
a rough estimate, not a measurement of these phases. Owner time and calendar waits are separate, and usually decide the
date.

| Release | Phases | Agent time | Owner and waiting |
|---|---|---|---|
| Research (done) | 0, research part of 1 | about 1 h | - |
| V1.1 Accuracy and reliability | 1, 2 | 2-4 h | Install and check on the Seeker. 3 epochs (~3 days) to confirm the payout forecast |
| V1.2 Mobile experience | 3, 4, 6, 8 | 5-8 h | Design choices, several device rounds, 24-48 h background test |
| V1.3 Seeker integration | 5, 7 | 4-7 h | Device tests for widgets, QR, biometrics. SKR check against the official wallet |
| Grant and store materials | 13 | 1-2 h | Domain, publisher verification, wallet, signing backup, form questions. Store review 3-4 business days |
| V1.4 Engagement | 9 | 2-3 h | Review of share cards |
| V2.0 Ecosystem | 10, 11 | 4-7 h | Approval to publish the SDK |
| Security and QA | 12 | Inside each release | Tests on a physical Seeker |

## Backlog

### P0: V1.1, before anything else (done in branch `stake-health-v2`; device test open)
| ID | Task | Closes |
|---|---|---|
| T-101 | Commission model: value at each epoch start, charged, displayed, pending, epoch it applies from; in basis points | C2, H3, M4 |
| T-102 | Charged-commission check from payouts and credits | H4, H6 |
| T-103 | Six evidence categories instead of "rug"; neutral texts with sources and confidence | C1, H4, M15 |
| T-104 | Rewards: actual, expected, missed, at risk, using the runtime formula | H1, H2 |
| T-105 | Score: cap for very high charged commission, "insufficient data" state | H5 |
| T-106 | One shared pacer that also covers retries; keep partial results; transaction version 1 | H6, H9 |
| T-107 | Fresh blockhash right before the wallet opens; clear "expired" message | H8 |
| T-108 | Correct the README and in-app texts; correct the public build | C1, C2 |
| T-109 | All tests listed in Phase 1.4, with fixtures from `research/` | - |
| T-110 | Bouncy Castle update; remove test activities from the APK | M10, M11 |

### P1: V1.1, performance (done; the owner's RPC was not measured)
| ID | Task |
|---|---|
| T-120 | Local cache, last-updated time, offline view (files instead of Room, see D9) |
| T-121 | `getMultipleAccounts` for vote accounts, partial results on screen |
| T-122 | Measure p50 and p95 on the public RPC and the owner's RPC, conditions recorded |
| T-123 | RPC endpoint check by genesis hash |

### P2: V1.2 and V1.3
| ID | Task |
|---|---|
| T-201 | "Scheduled increase" alert with the last epoch to act |
| T-202 | Alert history, last successful check, thresholds, quiet hours, test notification |
| T-203 | Five-tab navigation and new design |
| T-204 | Score 2.0 with weights tested on the whole network |
| T-205 | Demo mode; first case is [VALIDATOR_CASE_STUDY.md](VALIDATOR_CASE_STUDY.md) |
| T-301 | SKR: cooldown, withdrawable, rewards |
| T-302 | Widgets, Share, QR, biometric lock |

### P3: V1.4 and V2.0
Recap cards, Jito MEV, LST monitor, SDK, optional open dataset.

## Changes suggested to the plan

1. **Move Android Share and one small widget into V1.2.** Low effort, and they show the mobile focus early.
2. **Drop screenshot OCR** unless users ask. Share and QR cover the same need.
3. **Publish the charged-commission dataset** next to the SDK. It is a public good that already works as a script.
