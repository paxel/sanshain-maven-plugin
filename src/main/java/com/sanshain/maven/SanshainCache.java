package com.sanshain.maven;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Manages the local ETag cache for Sanshain require operations.
 * State file location: target/.sanshain-cache.json (deleted on mvn clean).
 *
 * <p>Provides are never cached: every provide uploads, and the service treats an identical
 * re-provide as a no-op. A {@code provides} section left by an older plugin is ignored.</p>
 */
public class SanshainCache {

    private static final String CACHE_FILE_NAME = ".sanshain-cache.json";
    private static final ObjectMapper MAPPER = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private final File cacheFile;
    private final CacheState state;

    /**
     * Creates a cache instance for the given target directory.
     * @param targetDir the Maven target directory
     */
    public SanshainCache(File targetDir) {
        this.cacheFile = new File(targetDir, CACHE_FILE_NAME);
        this.state = load();
    }

    private CacheState load() {
        if (cacheFile.exists()) {
            try {
                CacheState read = MAPPER.readValue(cacheFile, CacheState.class);
                // A file that says `null`, or `"requires": null`, holds no entry.
                if (read == null) {
                    return new CacheState();
                }
                if (read.requires == null) {
                    read.requires = new LinkedHashMap<>();
                }
                return read;
            } catch (IOException e) {
                // Corrupted cache — start fresh
                return new CacheState();
            }
        }
        return new CacheState();
    }

    /**
     * Persists the current state to disk.
     * @throws IOException if writing fails
     */
    public void save() throws IOException {
        Path directory = cacheFile.toPath().toAbsolutePath().getParent();
        if (directory != null) {
            Files.createDirectories(directory);
        }
        MAPPER.writeValue(cacheFile, state);
    }

    /**
     * Gets the cached require entry for a require key.
     * @param key the require identifier (e.g. "user-service|1.2.0|GET|/api/v1/users|out=target/generated-sources/sanshain")
     * @return the cached entry, or null if not found
     */
    public RequireEntry getRequireEntry(String key) {
        return state.requires.get(key);
    }

    /**
     * Updates the cached require entry after a successful require.
     * @param key  the require identifier
     * @param etag the ETag value from the response
     */
    public void updateRequireEntry(String key, String etag) {
        RequireEntry entry = new RequireEntry();
        entry.etag = etag;
        entry.lastFetched = Instant.now().toString();
        state.requires.put(key, entry);
    }

    /**
     * Builds a require cache key from the given parameters.
     * @param serviceName the service name
     * @param version     the pinned version
     * @param method      the HTTP method
     * @param path        the API path
     * @param format      the requested format, or null for the native one
     * @param output      the output directory, as {@link RequireMojo} names it
     * @param outputFile  the {@code outputFile} of the require, or null when it is not set
     * @return the cache key; the format, the output directory and a set {@code outputFile} are
     *         part of it, so neither two formats, two directories nor two files share an ETag;
     *         without {@code outputFile} it is the key of earlier releases
     */
    public static String requireKey(String serviceName, String version, String method, String path, String format,
                                    String output, String outputFile) {
        return serviceName + "|" + version + "|" + method + "|" + path + formatSuffix(format) + outputSuffix(output)
                + fileSuffix(outputFile);
    }

    /**
     * Builds a require-bundle cache key from the given parameters.
     * @param serviceName the service name
     * @param version     the pinned version
     * @param format      the requested format, or null for the native one
     * @param output      the output directory, as {@link RequireMojo} names it
     * @param outputFile  the {@code outputFile} of the require, or null when it is not set
     * @return the cache key; the format, the output directory and a set {@code outputFile} are
     *         part of it, so neither two formats, two directories nor two files share an ETag;
     *         without {@code outputFile} it is the key of earlier releases
     */
    public static String requireBundleKey(String serviceName, String version, String format, String output,
                                          String outputFile) {
        return serviceName + "|" + version + "|bundle" + formatSuffix(format) + outputSuffix(output)
                + fileSuffix(outputFile);
    }

    private static String formatSuffix(String format) {
        return format == null ? "" : "|format=" + format;
    }

    private static String outputSuffix(String output) {
        return "|out=" + output;
    }

    private static String fileSuffix(String outputFile) {
        return outputFile == null ? "" : "|file=" + outputFile;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    static class CacheState {
        @JsonProperty("requires")
        public Map<String, RequireEntry> requires = new LinkedHashMap<>();
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class RequireEntry {
        @JsonProperty("etag")
        public String etag;
        @JsonProperty("last_fetched")
        public String lastFetched;
    }
}
