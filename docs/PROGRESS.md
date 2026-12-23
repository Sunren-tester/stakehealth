# Progress

Statuses: TODO, IN_PROGRESS, BLOCKED, IMPLEMENTED, VERIFIED, DONE.

| Task ID | Priority | Status | Details | Changed files | Tests performed | Known limitations | Next steps |
|---|---|---|---|---|---|---|---|
| P0-1 Baseline | Critical | DONE | Branch `stake-health-v2`, tag `baseline-0.2.1` | - | 165 unit tests: 162 passed, 3 skipped | - | - |
| P0-2 Code audit | Critical | DONE | Features, defects, dependencies | `docs/AUDIT*.md`, `docs/KNOWN_ISSUES.md` | Unit tests, lint, dependency scan, scratch reproductions, live unstake simulation (unsigned) | No physical device | V1.1 |
| P0-3 Competitors | High | DONE | 8 products plus RugAlert | `docs/grant/COMPETITIVE_ANALYSIS.md` | Public pages only | Several fields unknown | Check Seed Vault Wallet on a device |
| P0-4 Grant and store rules | High | DONE | Requirement table | `docs/GRANT_READINESS.md` | - | Application form not readable | Owner copies the questions |
| P0-5 Architecture, roadmap | High | DONE | Proposal | `docs/ARCHITECTURE.md`, `ROADMAP.md`, `DECISIONS.md` | - | Needs owner approval | - |
| P1-1 Commission rules | Critical | VERIFIED | SIMD text, Agave 4.5.1 source, feature gates, payouts | `docs/COMMISSION_RESEARCH*.md`, `research/` | One raise followed over 7 epochs; 632 validators in epoch 1122 | One clean single-raise case | Check epoch 1124 payouts from epoch 1125 |
| P1-2 Case study | Critical | VERIFIED | 43 transactions, payouts per epoch | `docs/VALIDATOR_CASE_STUDY.md`, `research/` | Payouts against credits | MEV not included | Use as demo case |
| P1-3 Reward formula | Critical | VERIFIED | Commission side verified; not in the app | `docs/REWARD_CALCULATION.md` | Same data | Per-stake formula read from source, not yet tested on accounts; MEV open | T-104 |
| P1-4 Fix algorithms | Critical | TODO | T-101 to T-110 | - | - | - | Owner go-ahead |
| P1-5 Phase 1.4 tests | Critical | TODO | T-109 | - | - | - | With P1-4 |
