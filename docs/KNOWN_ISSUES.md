# Known issues

Version 0.2.1. Details, reproduction and fixes: [AUDIT.md](AUDIT.md). All are open.

## Critical: wrong statements shown to users

| ID | Issue | Fix in |
|---|---|---|
| C1 | Any raise, even 0% to 5%, is called a commission rug, drops the score to 10 and sends a "rug in progress" alert | V1.1 |
| C2 | The app says a raise takes the rewards paid at the end of this epoch. The rule since epoch 991 is two epochs later | V1.1 |

## High

| ID | Issue | Fix in |
|---|---|---|
| H1 | Lost-rewards estimate is about 2x too high (400 ms slot constant, real 200 ms) | V1.1 |
| H2 | Lost rewards = current stake x cycles. Ignores activation epoch, normal commission and real payouts | V1.1 |
| H3 | "Commission raised since last reward" never fires, because the RPC field is now always null | V1.1 |
| H4 | The pattern detector can be evaded, and reads only 25 transactions | V1.1 |
| H5 | A validator taking 100% can score 50-70 | V1.1 cap, V1.2 redesign |
| H6 | One failed call out of 25 cancels the whole check on the public RPC | V1.1 |
| H7 | The wallet is told the app is `https://github.com` | V1.1, needs a domain |
| H8 | The unstake blockhash can expire before the user signs | V1.1 |
| H9 | History fails on version 1 transactions | V1.1 |

## Medium and low

16 medium and 15 low defects are listed in [AUDIT.md](AUDIT.md). The ones that matter for a release: M10 (Bouncy Castle
1.77), M11 (test activities in the APK), M5 (no visible "last checked"), M13 (left validators still raise banners).

## Limits by design

- Checks run about hourly and Android can delay them. Delivery before a deadline is not guaranteed.
- Staked SKR is decoded from an unpublished account layout.
- Jito MEV rewards are not included anywhere.
- Payout history depends on how much ledger the RPC keeps.
