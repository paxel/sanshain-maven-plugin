package com.sanshain.maven;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.*;

public class SanshainCacheTest {

    @TempDir
    File tempDir;

    @Test
    public void testRequireEntryRoundTrip() throws IOException {
        SanshainCache cache = new SanshainCache(tempDir);
        String key = SanshainCache.requireKey("user-service", "1.2.0", "GET", "/api/v1/users", null, "output", null);
        assertNull(cache.getRequireEntry(key));

        cache.updateRequireEntry(key, "\"sha256:def456\"");
        cache.save();

        SanshainCache cache2 = new SanshainCache(tempDir);
        SanshainCache.RequireEntry entry = cache2.getRequireEntry(key);
        assertNotNull(entry);
        assertEquals("\"sha256:def456\"", entry.etag);
        assertNotNull(entry.lastFetched);
    }

    @Test
    public void testRequireKeyFormats() {
        assertEquals("svc|1.2.0|GET|/api|out=output", SanshainCache.requireKey("svc", "1.2.0", "GET", "/api", null, "output", null));
        assertEquals("svc|1.2.0|bundle|out=output", SanshainCache.requireBundleKey("svc", "1.2.0", null, "output", null));
    }

    @Test
    public void testCorruptedCacheStartsFresh() throws IOException {
        File cacheFile = new File(tempDir, ".sanshain-cache.json");
        Files.writeString(cacheFile.toPath(), "not valid json{{{");

        SanshainCache cache = new SanshainCache(tempDir);
        assertNull(cache.getRequireEntry("anything"));
    }

    @Test
    public void testMissingCacheStartsFresh() {
        SanshainCache cache = new SanshainCache(new File(tempDir, "nonexistent"));
        assertNull(cache.getRequireEntry("anything"));
    }

    @Test
    public void testOldProvidesSectionIsHarmless() throws IOException {
        File cacheFile = new File(tempDir, ".sanshain-cache.json");
        Files.writeString(cacheFile.toPath(), "{\n"
                + "  \"provides\": {\"openapi.yaml\": {\"content_hash\": \"sha256:abc\", \"last_provided\": \"2026-01-01T00:00:00Z\"}},\n"
                + "  \"requires\": {\"svc|1.0.0|bundle\": {\"etag\": \"\\\"e1\\\"\", \"last_fetched\": \"2026-01-01T00:00:00Z\"}}\n"
                + "}");

        SanshainCache cache = new SanshainCache(tempDir);
        assertEquals("\"e1\"", cache.getRequireEntry("svc|1.0.0|bundle").etag);
        cache.updateRequireEntry("svc|2.0.0|bundle", "\"e2\"");
        cache.save();
        assertEquals("\"e2\"", new SanshainCache(tempDir).getRequireEntry("svc|2.0.0|bundle").etag);
    }

    @Test
    public void testFormatIsPartOfTheKey() {
        assertEquals("svc|1.2.0|SUB|orders|format=openapi|out=out", SanshainCache.requireKey("svc", "1.2.0", "SUB", "orders", "openapi", "out", null));
        assertEquals("svc|1.2.0|bundle|format=openapi|out=out", SanshainCache.requireBundleKey("svc", "1.2.0", "openapi", "out", null));
        assertNotEquals(SanshainCache.requireKey("svc", "1.2.0", "SUB", "orders", null, "out", null),
                SanshainCache.requireKey("svc", "1.2.0", "SUB", "orders", "openapi", "out", null));
    }

    @Test
    public void testOutputDirectoryIsPartOfTheKey() {
        assertNotEquals(SanshainCache.requireKey("svc", "1.2.0", "GET", "/api", null, "a", null),
                SanshainCache.requireKey("svc", "1.2.0", "GET", "/api", null, "b", null));
        assertNotEquals(SanshainCache.requireBundleKey("svc", "1.2.0", null, "a", null),
                SanshainCache.requireBundleKey("svc", "1.2.0", null, "b", null));
    }

    @Test
    public void testOutputFileIsPartOfTheKeyOnlyWhenSet() {
        assertEquals("svc|1.2.0|GET|/api|out=out|file=users.yaml",
                SanshainCache.requireKey("svc", "1.2.0", "GET", "/api", null, "out", "users.yaml"));
        assertEquals("svc|1.2.0|bundle|format=openapi|out=out|file=users.yaml",
                SanshainCache.requireBundleKey("svc", "1.2.0", "openapi", "out", "users.yaml"));
        assertEquals("svc|1.2.0|GET|/api|out=out", SanshainCache.requireKey("svc", "1.2.0", "GET", "/api", null, "out", null));
        assertEquals("svc|1.2.0|bundle|out=out", SanshainCache.requireBundleKey("svc", "1.2.0", null, "out", null));
        assertNotEquals(SanshainCache.requireKey("svc", "1.2.0", "GET", "/api", null, "out", "a.yaml"),
                SanshainCache.requireKey("svc", "1.2.0", "GET", "/api", null, "out", "b.yaml"));
    }

    @Test
    public void testStateWithoutRequiresStartsFresh() throws IOException {
        // Found by StateFuzzTest: neither content may leave the state without its map of requires.
        for (String content : new String[] {"null", "{\"requires\":null}"}) {
            Files.writeString(new File(tempDir, ".sanshain-cache.json").toPath(), content);

            SanshainCache cache = new SanshainCache(tempDir);
            assertNull(cache.getRequireEntry("key"));
            cache.updateRequireEntry("key", "etag");
            assertEquals("etag", cache.getRequireEntry("key").etag);
        }
    }

    @Test
    public void testSaveCreatesAMissingTargetDirectory() throws IOException {
        File target = new File(tempDir, "module/target");
        SanshainCache cache = new SanshainCache(target);
        cache.updateRequireEntry("k", "\"e\"");
        cache.save();
        assertEquals("\"e\"", new SanshainCache(target).getRequireEntry("k").etag);
    }
}
