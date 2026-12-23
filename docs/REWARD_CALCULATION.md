# Reward calculation

Status: formula verified on mainnet for epoch 1122 (620 of 626 comparable validators within 1 bp) and on one validator over six epochs. Not yet in
the app. Checked 2026-12-23.

## What version 0.2.1 does, and why it is wrong

`core/RewardsLost.kt` estimates `current stake x validator inflation rate / staked fraction x epoch length x rug cycles`.

| Problem | Effect |
|---|---|
| Epoch length uses 400 ms per slot. The chain has used 200 ms since epoch 1052 | About 2x too high: 0.0295% per epoch against 0.0137-0.0155% measured on three accounts |
| Multiplied by the number of cycles, whatever the activation epoch | A stake activated yesterday can show 12 lost epochs |
| A cycle is treated as one lost epoch in the epoch of the raise | Wrong epoch under SIMD-0249 |
| The normal commission is not deducted | A 5% to 10% raise counts as a 100% loss |
| Actual rewards are not consulted | A "loss" can be shown for an epoch that was paid |

## The new model (epochs from 1065)

For a vote account in epoch `E`:

```
gross(E)       = epochCredits[E].credits - epochCredits[E].previousCredits      lamports
charged_bps(E) = commission_reward(E) * 10000 / gross(E)
```

- `gross(E)` is on chain in the vote account, which keeps 64 epochs. One account read gives over two months.
- `commission_reward(E)` is `getInflationReward` for the vote account. It applies only if
  `inflationRewardsCollector` is the vote account itself.

For a stake account with effective stake `s(E)` delegated to it, where `S(E)` is the validator's total effective stake:

```
gross_stake(E)    = gross(E) * s(E) / S(E)
actual(E)         = getInflationReward(stake account, E)
expected(E)       = gross_stake(E) * (10000 - reference_bps) / 10000
missed(E)         = max(0, expected(E) - actual(E))
```

This is the runtime's own formula: Agave `inflation_rewards/points.rs`, `calculate_alpenglow_points`
(`earned_credits * stake_amount / total_stake`) and `commission_split_preserve_lamports`.

`reference_bps` is a choice, so the screen has to name it:
- **the commission displayed when the user could last check it**, for a toggling validator;
- **the network median**, for the comparison "you could have earned".

## What the screen shows

| Field | Source | Kind |
|---|---|---|
| Actual rewards | `getInflationReward` | Fact |
| Applied commission | `charged_bps` | Fact |
| Pending commission | Displayed value when it differs from the charged one, with the epoch it applies from | Fact |
| Estimated expected rewards | Formula above | Estimate |
| Estimated missed rewards | Expected - actual, closed epochs only | Estimate, never added to actual losses |
| Rewards at risk | Next two epochs at the pending rate | Forecast |

Missing data is shown as "Unavailable", never as 0.

## Open points

- `S(E)` for past epochs is not in `getVoteAccounts`. Options: store it each epoch on the phone, or sum the validator's
  stake accounts. When an account was charged less than 100%, `gross_stake = actual / (1 - charged)` needs no `S(E)`.
- `getInflationReward` keeps history only on nodes with a long ledger. The public endpoint served epoch 1110. The
  project's own RPC did not have epoch 1121 (its first block was in epoch 1122).
- The response no longer carries `commission` (always null), so the rule in `core/Health.kt` that depends on it never fires.

## Other income

- **Jito MEV.** Tips are paid by Jito's tip distribution program with a separate MEV commission. They do not appear in
  `getInflationReward`. The app must say "excluding MEV" until this is built. Research required.
- **Block revenue.** SIMD-0123 is not active, so delegators receive none from the protocol.
