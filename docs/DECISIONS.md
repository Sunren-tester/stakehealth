# Decisions

| # | Decision | Why | Alternatives | Status |
|---|---|---|---|---|
| D1 | Keep native Kotlin and the current code | Layers are clear and tested; the audit found logic errors, not structural ones | Rewrite on the official Expo template | Accepted |
| D2 | Detect by payouts: charged commission against displayed | Exact, cheap, independent of transaction history. 620 of 626 comparable validators match within 1 bp; 5 look like pending raises, 1 is the known toggler | Raise/lower cycles in transactions (0.2.1) | Proposed |
| D3 | Replace "rug" with six evidence categories | An ordinary raise is currently called a rug. We can prove numbers, not intent | Keep the word with a higher threshold | Proposed |
| D4 | Main alert becomes "scheduled increase" | It comes while the user can still act (one to two epochs). RugAlert already lists rugs | Alert at the epoch end | Proposed |
| D5 | Fix accuracy before any new feature or grant text | The public build makes two false statements | Redesign first | Accepted (task order) |
| D6 | No backend in V1.1 and V1.2 | Privacy and cost. The new check fits the public RPC | Backend now | Proposed |
| D7 | Unknown is a separate state, never 0 | Task requirement; 0.2.1 already does it for rewards | - | Accepted |
| D8 | Work in branch `stake-health-v2`; tag `baseline-0.2.1` marks the start | Safe return point | - | Accepted |
