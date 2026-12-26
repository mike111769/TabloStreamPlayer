package com.tablostream.player;

import java.util.List;

/** Standalone JVM harness invoking the production GuideCacheStore Kotlin classes. */
public final class GuideCacheStoreHarness {
    private static final long HOUR = 60L * 60L * 1000L;
    private static final long DAY = 24L * HOUR;
    private static final long NOW = 1_000_000_000L;
    private static final GuideCacheIdentity IDENTITY =
            new GuideCacheIdentity("user@example.com", "profile-a", "server-a");
    private GuideCacheStoreHarness() {}

    public static void main(String[] args) {
        testSerializationAndImmediateLoad();
        testMissingAndMalformedStorage();
        testSchemaAndFutureTimeHandling();
        testIdentityIsolation();
        testStaleFallbackAndReplacement();
        testDuplicateRefreshGuard();
        System.out.println("PASS: 6 JVM guide-cache integration groups against production Kotlin");
    }

    private static void testSerializationAndImmediateLoad() {
        MemoryStorage storage = new MemoryStorage();
        GuideCacheStore writer = new GuideCacheStore(storage);
        List<GuideCacheChannel> expected = List.of(
                new GuideCacheChannel("id:one\n雪", 2, 1, "Call:Sign", "Network|A"),
                new GuideCacheChannel("id-two", 5, 4, "SECOND", "Network B"));
        writer.save(IDENTITY, expected, NOW);
        check(storage.payload != null && !storage.payload.isEmpty(), "encoded cache should be written");
        GuideCacheRead loaded = new GuideCacheStore(storage).read(IDENTITY, NOW + HOUR);
        check(loaded.getState() == GuideCacheState.FRESH, "valid cache should load fresh");
        check(loaded.getChannels().equals(expected), "serialized channel data should round-trip exactly");
        check(!new GuideCacheStore(storage).shouldRefresh(loaded), "fresh startup cache should not refresh");
    }

    private static void testMissingAndMalformedStorage() {
        MemoryStorage missing = new MemoryStorage();
        GuideCacheRead noCache = new GuideCacheStore(missing).read(IDENTITY, NOW);
        check(noCache.getState() == GuideCacheState.INVALID && noCache.getChannels().isEmpty(),
                "missing cache should return empty");
        MemoryStorage malformed = new MemoryStorage();
        malformed.payload = "not-a-valid-envelope";
        GuideCacheRead corrupt = new GuideCacheStore(malformed).read(IDENTITY, NOW);
        check(corrupt.getState() == GuideCacheState.INVALID && malformed.payload == null,
                "malformed cache should be invalidated");
        MemoryStorage truncated = new MemoryStorage();
        truncated.payload = "15:TABLO_OTA_GUIDE2:1";
        new GuideCacheStore(truncated).read(IDENTITY, NOW);
        check(truncated.payload == null, "truncated cache should be invalidated");
    }

    private static void testSchemaAndFutureTimeHandling() {
        MemoryStorage storage = new MemoryStorage();
        GuideCacheStore store = new GuideCacheStore(storage);
        store.save(IDENTITY, sample(), NOW);
        storage.payload = replaceSchema(storage.payload, "2");
        check(store.read(IDENTITY, NOW).getState() == GuideCacheState.INVALID,
                "unknown schema should be invalidated");
        store.save(IDENTITY, sample(), NOW + 1);
        check(store.read(IDENTITY, NOW).getState() == GuideCacheState.INVALID,
                "future timestamp should be invalidated");
        store.save(IDENTITY, sample(), NOW - 8 * DAY);
        check(store.read(IDENTITY, NOW).getState() == GuideCacheState.INVALID,
                "expired entry should be invalidated");
    }

    private static void testIdentityIsolation() {
        MemoryStorage storage = new MemoryStorage();
        GuideCacheStore store = new GuideCacheStore(storage);
        store.save(IDENTITY, sample(), NOW);
        check(store.read(new GuideCacheIdentity("other@example.com", "profile-a", "server-a"), NOW)
                .getState() == GuideCacheState.INVALID, "account fingerprint mismatch");
        store.save(IDENTITY, sample(), NOW);
        check(store.read(new GuideCacheIdentity("user@example.com", "profile-b", "server-a"), NOW)
                .getState() == GuideCacheState.INVALID, "profile fingerprint mismatch");
        store.save(IDENTITY, sample(), NOW);
        check(store.read(new GuideCacheIdentity("user@example.com", "profile-a", "server-b"), NOW)
                .getState() == GuideCacheState.INVALID, "server fingerprint mismatch");
        MemoryStorage incompleteStorage = new MemoryStorage();
        GuideCacheStore incompleteStore = new GuideCacheStore(incompleteStorage);
        incompleteStore.save(IDENTITY, sample(), NOW);
        check(incompleteStore.read(new GuideCacheIdentity("", "profile-a", "server-a"), NOW)
                .getState() == GuideCacheState.INVALID && incompleteStorage.payload == null,
                "incomplete session identity should invalidate cache without throwing");
        check(IDENTITY.fingerprint().equals(
                new GuideCacheIdentity(" User@Example.com ", "profile-a", "server-a").fingerprint()),
                "normalized identity should retain stable fingerprint");
    }

    private static void testStaleFallbackAndReplacement() {
        MemoryStorage storage = new MemoryStorage();
        GuideCacheStore store = new GuideCacheStore(storage);
        store.save(IDENTITY, sample(), NOW - DAY - 1);
        GuideCacheRead stale = store.read(IDENTITY, NOW);
        check(stale.getState() == GuideCacheState.STALE && stale.getChannels().equals(sample()),
                "stale cache remains usable while refresh is needed");
        check(store.shouldRefresh(stale), "stale cache requests refresh");
        check(store.read(IDENTITY, NOW).getChannels().equals(sample()),
                "failed refresh leaves prior cache usable when no write occurs");
        List<GuideCacheChannel> fresh = List.of(new GuideCacheChannel("new-id", 9, 1, "NEW", "Network"));
        store.save(IDENTITY, fresh, NOW);
        check(store.read(IDENTITY, NOW).getChannels().equals(fresh),
                "successful refresh replaces the prior envelope");
    }

    private static void testDuplicateRefreshGuard() {
        GuideRefreshGuard guard = new GuideRefreshGuard();
        check(guard.tryStart(), "first refresh starts");
        check(guard.isActive(), "guard reports active");
        check(!guard.tryStart(), "duplicate refresh is rejected");
        guard.finish();
        check(!guard.isActive() && guard.tryStart(), "later refresh can start after finish");
        guard.finish();
    }

    private static List<GuideCacheChannel> sample() {
        return List.of(new GuideCacheChannel("id-one", 2, 1, "CALL", "NETWORK"));
    }

    private static String replaceSchema(String input, String replacement) {
        int magicEnd = input.indexOf("TABLO_OTA_GUIDE") + "TABLO_OTA_GUIDE".length();
        int colon = input.indexOf(':', magicEnd);
        int length = Integer.parseInt(input.substring(magicEnd, colon));
        int start = colon + 1;
        String old = input.substring(start, start + length);
        return input.substring(0, magicEnd) + replacement.length() + ":" + replacement
                + input.substring(start + length);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class MemoryStorage implements GuideCacheStorage {
        private String payload;
        @Override public String read() { return payload; }
        @Override public boolean write(String value) { payload = value; return true; }
        @Override public boolean clear() { payload = null; return true; }
    }
}
