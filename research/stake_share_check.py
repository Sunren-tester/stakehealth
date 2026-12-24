"""Checks the per-stake reward formula on real payouts of the last closed epoch.

predicted = credits(E) * stake / validator_total_stake * (10000 - charged_bps) / 10000, compared with getInflationReward.
Uses today's stake for `stake`. The total is taken in two ways: the sum over today's accounts that were active in E, and
`activatedStake` from getVoteAccounts (the app's way). The sum is wrong when a stake pool merged accounts after E.
Usage: python3 stake_share_check.py [validators]
"""
import base64, json, struct, sys
from common import rpc

epoch = rpc("getEpochInfo")["epoch"] - 1
want = int(sys.argv[1]) if len(sys.argv) > 1 else 4
votes = [v for v in rpc("getVoteAccounts")["current"]
         if 1 <= v["commission"] <= 20 and 10_000e9 < v["activatedStake"] < 60_000e9][: want * 2]
paid = rpc("getInflationReward", [[v["votePubkey"] for v in votes], {"epoch": epoch}])
done = 0
for v, comm in zip(votes, paid):
    gross = next((int(c[1]) - int(c[2]) for c in v["epochCredits"] if c[0] == epoch), 0)
    if done == want or not comm or gross <= 0:
        continue
    accs = rpc("getProgramAccounts", ["Stake11111111111111111111111111111111111111", {"encoding": "base64",
        "dataSlice": {"offset": 156, "length": 24}, "filters": [{"memcmp": {"offset": 124, "bytes": v["votePubkey"]}}]}])
    rows = [(a["pubkey"], *struct.unpack("<QQQ", base64.b64decode(a["account"]["data"][0]))) for a in accs]
    active = [(p, s) for p, s, act, deact in rows if act < epoch and deact >= epoch and act != deact]
    total = sum(s for _, s in active)
    charged = comm["amount"] / gross
    sample = sorted(active, key=lambda x: -x[1])[:20]
    got = rpc("getInflationReward", [[p for p, _ in sample], {"epoch": epoch}])
    for name, denom in (("sum of accounts", total), ("getVoteAccounts stake", int(v["activatedStake"]))):
        err = [((g["amount"] if g else 0) / (gross * s / denom * (1 - charged)) - 1) * 100 for (_, s), g in zip(sample, got)]
        print(json.dumps(dict(vote=v["votePubkey"][:8], epoch=epoch, charged=round(charged, 4), denominator=name, stakes=len(err),
                              minErrPct=round(min(err), 3), medianErrPct=round(sorted(err)[len(err) // 2], 3), maxErrPct=round(max(err), 3))))
    done += 1
