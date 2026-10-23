#!/usr/bin/env python3
"""B4.2b: limit range observation to anonymized in-memory intervals only."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
src = root / "android/app/src/main/kotlin/dev/omniflow/omniflow"
ledger = (src / "MediaRangeOverlapLedger.kt").read_text(encoding="utf-8")
stats = (src / "MediaNetworkStats.kt").read_text(encoding="utf-8")
ui = (src / "MediaDownloadsActivity.kt").read_text(encoding="utf-8")
store = (src / "MediaOfflineDownloads.kt").read_text(encoding="utf-8")
router = (src / "RouterEntryActivity.kt").read_text(encoding="utf-8")

for term in ("MAX_RESOURCES = 96", "MAX_INTERVALS_PER_ROLE = 48",
             "opaqueResourceKey.length != 64", "@Synchronized", "insertCoalesced",
             "val other =", "retainedResourceCount()"):
    assert term in ledger, term
assert "URI(" not in ledger and "Log." not in ledger
assert "DataSpec" not in ledger, "Ledger must remain testable without Android"
for term in ("IdentityHashMap<DataSource, NetworkTransfer>",
             "MessageDigest.getInstance(\"SHA-256\")",
             "dataSpec.httpRequestHeaders",
             "dataSpec.uri.toString()",
             "MediaRangeOverlapLedger.record(",
             "suspectedOverlapBytes.addAndGet(overlap)",
             "trackedRequests.incrementAndGet()",
             "synchronized(active) { active.remove(source) }"):
    assert term in stats, term
assert "return digest.joinToString" in stats
assert "fun resetCounters()" in stats
assert "MediaRangeOverlapLedger.reset()" in stats
assert "@Synchronized fun reset()" in ledger
assert "MediaNetworkStats.resetCounters()" in ui
for term in ("stats.suspectedOverlap", "stats.trackedNetworkRequests",
             "仅当前进程、有限窗口估算"):
    assert term in ui, term
assert "MediaNetworkStats.listener(role)" in store
assert "MediaNetworkStats.Role.DOWNLOAD" in store
assert "MediaNetworkStats.Role.PLAYER" in store
assert "MediaRangeOverlapLedger" not in router
assert (root / "android/app/src/test/kotlin/dev/omniflow/omniflow/MediaRangeOverlapLedgerTest.kt").exists()
for name in ("bootstrap.sh", "bootstrap.ps1"):
    script = (root / "scripts" / name).read_text(encoding="utf-8")
    assert "MediaRangeOverlapLedger.kt" in script
    assert "MediaRangeOverlapLedgerTest.kt" in script
print("B4.2b: bounded SHA-256 keyed overlap estimate, UI diagnostics and Router isolation.")
