# How Solana validator commission really works (December 2026)

Status: verified against mainnet-beta, epoch 1122-1123, cluster version 4.5.1. Checked 2026-12-23.
Russian version: [COMMISSION_RESEARCH_RU.md](COMMISSION_RESEARCH_RU.md).

## Summary

1. **A commission change does not apply at the next epoch boundary.** Since epoch 991 (SIMD-0249), rewards of epoch
   `E` use the commission stored at the **start of epoch `E-1`**. A raise made during epoch `N` first affects the
   rewards of epoch `N+2`, which are paid at the start of `N+3`.
2. **Version 0.2.1 of this app gets that wrong.** It says a raise takes the rewards paid at the coming boundary
   ("~13 h before rewards are paid"). That text must be removed.
3. **The toggle trick still works.** A validator that is at 100% at every epoch start and at 0% in between is charged
   100% every epoch, while wallets show 0% for about half of the time.
4. **There is a direct test for it.** Since Alpenglow (epoch 1064) a vote account's `epochCredits` are the lamports it
   earned. So `commission actually charged = commission paid / credits`. On 632 validators for epoch 1122, exactly
   **one** was charged more than it displayed. No transaction history is needed.

## Feature gates on mainnet-beta

Read from the feature accounts with `getMultipleAccounts` (`research/feature_gates.py`). IDs come from Agave v4.5.1
`feature-set/src/lib.rs`.

| Change | SIMD | Active since epoch | Effect on this app |
|---|---|---|---|
| Raises only in the first half of the epoch | - | 487 | Superseded by SIMD-0249 |
| Partitioned reward payout | 0118 | 707 | Rewards arrive over several blocks after the boundary |
| Decrease at any time | 0079 | 704 | Made "lower right after the boundary" possible |
| Vote account v4 (`inflation_rewards_commission_bps`) | 0185 | 949 | Layout used by `core/Accounts.kt` |
| **Delay commission updates** | **0249** | **991** | The rule above |
| Commission in basis points | 0291 | 1003 | `UpdateCommissionBps`; 0 of 690 validators use a fractional percent today |
| Slot time 350 / 300 / 250 / 200 ms | 0525 | 1019 / 1023 / 1036 / 1052 | Per-epoch yield halved against the 400 ms constant in our model |
| Custom commission collector | 0232 | 1031 | Commission may be paid to another account (6 of 632 checked) |
| Alpenglow | 0326 | 1064 | `epochCredits` become lamports |
| Block revenue sharing | 0123 | **not active** | `blockRevenueCommissionBps` = 10000 means nothing for delegators yet |
| Double disinflation | 0550 | **not active** | Would lower rewards later |

## The rule

SIMD-0249: *"During inflation reward calculation, use the inflation rewards commission rate from the vote account state
as it existed at the beginning of epoch `E - 1`"*, falling back to the start of `E`, then of `E+1`, if the account did
not exist.

Agave v4.5.1, `runtime/src/bank/partitioned_epoch_rewards/calculation.rs`, `redeem_delegation_rewards` does the same:

```rust
let commission_bps = snapshot_epoch_vote_accounts
    .and_then(|eva| eva.get(&vote_pubkey))
    .or_else(|| rewarded_epoch_vote_accounts.and_then(|eva| eva.get(&vote_pubkey)))
    .map(|vote_account| vote_account.vote_state_view())
    .unwrap_or(vote_state)
    .inflation_rewards_commission();
```

The vote program no longer limits when commission may change (`programs/vote/src/vote_state/mod.rs`,
`update_commission_bps`: "No commission update rule, per SIMD-0249 and SIMD-0291"). Only the authorized withdrawer can
sign it.

| Event | Epoch |
|---|---|
| Commission raised (any slot of the epoch) | `N` |
| First snapshot holding the new value | start of `N+1` |
| First rewards charged at the new value | rewards of `N+2` |
| Those rewards are paid | start of `N+3` |
| Last epoch in which a delegator can deactivate and avoid the new rate | `N+1` |

A stake deactivated in epoch `N+1` still earns for `N+1`, at the old rate, and earns nothing from `N+2`.
At about 25.6 h per epoch, a delegator has between one and two epochs to react.

