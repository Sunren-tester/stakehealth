"""Commission actually charged vs displayed, for every voting validator, for the last closed epoch.

charged = getInflationReward(vote account) / epochCredits of that epoch (lamports since Alpenglow, epoch 1064).
Usage: python3 charged_commission.py [max_validators]
"""
import json, sys
from common import rpc

epoch = rpc("getEpochInfo")["epoch"] - 1
votes = [v["votePubkey"] for v in rpc("getVoteAccounts")["current"] if v["activatedStake"] > 0]
if len(sys.argv) > 1:
    votes = votes[: int(sys.argv[1])]
rows = []
for i in range(0, len(votes), 32):
    batch = votes[i : i + 32]
    paid = rpc("getInflationReward", [batch, {"epoch": epoch}])
    accounts = rpc("getMultipleAccounts", [batch, {"encoding": "jsonParsed"}])["value"]
    for vote, reward, acc in zip(batch, paid, accounts):
        info = acc["data"]["parsed"]["info"]
        credits = sum(int(e["credits"]) - int(e["previousCredits"]) for e in info["epochCredits"] if e["epoch"] == epoch)
        if credits:
            rows.append(dict(vote=vote, displayedBps=info["inflationRewardsCommissionBps"],
                             chargedBps=round((reward["amount"] if reward else 0) * 10000 / credits, 2),
                             customCollector=info["inflationRewardsCollector"] != vote, grossLamports=credits))
same = [r for r in rows if not r["customCollector"]]
diff = [r for r in same if abs(r["displayedBps"] - r["chargedBps"]) > 1]
print(f"epoch {epoch}: checked {len(rows)}, custom collector {len(rows) - len(same)}, equal {len(same) - len(diff)}")
for r in diff:
    print("CHARGED MORE THAN DISPLAYED" if r["chargedBps"] > r["displayedBps"] else "RAISE PENDING", json.dumps(r))
