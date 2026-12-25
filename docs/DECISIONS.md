# Decisions

| # | Decision | Why | Alternatives | Status |
|---|---|---|---|---|
| D1 | Keep native Kotlin and the current code | Layers are clear and tested; the audit found logic errors, not structural ones | Rewrite on the official Expo template | Accepted |
| D2 | Detect by payouts: charged commission against displayed | Exact, cheap, independent of transaction history. 620 of 626 comparable validators match within 1 bp; 5 look like pending raises, 1 is the known toggler | Raise/lower cycles in transactions (0.2.1) | Accepted (V1.1) |
| D3 | Replace "rug" with six evidence categories | An ordinary raise is currently called a rug. We can prove numbers, not intent | Keep the word with a higher threshold | Accepted (V1.1) |
| D4 | Main alert becomes "scheduled increase" | It comes while the user can still act (one to two epochs). RugAlert already lists rugs | Alert at the epoch end | Accepted (V1.1) |
| D5 | Fix accuracy before any new feature or grant text | The public build makes two false statements | Redesign first | Accepted (task order) |
| D6 | No backend in V1.1 and V1.2 | Privacy and cost. The new check fits the public RPC | Backend now | Accepted (V1.1) |
| D7 | Unknown is a separate state, never 0 | Task requirement; 0.2.1 already does it for rewards | - | Accepted |
| D8 | Work in branch `stake-health-v2`; tag `baseline-0.2.1` marks the start | Safe return point | - | Accepted |
| D9 | Cache RPC answers in compressed files instead of a Room database | Closed epochs never change, so a saved answer is enough. The offline report is rebuilt by the same code that builds the live one. No schema, no new dependency | Room | Accepted; Room is reconsidered for alert history and widgets (V1.2-V1.3) |
| D10 | Show results in three stages: basic, payouts, history | The charged rate answers the main question. History is slow on the public RPC and is evidence, not the answer | Wait for everything | Accepted |
| D11 | Pattern threshold: 3 epochs with a rate hidden by 10 points or more, and 2 large raises | One raise, or one correction, must never look like a pattern | 2 cycles (0.2.1) | Accepted; test on the whole network in T-204 |
| D12 | Missed rewards are counted only when a pattern was found, against the lowest rate shown | Otherwise an ordinary raise would be shown as a loss | Network median as reference | Accepted |
| D13 | Keep to the public RPC's own per-method limits with a shared sliding window | Waiting for "too many requests" costs more time than not causing it | Only fixed spacing | Accepted. `getTransaction` is evenly spaced: bursts of 10 gave 36 refusals and 65 s, spacing none and 28 s |
| D15 | The headline on Home follows the worst finding, not the average score | An average of 88 can hide a validator that keeps everything | Average only | Accepted |
| D16 | Draw the screens in unit tests with Robolectric | There is no emulator on the build machine; test-only dependency | Paid device farm | Accepted |
| D14 | Wallet identity uses `sunren.network` for now | The owner controls it; `github.com` is not ours | A separate domain | Temporary (owner, 2026-12-24) |
