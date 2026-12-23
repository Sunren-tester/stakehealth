"""Read-only Solana JSON-RPC helper. Endpoint: env STAKEHEALTH_RPC, default the public one. Never prints the URL."""
import json, os, time, urllib.error, urllib.request

URL = os.environ.get("STAKEHEALTH_RPC", "https://api.mainnet-beta.solana.com")


def rpc(method, params=(), tries=8, timeout=60):
    body = json.dumps({"jsonrpc": "2.0", "id": 1, "method": method, "params": list(params)}).encode()
    for i in range(tries):
        req = urllib.request.Request(URL, body, {"Content-Type": "application/json", "User-Agent": "stake-health-research"})
        try:
            r = json.load(urllib.request.urlopen(req, timeout=timeout))
        except urllib.error.HTTPError as e:
            time.sleep(float(e.headers.get("retry-after") or min(2**i, 20)) + 0.5)
            continue
        except OSError:
            time.sleep(min(2**i, 20))
            continue
        if "error" in r:
            raise RuntimeError(f"{method}: {r['error']}")
        return r["result"]
    raise RuntimeError(f"{method}: no answer after {tries} tries")
