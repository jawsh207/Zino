"""Read-only: looks up app listings by this app's publisher and the comments on them."""
import asyncio, json, re, sys
import websockets

CH = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"

def key(npub):
    """The hex key in an npub."""
    bits = "".join(f"{CH.index(c):05b}" for c in npub[5:-6])
    return "".join(f"{int(bits[i:i + 8], 2):02x}" for i in range(0, len(bits) // 8 * 8, 8))

async def ask(url, *filters):
    """Every stored event for the filters, and anything else the relay said."""
    out, said = [], []
    try:
        async with websockets.connect(url, open_timeout=8, max_size=None) as ws:
            await ws.send(json.dumps(["REQ", "a", *filters]))
            while True:
                m = json.loads(await asyncio.wait_for(ws.recv(), 8))
                if m[0] == "EVENT": out.append(m[2])
                else: said.append(m)
                if m[0] in ("EOSE", "CLOSED"): break
    except Exception as e:
        said.append(repr(e)[:200])
    return out, said

async def main():
    found, said = await ask("wss://relay.zapstore.dev", {"kinds": [32267], "#d": ["app.struthio.nostr"], "limit": 5})
    print("ZINO LISTING", [(e["pubkey"], e["created_at"]) for e in found], said)
    pk = found[0]["pubkey"]
    print("publisher", pk)
    urls = ["wss://relay.zapstore.dev", "wss://relay.damus.io", "wss://nos.lol", "wss://relay.primal.net", "wss://relay.ditto.pub"]
    addresses = set()
    for u in urls:
        ev, said = await ask(u, {"kinds": [32267], "authors": [pk], "limit": 20})
        print("LISTINGS", u, said)
        for e in ev:
            d = next((t[1] for t in e["tags"] if t[0] == "d"), "")
            addresses.add(f"32267:{pk}:{d}"); print("  ", d, e["id"][:12], e["created_at"], "content", len(e["content"]))
    comments = {}
    for u in urls:
        ev, said = await ask(u, {"kinds": [1, 1111], "#p": [pk], "limit": 200}, {"kinds": [1111], "#A": sorted(addresses) or ["x"], "limit": 100})
        print("COMMENTS", u, len(ev), said)
        for e in ev:
            if "check this out" in e["content"] or any(t[0] == "A" for t in e["tags"]): comments.setdefault(e["id"], (e, []))[1].append(u)
    for e, where in list(comments.values())[:12]:
        hit = "<<<" if "check this out" in e["content"] else ""
        print("COMMENT", hit, e["kind"], e["id"][:12], e["created_at"], where); [print("    ", t) for t in e["tags"]]
        if not hit: continue
        for t in e["tags"]:
            if t[0] in "AaEe" and len(t) > 1:
                p = t[1].split(":", 2)
                f = {"kinds": [int(p[0])], "authors": [p[1]], "#d": [p[2]], "limit": 1} if len(p) == 3 else {"ids": [t[1]]}
                for u in urls:
                    ev, said = await ask(u, f); print("  LOOKUP", t[0], u, [(x["kind"], x["id"][:12], x["created_at"]) for x in ev], said)

asyncio.run(main())
