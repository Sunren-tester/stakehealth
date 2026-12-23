# Case study: vote account 5AC692sp…

Vote account `5AC692spnjbegP7ttCXJEzUe8S81sLYsqJd8Ae6Zv1xU`, withdraw authority `mAjUnn5gtF4wWkMMRSKpaYntZmdFas9eRVGs8Uxr9uu`.
Data read 2026-12-23, epoch 1123. Raw data: `research/case_5AC692_commission_changes.json` (43 transactions with
signatures) and `research/case_5AC692_rewards.json`. Rules used: [COMMISSION_RESEARCH.md](COMMISSION_RESEARCH.md).

## Findings

1. **The commission was 100% at the start of every epoch from 1102 to 1123.** It is set to 0% about 450 slots after each
   boundary (about 100 seconds) and back to 100% at slot index ~211,700. In epoch 1110 there was no change at all: it
   stayed at 100%.
2. **Under SIMD-0249 only the value at the epoch start counts.** So the rate that applies is 100%, although the
   account shows 0% for about 49% of each epoch.
3. **Payouts confirm it.** In all 20 epochs measured the vote account received 100.00% of the gross reward, and the
   four largest stake accounts, active since before epoch 1095, received nothing.
4. **Amount.** Gross rewards of epochs 1103-1122 were 26.10 SOL, and payout records show that all of it went to the
   vote account.
5. **Who is affected.** 187 active stake accounts with 150 different withdraw authorities hold 9,387 SOL. All were
   activated before epoch 1101. The largest holds 28.1%.

## Timeline

Times are UTC, 2026. "Set to 0%" and "Set to 100%" are slot indexes within the epoch.

| Epoch | Set to 0% | Set to 100% | Gross reward, lamports | Commission paid, lamports | Charged | Sampled stakes paid |
|---|---|---|---|---|---|---|
| 1101 | 456 (11-30 04:46) | 211,688 (11-30 17:20) | 1,256,141,990 | not read | Unavailable | not read |
| 1102 | 449 (12-01 06:27) | 212,140 (12-01 19:02) | 1,540,221,925 | not read | Unavailable | not read |
| 1103 | 460 (12-02 08:10) | 211,707 (12-02 20:46) | 971,495,827 | 971,495,729 | 100.00% | 0 of 4 |
| 1104 | 451 (12-03 09:56) | 211,703 (12-03 22:32) | 968,055,382 | 968,055,287 | 100.00% | 0 of 4 |
| 1105 | 491 (12-04 11:40) | 211,690 (12-05 00:16) | 1,541,730,644 | 1,541,730,554 | 100.00% | 0 of 4 |
| 1106 | 480 (12-05 13:23) | 211,728 (12-06 01:55) | 1,258,777,648 | 1,258,777,543 | 100.00% | 0 of 4 |
| 1107 | 467 (12-06 15:00) | 211,712 (12-07 03:32) | 1,266,683,794 | 1,266,683,696 | 100.00% | 0 of 4 |
| 1108 | 445 (12-07 16:35) | 211,716 (12-08 05:06) | 694,945,246 | 694,945,160 | 100.00% | 0 of 4 |
| 1109 | 452 (12-08 18:12) | 211,688 (12-09 06:44) | 1,265,405,994 | 1,265,405,910 | 100.00% | 0 of 4 |
| 1110 | none | none | 1,550,210,526 | 1,550,210,429 | 100.00% | 0 of 4 |
| 1111 | 444 (12-10 21:34) | 211,696 (12-11 10:10) | 1,551,237,540 | 1,551,237,455 | 100.00% | 0 of 4 |
| 1112 | 452 (12-11 23:20) | 211,700 (12-12 11:54) | 1,269,627,120 | 1,269,627,024 | 100.00% | 0 of 4 |
| 1113 | 448 (12-13 01:03) | 211,705 (12-13 13:39) | 1,831,024,860 | 1,831,024,767 | 100.00% | 0 of 4 |
| 1114 | 452 (12-14 02:49) | 211,703 (12-14 15:29) | 2,103,306,180 | 2,103,306,085 | 100.00% | 0 of 4 |
| 1115 | 694 (12-15 04:49) | 211,688 (12-15 17:33) | 1,264,097,196 | 1,264,097,091 | 100.00% | 0 of 4 |
| 1116 | 448 (12-16 06:52) | 211,690 (12-16 19:39) | 1,262,879,154 | 1,262,879,052 | 100.00% | 0 of 4 |
| 1117 | 452 (12-17 08:49) | 211,698 (12-17 21:27) | 1,545,403,604 | 1,545,403,516 | 100.00% | 0 of 4 |
| 1118 | 484 (12-18 10:48) | 211,704 (12-18 23:33) | 697,211,562 | 697,211,465 | 100.00% | 0 of 4 |
| 1119 | 459 (12-19 12:51) | 211,689 (12-20 01:33) | 981,935,592 | 981,935,503 | 100.00% | 0 of 4 |
| 1120 | 464 (12-20 14:48) | 211,712 (12-21 03:30) | 1,264,051,580 | 1,264,051,476 | 100.00% | 0 of 4 |
| 1121 | 508 (12-21 16:46) | 211,727 (12-22 05:29) | 1,547,748,292 | 1,547,748,200 | 100.00% | 0 of 4 |
| 1122 | 452 (12-22 18:46) | 211,707 (12-23 07:29) | 1,263,253,304 | 1,263,253,202 | 100.00% | 0 of 4 |

The difference of about 100 lamports per epoch is rounding over the individual stake accounts.

## What version 0.2.1 got right and wrong

| Statement in the app or README | Verdict |
|---|---|
| The commission cycles 0% / 100% around epoch boundaries | Correct |
| Delegators received 0 | Correct |
| "Raised ~13 h before rewards are paid", "rewards paid in ~X h" at the new rate | **Wrong.** A raise first counts two epochs later. Here every epoch is charged 100% because every epoch start is at 100% |
| One cycle = one lost epoch | Wrong. Epoch 1110 had no cycle and still counts |
| 214 affected stake accounts, 174 stakers | Outdated. On 2026-12-23: 187 active accounts, 150 withdraw authorities |

## What we do not claim

- **Intent.** The data shows what was set and what was paid, not why.
- **Loss of third parties.** Different withdraw authorities can belong to one owner. The operator's identity and
  withdraw keys hold no stake here, which does not rule out other addresses.
- **Jito MEV** income is not included.
- Epochs marked "not read" were not measured. Their charged rate follows from the rule only.

Category under the project's rules: **repeated suspicious commission pattern**, with **confirmed reward reduction**.
Independent sources show the same toggling: StakeWiz (`api.stakewiz.com/commission_history/…`) and RugAlert.