## Test on real payouts

One validator made a single raise, 0% to 90%, in epoch 1112, slot index 317,365:
`Ec55BotYhWgC3xRmZ2UpuJvyySwxZeUrvEDPrxxG7r9B`, transaction
[`44xN2rKb…`](https://solscan.io/tx/44xN2rKbgyty8uQdCE8eL3yoRMbJSBoziJWbDpW8Uh8A1GQw6NDynSsYUNenpeJFyYYYmJjzhnRzmXxgVGAGJPNt).

| Epoch | Gross reward (credits), lamports | Commission paid, lamports | Charged | Predicted by SIMD-0249 |
|---|---|---|---|---|
| 1111 | 42,315,657,726 | 0 | 0% | 0% |
| 1112 (raise) | 40,630,268,379 | 0 | 0% | 0% |
| 1113 | 27,306,994,223 | 0 | 0% | 0% |
| 1114 | 24,650,686,194 | 22,185,617,579 | 90.00% | 90% |
| 1115 | 20,610,683,356 | 18,549,615,017 | 90.00% | 90% |
| 1116 | 14,153,546,296 | 12,738,191,665 | 90.00% | 90% |

Under the old rule (the one version 0.2.1 assumes) the drop would have been in 1112.

## Network-wide check, epoch 1122

`research/charged_commission.py` compares, for every validator, the commission lamports paid for epoch 1122
(`getInflationReward` on the vote account) with its credits for that epoch.

| Result | Validators |
|---|---|
| Checked (had credits in 1122) | 632 |
| Commission goes to another account (cannot be compared this way) | 6 |
| Charged = displayed, within 1 bp | 620 |
| Charged **less** than displayed: a raise is pending | 5 |
| Charged **more** than displayed | 1 (`5AC692sp…`, shows 0%, charged 100%) |

The five pending raises at the time of the check, read in epoch 1123:

| Vote account | Charged for 1122 | Displayed | Active stake, SOL |
|---|---|---|---|
| `242yMU95…` | 0% | 90% | 93,355 |
| `5StcxdmF…` | 0% | 95% | 68,884 |
| `BBzWbWp6…` | 0% | 95% | 29,773 |
| `GkwAKTia…` | 5% | 90% | 44 |
| `26RGqX3m…` | 0% | 4% | 148,466 |

RugAlert's export lists the first four as raised in epoch 1122. For `26RGqX3m…` the raise is inferred from the two numbers;
its transaction was not read. By the rule, rewards of epoch 1124 will show the new rates for raises made in 1122: this can
be checked from epoch 1125.

A raise is not misconduct. These validators may tell their delegators, or hold only their own stake. The point is that
the delegators can still act, which is when an alert is useful.

73 of 690 validators are at 100%, with 98.4M of 416.2M SOL. Many are probably private or custodial. A constant,
visible 100% is not a deception.

## What counts as evidence

| Category | Rule | Confidence |
|---|---|---|
| Commission changed | Any `UpdateCommission*` for inflation rewards | High: transaction |
| Scheduled increase | Displayed now > charged for the last epoch | High: two on-chain numbers |
| Effective increase | Charged in `E` > charged in `E-1` | High: payout |
| Repeated suspicious pattern | Displayed < charged in 3 or more epochs in a row. One honest cut explains it for at most 2 epochs (`N` and `N+1`), so repeated cuts must be ruled out from the change history | High for the pattern. Says nothing about intent |
| Confirmed reward reduction | A stake account's reward < its share of credits, by the charged rate | High: payout |
| Insufficient data | No credits, a pruned payout, or a custom collector | - |

The app must not call a validator fraudulent. It shows the numbers and links.

## Not covered yet

- Epoch 1064, when Alpenglow started, mixes both credit kinds and is excluded.
- Epochs before 1065 need the older points formula, because credits were votes then.
- Jito MEV commission is separate and paid by the tip distribution program. See
  [REWARD_CALCULATION.md](REWARD_CALCULATION.md).
- Validators with a custom collector need a transaction-based check.
