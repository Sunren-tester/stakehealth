# Known issues

Development versions 1.1.0 and 1.2.0 (test builds) on branch `stake-health-v2`. The published 0.2.1 has all defects listed in
[AUDIT.md](AUDIT.md), which also explains each ID.

## Fixed in 1.1.0

| ID | What was wrong | Now |
|---|---|---|
| C1 | Any raise was called a rug | Six evidence categories; a pattern needs at least 3 epochs with a hidden rate and 2 large raises |
| C2 | Wrong time when a raise applies | SIMD-0249 rule: a raise in epoch N applies to rewards of N+2 |
| H1, H2 | Lost rewards about 2x too high, not based on payouts | Actual payouts; separate estimate of missed rewards; separate forecast |
| H3 | "Raised since last reward" never fired | Charged rate computed from payouts and credits |
| H4 | Detector easy to evade | Payouts show the charged rate whatever the transactions look like |
| H5 | 100% commission could score 50-70 | Score capped at 10 from 90%, at 40 from 50% |
| H6 | One failed call cancelled the check | Partial results; limits of the public RPC respected |
| H8 | Blockhash could expire | New blockhash when the wallet opens; clear "expired" message |
| H9 | Version 1 transactions broke the history | Read |
| M1, M3, M4, M10, M11, M13, M15, L8, L14 | See the audit | Fixed |

## Fixed in 1.2.0 (development, not tested on a device)

| ID | What was wrong | Now |
|---|---|---|
| M2 | An alert was marked as seen before it was shown | Saved first, marked as posted only after Android accepted it, tried again for 48 h |
| M5 | Nothing showed whether the background check works | Time of the last complete check, warning after 3 h, test notification |
| M8 | Signing did not survive rotation or a restart | Rotation no longer restarts the screen. A sent transaction is followed after a restart; if the wallet's answer was lost, the app says so |
| N1 | An account created by a split was called unpaid | The app looks up when the account appeared |

## Open

| ID | Issue | Plan |
|---|---|---|
| H7 | The wallet is told the app's site is `https://sunren.network`, a temporary choice: the page and icon there are not about this app, and the domain does not confirm the app (no `assetlinks.json`) | Own page, icon and `assetlinks.json` before the dApp Store |
| M6 | The RPC's network is checked by genesis hash and malformed answers are handled; response size is not limited | V1.2 |
| M7 | "Verify wallet" has no purpose beyond a label | V1.2: remove or replace with Sign In With Solana |
| M9 | LSTs are recognised by price only | V1.4 |
| M12 | No code shrinking (R8) | V1.2, needs a device test |
| M14 | Voting credits are compared with the current stake, not the stake of that epoch | V1.2, T-204 |
| M16 | No withdraw or redelegate after unstaking | V1.3 |
| L1-L7, L9-L13 | Low priority, see the audit | V1.2 |

## Limits by design

- The 30-day estimate and the yearly rate use the average of at most 4 closed epochs, without MEV.
- Checks run about hourly and Android can delay them. Delivery before a deadline is not guaranteed.
- The history covers the last 25 transactions of the *current* withdraw authority. A pattern made with an earlier
  authority is not seen. The charged rate does not depend on this.
- If a validator sends its commission to another account, the charged rate cannot be computed and is shown as unavailable.
- Missed rewards are an estimate for the last 4 closed epochs, using today's validator stake.
- The start of epochs before 991 follows an older rule; epoch 990 was not verified and is treated as unknown.
- Staked SKR is decoded from an unpublished account layout.
- Jito MEV rewards are not included anywhere.
- Payout history depends on how much ledger the RPC keeps.
- 1.1.0 was checked by the owner on a Seeker on 2026-12-24 (update, check, connect, sign message, unstake screen up to the
  wallet). Offline mode and a full day in the background are still open. 1.2.0 has not been on a device.
- The "account appeared" date needs the account's first transaction among its last 100. Otherwise it is treated as older.
