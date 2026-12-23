"""Activation epoch of the feature gates that affect commission and rewards (IDs: Agave v4.5.1 feature-set/src/lib.rs)."""
import base64, struct
from common import rpc

GATES = {
    "0079 decrease at any time": "decoMktMcnmiq6t3u7g5BfgcQu91nKZr6RvMYf9z1Jb",
    "0118 partitioned rewards": "PERzQrt5gBD1XEe2c9XdFWqwgHY3mr7cYWbm5V772V8",
    "0185 vote state v4": "Gx4XFcrVMt4HUvPzTpTSVkdDVgcDSjKhDN1RqRS6KDuZ",
    "0249 delay commission updates": "76dHtohc2s5dR3ahJyBxs7eJJVipFkaPdih9CLgTTb4B",
    "0291 commission in basis points": "Eg7tXEwMZzS98xaZ1YHUbdRHsaYZiCsSaR6sKgxreoaj",
    "0232 custom commission collector": "3HcSrCTGXTUnrTueHi4DAwNuMxZSsm5xui2Ax3mgxHqf",
    "0326 alpenglow": "A1pengvuM6JEcyNuTnMqepBKhwHE3N6PmUrdATGawhJS",
    "0123 block revenue sharing": "BSJU9mabq6RAZb9cYsunqts1LfZ4Fp9GDAZxFWwevumX",
    "0550 double disinflation": "3jcLEDNBGKmoMcr92WadR7ZWKHqX52im2V7vRrrStz7v",
}

for (name, _), acc in zip(GATES.items(), rpc("getMultipleAccounts", [list(GATES.values()), {"encoding": "base64"}])["value"]):
    d = base64.b64decode(acc["data"][0]) if acc else b""
    active = len(d) >= 9 and d[0] == 1
    print(f"SIMD-{name}: " + (f"active since epoch {struct.unpack('<Q', d[1:9])[0] // 432000}" if active else "not active"))
