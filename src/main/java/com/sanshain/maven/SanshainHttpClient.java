package com.sanshain.maven;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyManagementException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;
import java.net.Socket;
import javax.net.ssl.SSLEngine;

import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.logging.Log;

/**
 * HTTP client for communicating with a Sanshain 2.x service.
 *
 * <p>Speaks only the 2.0 wire contract: provides carry a declared {@code stability}
 * ({@code snapshot}/{@code ga}) and read the version from the spec itself; requires pin an exact
 * {@code version}. There is no branch, no long-polling, and no optimistic concurrency.</p>
 */
public class SanshainHttpClient {

    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

    private final HttpClient httpClient;
    private final Log log;
    private final ObjectMapper objectMapper;

    /** Sanshain-Warning values received since the last {@link #takeWarnings()}, in order. */
    private final List<String> warnings = new ArrayList<>();

    /** The warning for a service that refuses annotations, printed once per client. */
    static final String ANNOTATIONS_REFUSED =
            "Sanshain Service before 2.13.0 does not take annotations; sending without them";

    /**
     * The alert cat (sanmvn-1013), printed once before the upgrade notices of a run and before
     * what {@code sanshain:upgrade} moves.
     */
    static final List<String> ALERT_CAT = List.of(
            " /\\_/\\   !",
            "( o.o )  !  upgrade available",
            " > ^ <   !");

    /** Upgrade proposals of this client's requires, {@code producer pinned -> upgrade}. */
    private final List<String> upgrades = new ArrayList<>();

    /** The warning for a service that refuses the catalog push's Sanshain tag. */
    static final String CATALOG_TAG_REFUSED =
            "Sanshain Service before 2.20.0 does not take the catalog tag; pushed without it";

    /** Set once the service refused annotations: later calls of this client send none. */
    private boolean annotationsRefused;

    /** The warning for a service that refuses the require-set hash, printed once per client. */
    static final String REQUIRES_HASH_REFUSED =
            "Sanshain Service before 2.18.0 does not take the require-set hash; requiring without it";

    /** Set once the service refused the require-set hash: later requires of this client send none. */
    private boolean requiresHashRefused;

    /** Memoized result of the lazy GET /version probe (at most one per client); null if unknown. */
    private boolean serverVersionChecked;
    private String serverVersion;

    /**
     * Constructs a new SanshainHttpClient.
     * @param log the Maven log
     */
    public SanshainHttpClient(Log log) {
        this(log, createHttpClient(log, false));
    }

    /**
     * Constructs a new SanshainHttpClient.
     * @param log      the Maven log
     * @param insecure true if SSL certificate errors should be ignored
     */
    public SanshainHttpClient(Log log, boolean insecure) {
        // Built before the object exists: a failure leaves no half-constructed client behind.
        this(log, createHttpClient(log, insecure));
    }

    private SanshainHttpClient(Log log, HttpClient httpClient) {
        this.log = log;
        this.objectMapper = new ObjectMapper();
        this.httpClient = httpClient;
    }

    private static HttpClient createHttpClient(Log log, boolean insecure) {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL);

        if (insecure) {
            log.warn("SSL certificate validation is disabled (insecure=true)");
            try {
                SSLContext sslContext = SSLContext.getInstance("TLS");
                sslContext.init(null, new TrustManager[]{new InsecureTrustManager()}, new SecureRandom());
                builder.sslContext(sslContext);
                SSLParameters sslParameters = sslContext.getDefaultSSLParameters();
                // Disable hostname verification
                sslParameters.setEndpointIdentificationAlgorithm(null);
                builder.sslParameters(sslParameters);
            } catch (NoSuchAlgorithmException | KeyManagementException e) {
                log.error("Failed to initialize insecure SSL context", e);
            }
        }

        return builder.build();
    }

    private static class InsecureTrustManager extends X509ExtendedTrustManager {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {}

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {}

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) {}

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) {}

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {}

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {}

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    /**
     * Provides a specification to the Sanshain service under its declared stability. The version
     * of the Provide is not a parameter — the server reads it from the spec content itself
     * ({@code info.version}, or the {@code // sanshain-version:} comment for proto).
     *
     * @param baseUrl      the base URL of the Sanshain service
     * @param token        the authentication token (optional)
     * @param producerName the name of the Producer providing the specification
     * @param content      the full specification content
     * @param stability    the declared stability ({@code snapshot} or {@code ga})
     * @param compression  true if GZIP compression should be used
     * @param dryRun       true to validate and classify without storing
     * @param apiType      the type of API (openapi, asyncapi, proto)
     * @param specFile     the spec file the content came from, named in 409 remediation hints
     * @param stream       the graph this build speaks for (trunk, a sanshain-branch, or neither)
     * @param origin       what this build says about why (build URL, change URL, tickets, note)
     * @param annotations  the build's annotations; a provide sends both scopes
     * @return the parsed provide response, or null if the 202 body could not be parsed
     * @throws MojoExecutionException if the request fails or is rejected
     */
    public ProvideResponse postProvide(String baseUrl, String token, String producerName, String content,
                            String stability, boolean compression, boolean dryRun, String apiType,
                            String specFile, SanshainStream stream, SanshainOrigin origin,
                            SanshainAnnotations annotations)
            throws MojoExecutionException {
        String path = providePath(apiType);
        String contentField = contentField(apiType);
        String versionHint = versionHint(apiType);

        // An older service refuses a field it does not know by name, one field per answer. Each
        // refusal drops that field and repeats the provide: the provide itself must not fail for a
        // fact the service cannot store. A 2.8 service refuses both, in either order; a service
        // before 2.18.0 refuses the git branches, and only those are dropped.
        boolean sendOrigin = origin != null && !origin.isNone();
        SanshainOrigin sentOrigin = sendOrigin ? origin : SanshainOrigin.none();
        List<Map<String, String>> sentAnnotations = annotationsToSend(annotations == null ? null : annotations.forProvide());
        while (true) {
            ProvidePayload payload = new ProvidePayload(producerName, normalizeLineEndings(content), stability,
                    dryRun, contentField, stream, sendOrigin ? sentOrigin : SanshainOrigin.none(), sentAnnotations);
            String json;
            try {
                json = objectMapper.writeValueAsString(payload);
            } catch (JsonProcessingException e) {
                throw new MojoExecutionException("Failed to build JSON for " + path, e);
            }
            try {
                return postProvideInternal(baseUrl, path, token, json, compression, versionHint, specFile,
                        sendOrigin, sendOrigin && sentOrigin.hasGitBranch(), sentAnnotations != null);
            } catch (GitBranchNotSupported e) {
                log.warn(GIT_BRANCH_REFUSED);
                sentOrigin = sentOrigin.withoutGitBranch();
                sendOrigin = !sentOrigin.isNone();
            } catch (AnnotationsNotSupported e) {
                refuseAnnotations();
                sentAnnotations = null;
            } catch (OriginNotSupported e) {
                log.warn("Sanshain Service before 2.9.0 does not take the build's origin; providing without it");
                sendOrigin = false;
            } catch (ProvideRejected e) {
                if (e.explainedByReport()) {
                    printReportAfterRefusal(baseUrl, token, producerName, apiType, content, stability, specFile);
                }
                throw e;
            }
        }
    }

    /**
     * A provide refused by the version rules (409), with the rule the service named, or null when
     * the service predates 2.22.0 and names none.
     */
    static final class ProvideRejected extends MojoExecutionException {
        private static final long serialVersionUID = 1L;

        private final String rule;

        ProvideRejected(String message, String rule) {
            super(message);
            this.rule = rule;
        }

        /** Whether a compatibility report explains the refusal: a break without a major, or a changed GA. */
        boolean explainedByReport() {
            return "breaking_without_major".equals(rule) || "immutable_ga".equals(rule);
        }
    }

    /**
     * Prints the compatibility report of a refused provide. The provide fails either way: a
     * report that cannot be had is a warning, never the build's failure in its place.
     */
    private void printReportAfterRefusal(String baseUrl, String token, String producerName, String apiType,
                                         String content, String stability, String specFile) {
        try {
            CompatibilityReport report = postCompatibilityReport(baseUrl, token, producerName, apiType,
                    content, stability);
            if (report == null) {
                log.warn(noCompatibilityReport(baseUrl));
                return;
            }
            for (String line : report.lines(specFile)) {
                log.error(line);
            }
        } catch (MojoExecutionException | RuntimeException e) {
            log.warn("No compatibility report: " + e.getMessage());
        }
    }

    /**
     * The warning for a service that has no compatibility report.
     *
     * @param baseUrl the base URL of the Sanshain service
     * @return the warning line
     */
    static String noCompatibilityReport(String baseUrl) {
        return "Sanshain " + baseUrl + " has no compatibility report (needs 2.22.0)";
    }

    /**
     * Asks the service whether a spec would be accepted, and what breaks if not (Sanshain Service
     * 2.22.0). Stores nothing; any token works, a read-only one too.
     *
     * @param baseUrl      the base URL of the Sanshain service
     * @param token        the authentication token (optional)
     * @param producerName the name of the Producer of the spec
     * @param apiType      the type of API (openapi, asyncapi, proto)
     * @param content      the full specification content
     * @param stability    the declared stability ({@code snapshot} or {@code ga})
     * @return the report, or null when the service has no compatibility report (404)
     * @throws MojoExecutionException if the request fails or the spec is unreadable
     */
    public CompatibilityReport postCompatibilityReport(String baseUrl, String token, String producerName,
                                                       String apiType, String content, String stability)
            throws MojoExecutionException {
        Map<String, String> request = new java.util.LinkedHashMap<>();
        request.put("producername", producerName);
        request.put("api_type", apiType);
        request.put("content", normalizeLineEndings(content));
        request.put("stability", stability);
        String json;
        try {
            json = objectMapper.writeValueAsString(request);
        } catch (JsonProcessingException e) {
            throw new MojoExecutionException("Failed to build JSON for /compatibility-report", e);
        }
        String url = baseUrl + "/compatibility-report";
        try {
            HttpResponse<byte[]> response = postJson(url, token, json);
            int status = response.statusCode();
            String responseBody = extractResponseBody(response);
            log.debug("Response status: " + status);
            if (status == 404) {
                return null;
            }
            if (status == 400) {
                throw new MojoExecutionException("Compatibility report refused (400), the spec is unreadable: "
                        + sanitize(responseBody));
            }
            if (status != 200) {
                throw new MojoExecutionException("Compatibility report failed (" + status + "): "
                        + sanitize(responseBody));
            }
            try {
                return objectMapper.readValue(responseBody, CompatibilityReport.class);
            } catch (JsonProcessingException e) {
                throw new MojoExecutionException("Could not read the compatibility report: " + sanitize(responseBody), e);
            }
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to connect to Sanshain service at " + url, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MojoExecutionException("Request interrupted", e);
        }
    }

    /**
     * The annotations a call sends: none once the service refused them, and none when there are
     * none, so the field is omitted.
     */
    private List<Map<String, String>> annotationsToSend(List<Map<String, String>> entries) {
        return annotationsRefused || entries == null || entries.isEmpty() ? null : entries;
    }

    private void refuseAnnotations() {
        if (!annotationsRefused) {
            log.warn(ANNOTATIONS_REFUSED);
        }
        annotationsRefused = true;
    }

    /** The require-set hash a require sends: none once the service refused it. */
    private String requiresHashToSend(String requiresHash) {
        return requiresHashRefused ? null : requiresHash;
    }

    private void refuseRequiresHash() {
        if (!requiresHashRefused) {
            log.warn(REQUIRES_HASH_REFUSED);
        }
        requiresHashRefused = true;
    }

    /**
     * A refusal naming {@code requires_hash}: the service predates require-set versions (before
     * 2.18.0) — a 400 for the require query parameter, a 422 for the bundle body field.
     */
    static final class RequiresHashNotSupported extends MojoExecutionException {
        private static final long serialVersionUID = 1L;

        RequiresHashNotSupported(String message) {
            super(message);
        }
    }

    /** Whether a refusal names {@code requires_hash} as the unknown field. */
    static boolean namesRequiresHashField(String body) {
        return body != null && body.contains("unknown field `requires_hash`");
    }

    /**
     * Notes the {@code X-Sanshain-Upgrade} of a require answer: a newer version none of the
     * required endpoints breaks in. Information only, never a warning.
     */
    private void noteUpgrade(HttpResponse<?> response, String producerName, String version) {
        response.headers().firstValue("X-Sanshain-Upgrade")
                .map(String::trim)
                .filter(v -> !v.isEmpty())
                .ifPresent(v -> upgrades.add(producerName + " " + version + " -> " + v));
    }

    /**
     * Hands over the upgrade proposals noted since the last call.
     *
     * @return {@code producer pinned -> upgrade}, in the order received
     */
    public List<String> takeUpgrades() {
        List<String> taken = new ArrayList<>(upgrades);
        upgrades.clear();
        return taken;
    }

    /**
     * Asks the service's upgrade plan (Sanshain Service 2.20.0): per require the newest version
     * none of its endpoints breaks in, and the replacements to follow. Records nothing.
     *
     * @param baseUrl  the base URL of the Sanshain service
     * @param token    the authentication token (optional)
     * @param requires the requires, each {@code {producername, api_type, version, endpoints}}
     * @return the plan entries in the order sent, or null when the service has no upgrade plan
     * @throws MojoExecutionException if the request fails or is rejected
     */
    public com.fasterxml.jackson.databind.JsonNode postUpgradePlan(String baseUrl, String token,
                                                                    List<Map<String, Object>> requires)
            throws MojoExecutionException {
        String json;
        try {
            json = objectMapper.writeValueAsString(Map.of("requires", requires));
        } catch (JsonProcessingException e) {
            throw new MojoExecutionException("Failed to build JSON for /upgrade-plan", e);
        }
        String url = baseUrl + "/upgrade-plan";
        try {
            HttpResponse<byte[]> response = postJson(url, token, json);
            int status = response.statusCode();
            String responseBody = extractResponseBody(response);
            if (status == 404) {
                return null;
            }
            if (status != 200) {
                throw new MojoExecutionException("Upgrade plan failed (" + status + "): " + sanitize(responseBody));
            }
            com.fasterxml.jackson.databind.JsonNode plan = objectMapper.readTree(responseBody).path("plan");
            if (!plan.isArray()) {
                throw new MojoExecutionException("Could not read the upgrade plan: " + sanitize(responseBody));
            }
            return plan;
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to connect to Sanshain service at " + url, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MojoExecutionException("Request interrupted", e);
        }
    }

    /**
     * Sends an uncompressed JSON body by POST and collects the response's warnings.
     *
     * @param url   the full URL
     * @param token the authentication token (optional)
     * @param json  the request body
     * @return the response
     * @throws IOException          if the service cannot be reached
     * @throws InterruptedException if the call is interrupted
     */
    private HttpResponse<byte[]> postJson(String url, String token, String json)
            throws IOException, InterruptedException {
        HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Content-Type", "application/json")
                .timeout(REQUEST_TIMEOUT)
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        if (token != null && !token.isEmpty()) {
            requestBuilder.header("Authorization", "Bearer " + token);
        }
        log.debug("POST " + url);
        HttpResponse<byte[]> response = httpClient.send(requestBuilder.build(),
                HttpResponse.BodyHandlers.ofByteArray());
        collectWarnings(response);
        return response;
    }

    /** A 422 naming {@code tag} on a catalog push: the service predates 2.20.0. */
    static final class CatalogTagNotSupported extends MojoExecutionException {
        private static final long serialVersionUID = 1L;

        CatalogTagNotSupported(String message) {
            super(message);
        }
    }

    /**
     * A refusal naming the {@code annotations} field: the service predates annotations (before
     * 2.13.0) — a 422 for a body field, a 400 for the require query parameter.
     */
    static final class AnnotationsNotSupported extends MojoExecutionException {
        private static final long serialVersionUID = 1L;

        AnnotationsNotSupported(String message) {
            super(message);
        }
    }

    /**
     * Whether a refusal names {@code annotations} as the unknown field. Matched exactly: the 422 of
     * a 2.13.0 service's predecessors lists every known field after "expected one of", so the
     * bare word is not enough.
     */
    static boolean namesAnnotationsField(String body) {
        return body != null && body.contains("unknown field `annotations`");
    }

    /** A 422 naming an origin field: the service predates the origin (before 2.9.0). */
    static final class OriginNotSupported extends MojoExecutionException {
        private static final long serialVersionUID = 1L;

        OriginNotSupported(String message) {
            super(message);
        }
    }

    /** The warning for a service that refuses the git branches of the origin. */
    static final String GIT_BRANCH_REFUSED =
            "Sanshain Service before 2.18.0 does not take the git branch; providing without it";

    /** A 422 naming a git branch field: the service predates them (before 2.18.0). */
    static final class GitBranchNotSupported extends MojoExecutionException {
        private static final long serialVersionUID = 1L;

        GitBranchNotSupported(String message) {
            super(message);
        }
    }

    /** Whether a 422 body names {@code git_branch} or {@code git_target_branch} as unknown. */
    static boolean namesGitBranchField(String body) {
        return body != null && (body.contains("unknown field `git_branch`")
                || body.contains("unknown field `git_target_branch`"));
    }

    /** Whether a 422 body names one of the origin fields as unknown. */
    static boolean namesOriginField(String body) {
        if (body == null) {
            return false;
        }
        for (String field : new String[] {"build_url", "change_url", "tickets", "note"}) {
            if (body.contains("unknown field `" + field + "`")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Declares that this Producer no longer provides an API family. The call is
     * an ordinary provide for that family carrying {@code retired: true} and no
     * document — the endpoint already names the family.
     *
     * <p>Retiring is a role: the caller needs {@code releaser} (which a build
     * pipeline already holds in order to publish GA) or a maintainer grant on
     * this Producer, or the server answers {@code 403}.
     *
     * @param baseUrl      the base URL of the Sanshain service
     * @param token        the authentication token (optional)
     * @param producerName the name of the Producer retiring the family
     * @param compression  true if GZIP compression should be used
     * @param dryRun       true to check permission without retiring anything
     * @param apiType      the type of API (openapi, asyncapi, proto)
     * @return what the retire shed, or null if the 202 body could not be parsed
     * @throws MojoExecutionException if the request fails or is rejected
     */
    public RetiredProtocol postRetire(String baseUrl, String token, String producerName, boolean compression,
                            boolean dryRun, String apiType) throws MojoExecutionException {
        String path = providePath(apiType);
        RetirePayload payload = new RetirePayload(producerName, dryRun);

        String json;
        try {
            json = objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new MojoExecutionException("Failed to build JSON for " + path, e);
        }
        String body = postRetireInternal(baseUrl, path, token, json, compression);
        if (body.isBlank()) {
            return null;
        }
        // The 202 already says the family is retired; a body that does not
        // parse only costs the summary.
        try {
            return objectMapper.readValue(body, RetiredProtocol.class);
        } catch (IOException e) {
            log.debug("Could not parse retire response body: " + e.getMessage());
            return null;
        }
    }

    /**
     * Pushes this system's Backstage {@code catalog-info.yaml} so the graph can show the
     * peripheral resources it depends on. Needs Sanshain Service 2.4.0 or later.
     *
     * <p>{@code trunk: true} is sent only for a trunk build; otherwise the field is omitted. The
     * build's Sanshain tag is sent as {@code tag} (Sanshain Service 2.20.0 keeps the push in that
     * sanshain-branch); an older service refuses the field with a 422, and the push is sent again
     * without it, with a warning.
     *
     * @param baseUrl     the base URL of the Sanshain service
     * @param token       the authentication token (optional)
     * @param systemName  the system the file describes (the serviceName)
     * @param content     the catalog-info.yaml content
     * @param compression true if GZIP compression should be used
     * @param trunk       true if this build speaks for the trunk stream
     * @param annotations the build's annotations; a catalog push sends the system ones
     * @return the recorded periphery; {@link CatalogResponse#isRecorded()} is false if Sanshain could
     *         not read the file and recorded nothing (its reason arrives as a warning)
     * @throws MojoExecutionException if the request fails or is rejected
     */
    public CatalogResponse putCatalog(String baseUrl, String token, String systemName, String content,
                                      boolean compression, boolean trunk, SanshainAnnotations annotations)
            throws MojoExecutionException {
        return putCatalog(baseUrl, token, systemName, content, compression, trunk, null, annotations);
    }

    /**
     * {@link #putCatalog(String, String, String, String, boolean, boolean, SanshainAnnotations)}
     * with the build's Sanshain tag.
     *
     * @param tag the build's Sanshain tag, or null
     */
    public CatalogResponse putCatalog(String baseUrl, String token, String systemName, String content,
                                      boolean compression, boolean trunk, String tag,
                                      SanshainAnnotations annotations)
            throws MojoExecutionException {
        List<Map<String, String>> sent = annotationsToSend(annotations == null ? null : annotations.forSystem());
        String sentTag = tag == null || tag.isBlank() ? null : tag;
        // A service may refuse the tag (before 2.20.0) and the annotations (before 2.13.0), one
        // field per answer: each refusal drops its field once.
        for (int attempt = 0; ; attempt++) {
            try {
                return putCatalogOnce(baseUrl, token, systemName, content, compression, trunk, sentTag, sent);
            } catch (CatalogTagNotSupported e) {
                if (attempt > 1) {
                    throw e;
                }
                log.warn(CATALOG_TAG_REFUSED);
                sentTag = null;
            } catch (AnnotationsNotSupported e) {
                if (attempt > 1) {
                    throw e;
                }
                refuseAnnotations();
                sent = null;
            }
        }
    }

    private CatalogResponse putCatalogOnce(String baseUrl, String token, String systemName, String content,
                                           boolean compression, boolean trunk, String tag,
                                           List<Map<String, String>> annotations)
            throws MojoExecutionException {
        java.util.Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("catalog_info_yaml", content);
        if (trunk) {
            payload.put("trunk", true);
        }
        if (tag != null) {
            payload.put("tag", tag);
        }
        if (annotations != null) {
            payload.put("annotations", annotations);
        }
        String json;
        try {
            json = objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new MojoExecutionException("Failed to build JSON for /catalog", e);
        }

        // urlEncode is form encoding; a path segment needs %20 for a space, not '+'.
        String url = baseUrl + "/catalog/" + urlEncode(systemName).replace("+", "%20");
        HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Content-Type", "application/json")
                .timeout(REQUEST_TIMEOUT);
        if (token != null && !token.isEmpty()) {
            requestBuilder.header("Authorization", "Bearer " + token);
        }
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        if (compression) {
            body = gzipCompress(body);
            requestBuilder.header("Content-Encoding", "gzip");
        }
        requestBuilder.PUT(HttpRequest.BodyPublishers.ofByteArray(body));

        log.debug("PUT " + url);
        log.debug("Request body size: " + body.length + " bytes" + (compression ? " (gzip)" : ""));

        try {
            HttpResponse<byte[]> response = httpClient.send(requestBuilder.build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            collectWarnings(response);
            int status = response.statusCode();
            String responseBody = extractResponseBody(response);
            log.debug("Response status: " + status);
            logResponseHeaders(response);
            log.debug("Response body: " + sanitize(responseBody));

            if (status == 200) {
                try {
                    return objectMapper.readValue(responseBody, CatalogResponse.class);
                } catch (IOException e) {
                    throw new MojoExecutionException("Could not read the catalog response: " + sanitize(responseBody), e);
                }
            }
            if (status == 404) {
                String version = serverVersion(baseUrl, token);
                logAngryCat();
                throw new MojoExecutionException("sanshain catalog needs Sanshain Service 2.4.0 or later ("
                        + (version != null ? "server is " + version : "server version unknown") + ")");
            }

            if (status == 422 && annotations != null && namesAnnotationsField(responseBody)) {
                throw new AnnotationsNotSupported(sanitize(responseBody));
            }
            if (status == 422 && tag != null && responseBody.contains("unknown field `tag`")) {
                throw new CatalogTagNotSupported(sanitize(responseBody));
            }

            failOnPre2Server(baseUrl, token);

            if (status == 422) {
                logAngryCat();
                log.error("Catalog failed (422 Unprocessable Entity): " + sanitize(responseBody));
                throw new MojoExecutionException("Request shape rejected (422) — the server rejects unknown "
                        + "or missing fields by name: " + sanitize(responseBody));
            } else {
                logAngryCat();
                log.error("Catalog failed (" + status + "): " + sanitize(responseBody));
                throw new MojoExecutionException("Unexpected response " + status + ": " + sanitize(responseBody));
            }
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to connect to Sanshain service at " + url, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MojoExecutionException("Request interrupted", e);
        }
    }

    private static String providePath(String apiType) {
        if ("asyncapi".equalsIgnoreCase(apiType)) {
            return "/provide/asyncapi";
        }
        if ("proto".equalsIgnoreCase(apiType) || "grpc".equalsIgnoreCase(apiType)) {
            return "/provide/grpc";
        }
        return "/provide";
    }

    private static String contentField(String apiType) {
        if ("asyncapi".equalsIgnoreCase(apiType)) {
            return "asyncapi_yaml";
        }
        if ("proto".equalsIgnoreCase(apiType) || "grpc".equalsIgnoreCase(apiType)) {
            return "proto_content";
        }
        return "openapi_yaml";
    }

    private static String versionHint(String apiType) {
        if ("proto".equalsIgnoreCase(apiType) || "grpc".equalsIgnoreCase(apiType)) {
            return "the // sanshain-version: comment";
        }
        return "info.version";
    }

    /**
     * Sanshain compares provided content byte for byte, so a CRLF checkout of an
     * otherwise identical file hashes differently from an LF one and provokes a
     * spurious version conflict. Normalising here means a Windows and a Linux
     * runner publishing the same commit agree.
     *
     * @param content the specification as read from disk
     * @return the same content with LF line endings
     */
    static String normalizeLineEndings(String content) {
        if (content == null || content.indexOf('\r') < 0) {
            return content;
        }
        return content.replace("\r\n", "\n").replace("\r", "\n");
    }

    static final class ProvidePayload {
        public final String producername;
        public final String stability;
        @JsonProperty("dry_run")
        public final boolean dryRun;
        @com.fasterxml.jackson.annotation.JsonIgnore
        public final String content;
        @com.fasterxml.jackson.annotation.JsonIgnore
        public final String contentField;
        @com.fasterxml.jackson.annotation.JsonIgnore
        public final SanshainStream stream;
        @com.fasterxml.jackson.annotation.JsonIgnore
        public final SanshainOrigin origin;
        @com.fasterxml.jackson.annotation.JsonIgnore
        public final List<Map<String, String>> annotations;

        public ProvidePayload(String producername, String content, String stability, boolean dryRun,
                              String contentField, SanshainStream stream, SanshainOrigin origin,
                              List<Map<String, String>> annotations) {
            this.producername = producername;
            this.content = content;
            this.stability = stability;
            this.dryRun = dryRun;
            this.contentField = contentField;
            this.stream = stream == null ? SanshainStream.none() : stream;
            this.origin = origin == null ? SanshainOrigin.none() : origin;
            this.annotations = annotations;
        }

        @com.fasterxml.jackson.annotation.JsonAnyGetter
        public java.util.Map<String, Object> any() {
            java.util.Map<String, Object> any = new java.util.HashMap<>();
            any.put(contentField, content);
            // Omitted entirely when undeclared: the server defaults `trunk` to
            // false and treats an absent `tag` as "no branch", and sending
            // explicit nulls would be a 422 on a payload that denies unknown
            // shapes.
            if (stream.isTrunk()) {
                any.put("trunk", true);
            } else if (stream.getTag() != null) {
                any.put("tag", stream.getTag());
            }
            origin.addTo(any);
            if (annotations != null) {
                any.put("annotations", annotations);
            }
            return any;
        }
    }

    /**
     * A retire carries no document and no stability — the server refuses a
     * request that says both {@code retired} and anything a publish needs, so
     * this payload has no field to hold them.
     */
    static final class RetirePayload {
        public final String producername;
        public final boolean retired = true;
        @JsonProperty("dry_run")
        public final boolean dryRun;

        public RetirePayload(String producername, boolean dryRun) {
            this.producername = producername;
            this.dryRun = dryRun;
        }
    }

    private ProvideResponse postProvideInternal(String baseUrl, String path, String token, String json,
                            boolean compression, String versionHint, String specFile, boolean originSent,
                            boolean gitBranchSent, boolean annotationsSent)
            throws MojoExecutionException {
        String url = baseUrl + path;
        HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Content-Type", "application/json")
                .timeout(REQUEST_TIMEOUT);

        if (token != null && !token.isEmpty()) {
            requestBuilder.header("Authorization", "Bearer " + token);
        }

        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        if (compression) {
            body = gzipCompress(body);
            requestBuilder.header("Content-Encoding", "gzip");
        }

        requestBuilder.POST(HttpRequest.BodyPublishers.ofByteArray(body));

        log.debug("POST " + url);
        log.debug("Request body size: " + body.length + " bytes" + (compression ? " (gzip)" : ""));
        log.debug("Request body (uncompressed): " + json);

        try {
            HttpResponse<byte[]> response = httpClient.send(requestBuilder.build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            collectWarnings(response);
            int status = response.statusCode();
            String responseBody = extractResponseBody(response);
            log.debug("Response status: " + status);
            logResponseHeaders(response);
            log.debug("Response body: " + sanitize(responseBody));
            if (status == 202) {
                try {
                    ProvideResponse provideResponse = objectMapper.readValue(responseBody, ProvideResponse.class);
                    log.info(provideResponse.toSummary());
                    return provideResponse;
                } catch (JsonProcessingException | RuntimeException e) {
                    log.debug("Could not parse provide response body: " + e.getMessage());
                    log.info("Specification accepted by Sanshain service.");
                    return null;
                }
            }

            failOnPre2Server(baseUrl, token);

            if (status == 409) {
                ErrorBody error = parseErrorBody(objectMapper, log, responseBody);
                logAngryCat();
                log.error("Provide rejected by the version rules (409): " + sanitize(error.message(responseBody)));
                String message = "Provide rejected (409): " + sanitize(error.message(responseBody));
                if (error.proposedVersion != null) {
                    String remedy = "Publish as " + error.proposedVersion + " — update " + versionHint
                            + " in " + specFile + " and re-run.";
                    log.error(remedy);
                    message += " " + remedy;
                }
                throw new ProvideRejected(message, error.rule);
            } else if (status == 400) {
                logAngryCat();
                log.error("Provide failed (400 Bad Request): " + sanitize(responseBody));
                throw new MojoExecutionException("Invalid specification (400) — most commonly a missing or "
                        + "non-semver version (" + versionHint + "): " + sanitize(responseBody));
            } else if (status == 422 && annotationsSent && namesAnnotationsField(responseBody)) {
                throw new AnnotationsNotSupported(sanitize(responseBody));
            } else if (status == 422 && gitBranchSent && namesGitBranchField(responseBody)) {
                throw new GitBranchNotSupported(sanitize(responseBody));
            } else if (status == 422 && originSent && namesOriginField(responseBody)) {
                throw new OriginNotSupported(sanitize(responseBody));
            } else if (status == 422) {
                logAngryCat();
                log.error("Provide failed (422 Unprocessable Entity): " + sanitize(responseBody));
                throw new MojoExecutionException("Request shape rejected (422) — the server rejects unknown "
                        + "or missing fields by name: " + sanitize(responseBody));
            } else if (status == 403) {
                logAngryCat();
                log.error("Provide refused (403 Forbidden): " + sanitize(responseBody));
                throw new MojoExecutionException(gaForbiddenMessage(responseBody));
            } else {
                logAngryCat();
                log.error("Provide failed (" + status + "): " + sanitize(responseBody));
                throw new MojoExecutionException("Unexpected response " + status + ": " + sanitize(responseBody));
            }
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to connect to Sanshain service at " + url, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MojoExecutionException("Request interrupted", e);
        }
    }

    /**
     * Downloads an endpoint snippet at an exact pinned version, with ETag support.
     *
     * @param baseUrl      the base URL of the Sanshain service
     * @param token        the authentication token (optional)
     * @param consumerName the name of the requiring Consumer
     * @param producerName the name of the Producer to require from
     * @param version      the exact pinned version ({@code MAJOR.MINOR.PATCH})
     * @param path         the API path / channel / fully qualified gRPC service
     * @param method       the HTTP verb / PUB / SUB / RPC name
     * @param compression  true if GZIP compression should be used
     * @param dryRun       true to resolve without recording the dependency
     * @param apiType      the type of API (openapi, asyncapi, proto)
     * @param etag         the ETag from a previous response (optional, for If-None-Match)
     * @param stream       the graph this pin belongs to (trunk, a sanshain-branch, or neither)
     * @param format       the requested format ({@code openapi} for an AsyncAPI require), or null
     * @param annotations  the build's annotations; a require sends the system ones as a query parameter
     * @param requiresHash the hash of the {@code requires} section, or null to send none
     * @return the require result with content, ETag, and served stability
     * @throws MojoExecutionException if the request fails or the version/endpoint is unknown
     */
    public RequireResult getRequireWithEtag(String baseUrl, String token, String consumerName, String producerName,
                             String version, String path, String method,
                             boolean compression, boolean dryRun, String apiType, String etag,
                             SanshainStream stream, String format, SanshainAnnotations annotations,
                             String requiresHash)
            throws MojoExecutionException {
        // An older service refuses one unknown parameter per answer; each refusal drops it and
        // repeats the require.
        List<Map<String, String>> sent = annotationsToSend(annotations == null ? null : annotations.forSystem());
        String sentHash = requiresHashToSend(requiresHash);
        while (true) {
            try {
                return getRequireOnce(baseUrl, token, consumerName, producerName, version, path, method,
                        compression, dryRun, apiType, etag, stream, format, sent, sentHash);
            } catch (AnnotationsNotSupported e) {
                refuseAnnotations();
                sent = null;
            } catch (RequiresHashNotSupported e) {
                refuseRequiresHash();
                sentHash = null;
            }
        }
    }

    private RequireResult getRequireOnce(String baseUrl, String token, String consumerName, String producerName,
                             String version, String path, String method,
                             boolean compression, boolean dryRun, String apiType, String etag,
                             SanshainStream stream, String format, List<Map<String, String>> annotations,
                             String requiresHash)
            throws MojoExecutionException {
        String annotationsQuery = "";
        if (annotations != null) {
            try {
                annotationsQuery = "&annotations=" + urlEncode(objectMapper.writeValueAsString(annotations));
            } catch (JsonProcessingException e) {
                throw new MojoExecutionException("Failed to build JSON for the annotations", e);
            }
        }
        String endpoint = "/require";
        if ("asyncapi".equalsIgnoreCase(apiType)) {
            endpoint = "/require/asyncapi";
        } else if ("proto".equalsIgnoreCase(apiType) || "grpc".equalsIgnoreCase(apiType)) {
            endpoint = "/require/grpc";
        }

        String url = baseUrl + endpoint + "?" +
                "consumername=" + urlEncode(consumerName) +
                "&producername=" + urlEncode(producerName) +
                "&version=" + urlEncode(version) +
                "&path=" + urlEncode(path) +
                "&method=" + urlEncode(method) +
                "&dry_run=" + dryRun
                + (stream == null ? "" : stream.toQueryParams())
                + formatQuery(format, "&")
                + (requiresHash == null ? "" : "&requires_hash=" + urlEncode(requiresHash))
                + annotationsQuery;

        HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .GET()
                .timeout(REQUEST_TIMEOUT);

        if (token != null && !token.isEmpty()) {
            requestBuilder.header("Authorization", "Bearer " + token);
        }
        if (compression) {
            requestBuilder.header("Accept-Encoding", "gzip");
        }
        if (etag != null && !etag.isEmpty()) {
            requestBuilder.header("If-None-Match", etag);
        }

        log.debug("GET " + url);

        try {
            HttpResponse<byte[]> response = httpClient.send(requestBuilder.build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            collectWarnings(response);
            int status = response.statusCode();
            String contentEncoding = response.headers().firstValue("Content-Encoding").orElse("");
            log.debug("Response status: " + status + ", Content-Encoding: " + contentEncoding);
            logResponseHeaders(response);
            log.debug("Response body size: " + response.body().length + " bytes");
            noteUpgrade(response, producerName, version);
            if (status == 304) {
                return RequireResult.notModified();
            } else if (status == 200) {
                String responseEtag = response.headers().firstValue("ETag").orElse(null);
                String stability = response.headers().firstValue("X-Sanshain-Stability").orElse(null);
                String content = extractResponseBody(response);
                checkFormat(format, content, baseUrl, token);
                return RequireResult.ok(content, responseEtag, stability);
            }

            String errorBody = sanitize(extractResponseBody(response));
            // Before the format check: the refusal lists `format` among the fields it expects.
            if (status == 400 && annotations != null && namesAnnotationsField(errorBody)) {
                throw new AnnotationsNotSupported(errorBody);
            }
            if (status == 400 && requiresHash != null && namesRequiresHashField(errorBody)) {
                throw new RequiresHashNotSupported(errorBody);
            }
            failOnFormatUnsupported(format, status, errorBody, baseUrl, token);
            failOnPre2Server(baseUrl, token);

            if (status == 404) {
                logAngryCat();
                log.error("Require failed (404 Unknown): " + errorBody);
                throw new MojoExecutionException(
                        "Unknown producer or version: " + producerName + "@" + version +
                        " (" + method + " " + path + ") — fix the 'version' pin in sanshain.yaml" +
                        " (list available: GET /producers/" + producerName + "/versions): " + errorBody);
            } else if (status == 410) {
                logAngryCat();
                log.error("Require failed (410 Absent): " + errorBody);
                throw new MojoExecutionException(
                        "Endpoint absent: " + producerName + "@" + version + " exists but deliberately does not " +
                        "include " + method + " " + path + ": " + errorBody);
            } else {
                logAngryCat();
                log.error("Require failed (" + status + "): " + errorBody);
                throw new MojoExecutionException("Unexpected response " + status + " from " + endpoint + ": " + errorBody);
            }
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to connect to Sanshain service at " + baseUrl, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MojoExecutionException("Request interrupted", e);
        }
    }

    /**
     * Requests a merged specification for multiple endpoints of one Producer at one pinned
     * version, with ETag support. Uses the /require-bundle endpoint which returns a single
     * document with deduplicated schemas.
     *
     * @param baseUrl      the base URL of the Sanshain service
     * @param token        the authentication token (optional)
     * @param consumerName the name of the requiring Consumer
     * @param producerName the name of the Producer to require from
     * @param version      the exact pinned version ({@code MAJOR.MINOR.PATCH})
     * @param endpoints    the list of endpoints to request
     * @param compression  true if GZIP compression should be used
     * @param dryRun       true to resolve without recording the dependency
     * @param apiType      the type of API (openapi, asyncapi, proto)
     * @param etag         the ETag from a previous response (optional, for If-None-Match)
     * @param stream       the graph these pins belong to (trunk, a sanshain-branch, or neither)
     * @param format       the requested format ({@code openapi} for an AsyncAPI require), or null
     * @param annotations  the build's annotations; a bundle sends the system ones in its body
     * @param requiresHash the hash of the {@code requires} section, or null to send none
     * @return the require result with content, ETag, and served stability
     * @throws MojoExecutionException if the request fails or the version/endpoints are unknown
     */
    public RequireResult postRequireBundleWithEtag(String baseUrl, String token, String consumerName, String producerName,
                                    String version, List<SanshainConfig.EndpointConfig> endpoints,
                                    boolean compression, boolean dryRun, String apiType, String etag,
                                    SanshainStream stream, String format, SanshainAnnotations annotations,
                                    String requiresHash)
            throws MojoExecutionException {
        List<Map<String, String>> sent = annotationsToSend(annotations == null ? null : annotations.forSystem());
        String sentHash = requiresHashToSend(requiresHash);
        while (true) {
            try {
                return postRequireBundleOnce(baseUrl, token, consumerName, producerName, version, endpoints,
                        compression, dryRun, apiType, etag, stream, format, sent, sentHash);
            } catch (AnnotationsNotSupported e) {
                refuseAnnotations();
                sent = null;
            } catch (RequiresHashNotSupported e) {
                refuseRequiresHash();
                sentHash = null;
            }
        }
    }

    private RequireResult postRequireBundleOnce(String baseUrl, String token, String consumerName, String producerName,
                                    String version, List<SanshainConfig.EndpointConfig> endpoints,
                                    boolean compression, boolean dryRun, String apiType, String etag,
                                    SanshainStream stream, String format, List<Map<String, String>> annotations,
                                    String requiresHash)
            throws MojoExecutionException {
        // The bundle endpoint reads the stream from the body — its handler has no
        // query extractor, so query parameters would be silently dropped and a
        // trunk build would record no trunk pins.
        String json = buildRequireBundleJson(consumerName, producerName, version, endpoints, dryRun, apiType, stream,
                annotations, requiresHash);
        String bundleUrl = baseUrl + "/require-bundle" + formatQuery(format, "?");

        HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                .uri(URI.create(bundleUrl))
                .header("Content-Type", "application/json")
                .timeout(REQUEST_TIMEOUT);

        if (token != null && !token.isEmpty()) {
            requestBuilder.header("Authorization", "Bearer " + token);
        }
        if (etag != null && !etag.isEmpty()) {
            requestBuilder.header("If-None-Match", etag);
        }

        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        if (compression) {
            body = gzipCompress(body);
            requestBuilder.header("Content-Encoding", "gzip");
            requestBuilder.header("Accept-Encoding", "gzip");
        }

        requestBuilder.POST(HttpRequest.BodyPublishers.ofByteArray(body));

        log.debug("POST " + bundleUrl);
        log.debug("Request body size: " + body.length + " bytes" + (compression ? " (gzip)" : ""));
        log.debug("Request body (uncompressed): " + json);

        try {
            HttpResponse<byte[]> response = httpClient.send(requestBuilder.build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            collectWarnings(response);
            int status = response.statusCode();
            String contentEncoding = response.headers().firstValue("Content-Encoding").orElse("");
            log.debug("Response status: " + status + ", Content-Encoding: " + contentEncoding);
            logResponseHeaders(response);
            log.debug("Response body size: " + response.body().length + " bytes");
            noteUpgrade(response, producerName, version);
            if (status == 304) {
                return RequireResult.notModified();
            } else if (status == 200) {
                String responseEtag = response.headers().firstValue("ETag").orElse(null);
                String stability = response.headers().firstValue("X-Sanshain-Stability").orElse(null);
                String content = extractResponseBody(response);
                checkFormat(format, content, baseUrl, token);
                return RequireResult.ok(content, responseEtag, stability);
            }

            String errorBody = sanitize(extractResponseBody(response));
            if (status == 422 && annotations != null && namesAnnotationsField(errorBody)) {
                throw new AnnotationsNotSupported(errorBody);
            }
            if (status == 422 && requiresHash != null && namesRequiresHashField(errorBody)) {
                throw new RequiresHashNotSupported(errorBody);
            }
            failOnFormatUnsupported(format, status, errorBody, baseUrl, token);
            failOnPre2Server(baseUrl, token);

            if (status == 400) {
                logAngryCat();
                log.error("Require-bundle failed (400 Bad Request): " + errorBody);
                throw new MojoExecutionException("Bad request to /require-bundle: " + errorBody);
            } else if (status == 404) {
                logAngryCat();
                log.error("Require-bundle failed (404 Unknown): " + errorBody);
                throw new MojoExecutionException(
                        "Unknown producer or version: " + producerName + "@" + version +
                        " — fix the 'version' pin in sanshain.yaml" +
                        " (list available: GET /producers/" + producerName + "/versions): " + errorBody);
            } else if (status == 410) {
                logAngryCat();
                log.error("Require-bundle failed (410 Absent): " + errorBody);
                throw new MojoExecutionException(
                        "Endpoints absent: " + producerName + "@" + version + " exists but deliberately does not " +
                        "include one or more requested endpoints: " + errorBody);
            } else {
                logAngryCat();
                log.error("Require-bundle failed (" + status + "): " + errorBody);
                throw new MojoExecutionException("Unexpected response " + status + " from /require-bundle: " + errorBody);
            }
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to connect to Sanshain service at " + baseUrl, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MojoExecutionException("Request interrupted", e);
        }
    }

    private static String formatQuery(String format, String separator) {
        return format == null ? "" : separator + "format=" + urlEncode(format);
    }

    /**
     * With {@code format: openapi} the answer must be an OpenAPI document. An older service
     * ignores the parameter and answers the native AsyncAPI; that is named as the version
     * problem it is, using the lazy {@code GET /version} probe.
     */
    private void checkFormat(String format, String content, String baseUrl, String token) throws MojoExecutionException {
        if (!"openapi".equals(format) || isOpenApiDocument(content)) {
            return;
        }
        throw needsService240(serverVersion(baseUrl, token));
    }

    /**
     * A service older than 2.4.0 rejects the {@code format} query parameter with a 400 naming it.
     * Such a 400 is reported as the version problem it is; a 2.4.0+ service's own 400 (for example
     * a payload it cannot convert) passes through to the normal error mapping.
     */
    private void failOnFormatUnsupported(String format, int status, String errorBody, String baseUrl, String token)
            throws MojoExecutionException {
        if (!"openapi".equals(format) || status != 400
                || !errorBody.toLowerCase(java.util.Locale.ROOT).contains("format")) {
            return;
        }
        String version = serverVersion(baseUrl, token);
        if (version == null || isOlderThan240(version)) {
            logAngryCat();
            throw needsService240(version);
        }
    }

    static boolean isOlderThan240(String version) {
        try {
            String[] parts = version.trim().replaceFirst("^v", "").split("\\.", -1);
            int major = Integer.parseInt(parts[0]);
            int minor = parts.length > 1 && !parts[1].isEmpty() ? Integer.parseInt(parts[1].replaceAll("[^0-9].*$", "")) : 0;
            return major < 2 || (major == 2 && minor < 4);
        } catch (NumberFormatException e) {
            return true;
        }
    }

    private static MojoExecutionException needsService240(String version) {
        return new MojoExecutionException("format: openapi needs Sanshain Service 2.4.0 or later ("
                + (version != null ? "server is " + version : "server version unknown") + ")");
    }

    static boolean isOpenApiDocument(String content) {
        try {
            com.fasterxml.jackson.databind.JsonNode root = new ObjectMapper(
                    new com.fasterxml.jackson.dataformat.yaml.YAMLFactory()).readTree(content);
            return root != null && root.isObject() && root.has("openapi");
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Lazy wrong-server diagnosis: on the first failure, one {@code GET /version} checks whether
     * the instance is pre-2.0. If it is, the confusing wire error is replaced with a clear
     * upgrade message. Never called before a failure (no preflight); the result — including a
     * negative one — is memoized so this costs at most one request per client instance.
     *
     * @param baseUrl the base URL of the Sanshain service
     * @param token   the authentication token (optional)
     * @throws MojoExecutionException if the instance reports a version below 2.0.0
     */
    private void failOnPre2Server(String baseUrl, String token) throws MojoExecutionException {
        String oldVersion = pre2Version(serverVersion(baseUrl, token));
        if (oldVersion != null) {
            throw new MojoExecutionException("Sanshain server at " + baseUrl + " is " + oldVersion
                    + "; this client requires Sanshain 2.x — upgrade the server.");
        }
    }

    static String pre2Version(String version) {
        if (version == null) {
            return null;
        }
        try {
            int major = Integer.parseInt(version.split("\\.", 2)[0].trim());
            return major < 2 ? version : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * The version the server reports on {@code GET /version}. Asked lazily, only after a failure,
     * and memoized — including a negative result — so this costs at most one request per client.
     *
     * @return the server's version, or null if it could not be determined
     */
    private String serverVersion(String baseUrl, String token) {
        if (serverVersionChecked) {
            return serverVersion;
        }
        serverVersionChecked = true;

        HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/version"))
                .GET()
                .timeout(Duration.ofSeconds(10));
        if (token != null && !token.isEmpty()) {
            requestBuilder.header("Authorization", "Bearer " + token);
        }

        try {
            HttpResponse<byte[]> response = httpClient.send(requestBuilder.build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                return null;
            }
            VersionBody versionBody = objectMapper.readValue(extractResponseBody(response), VersionBody.class);
            serverVersion = versionBody.version;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.debug("Could not determine server version: " + e.getMessage());
        }
        return serverVersion;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    static class VersionBody {
        @JsonProperty("version")
        public String version;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    static class ErrorBody {
        @JsonProperty("error")
        public String error;
        @JsonProperty("proposed_version")
        public String proposedVersion;
        /** The version rule behind a 409 (Sanshain Service 2.22.0); absent on older services. */
        @JsonProperty("rule")
        public String rule;

        String message(String rawBody) {
            return error != null ? error : rawBody;
        }
    }

    /**
     * Reads the body of a failed call. A body that is not the service's JSON, such as a
     * proxy's HTML page, yields an empty {@link ErrorBody}, whose message is the body itself.
     */
    static ErrorBody parseErrorBody(ObjectMapper objectMapper, Log log, String responseBody) {
        try {
            return objectMapper.readValue(responseBody, ErrorBody.class);
        } catch (Exception e) {
            log.debug("Could not parse error body as JSON: " + e.getMessage());
            return new ErrorBody();
        }
    }

    private static byte[] gzipCompress(byte[] data) throws MojoExecutionException {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (GZIPOutputStream gzip = new GZIPOutputStream(bos)) {
                gzip.write(data);
            }
            return bos.toByteArray();
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to gzip compress data", e);
        }
    }

    private static byte[] gzipDecompress(byte[] data) throws MojoExecutionException {
        try {
            ByteArrayInputStream bis = new ByteArrayInputStream(data);
            try (GZIPInputStream gzip = new GZIPInputStream(bis)) {
                return gzip.readAllBytes();
            }
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to gzip decompress data", e);
        }
    }

    private String extractResponseBody(HttpResponse<byte[]> response) throws MojoExecutionException {
        byte[] body = response.body();
        if (body == null || body.length == 0) {
            return "";
        }
        if ("gzip".equalsIgnoreCase(response.headers().firstValue("Content-Encoding").orElse(""))) {
            body = gzipDecompress(body);
        }
        return new String(body, StandardCharsets.UTF_8);
    }

    /**
     * Prints every {@code Sanshain-Warning} header line of a response as a warning, as received
     * and one per line, and keeps them for {@link #takeWarnings()}. A value is never split on
     * commas: each header line is one warning.
     */
    private void collectWarnings(HttpResponse<?> response) {
        for (String warning : warningLines(response.headers())) {
            log.warn(warning);
            warnings.add(warning);
        }
    }

    /** The {@code Sanshain-Warning} header lines of a response, as received and in order. */
    static List<String> warningLines(HttpHeaders headers) {
        return headers.allValues("Sanshain-Warning");
    }

    /**
     * Hands over the warnings Sanshain sent ({@code Sanshain-Warning} headers) since the last
     * call, from any call, successful or not. They have already been printed.
     *
     * @return the warnings, in the order received; a fresh mutable list
     */
    public List<String> takeWarnings() {
        List<String> taken = new ArrayList<>(warnings);
        warnings.clear();
        return taken;
    }

    private void logResponseHeaders(HttpResponse<?> response) {
        response.headers().map().forEach((name, values) ->
            values.forEach(value -> log.debug("Response header: " + name + ": " + value))
        );
    }

    private String sanitize(String text) {
        if (text == null) return "";
        String result = text.length() > 1000 ? text.substring(0, 1000) + "... (truncated)" : text;
        return result.replaceAll("[^\\p{Print}\\p{Space}]", "?");
    }

    private void logAngryCat() {
        log.error("");
        log.error("           .__....._             _.....__,");
        log.error("            .\": ò :':           ;': ó :\".");
        log.error("            `. `-' .'.         .'. `-' .'");
        log.error("              `---'               `---'");
        log.error("");
        log.error("    _...----...      ...   ...      ...----..._");
        log.error(" .-'__..-\"\"'----    `.  `\"`  .'    ----'\"\"-..__`-.");
        log.error("'.-'   _.--\"\"\"'       `-._.-'       '\"\"\"--._   `-.`");
        log.error("'  .-\"'                  :                  `\"-.  `     HISSSSSSSS!");
        log.error("  '   `.              _.'\"'._              .'   `");
        log.error("        `.       ,.-'\"VvVvVvV\"'-.,       .'");
        log.error("          `.         ^   ^   ^         .'");
        log.error("            `-._                   _.-'");
        log.error("                `\"'--...___...--'\"`");
        log.error("");
        log.error("   Sanshain is NOT happy with this!");
        log.error("");
    }

    private String buildRequireBundleJson(String consumerName, String producerName, String version,
                                          List<SanshainConfig.EndpointConfig> endpoints,
                                          boolean dryRun, String apiType,
                                          SanshainStream stream, List<Map<String, String>> annotations,
                                          String requiresHash)
            throws MojoExecutionException {
        RequireBundlePayload payload = new RequireBundlePayload();
        payload.consumername = consumerName;
        payload.producername = producerName;
        payload.version = version;
        payload.dryRun = dryRun;
        payload.apiType = apiType != null ? apiType : "openapi";
        if (stream != null && stream.isTrunk()) {
            payload.trunk = Boolean.TRUE;
        } else if (stream != null && stream.getTag() != null) {
            payload.tag = stream.getTag();
        }
        payload.endpoints = endpoints.stream()
                .map(ep -> {
                    RequireBundleEndpoint e = new RequireBundleEndpoint();
                    e.path = ep.getPath();
                    e.method = ep.getMethod();
                    return e;
                })
                .collect(java.util.stream.Collectors.toList());
        payload.annotations = annotations;
        payload.requiresHash = requiresHash;
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new MojoExecutionException("Failed to build JSON for /require-bundle", e);
        }
    }

    static class RequireBundlePayload {
        public String consumername;
        public String producername;
        public String version;
        public List<RequireBundleEndpoint> endpoints;
        @JsonProperty("dry_run")
        public boolean dryRun;
        @JsonProperty("api_type")
        public String apiType;
        // Boxed so an undeclared stream serialises as absent fields, not false/null.
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        public Boolean trunk;
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        public String tag;
        // Null when the build has none, so older services never see the field.
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        public List<Map<String, String>> annotations;
        // Null when the section has none or the service refused it, so older services never see it.
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        @JsonProperty("requires_hash")
        public String requiresHash;
    }

    static class RequireBundleEndpoint {
        public String path;
        public String method;
    }

    static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    /**
     * Whether a 403 is the service's refusal for a caller without the releaser
     * role. Its body carries no code, only the sentence ("… requires the
     * 'releaser' role …"); every other 403, a read-only token's among them,
     * is shown as the service wrote it.
     */
    private static boolean namesReleaserRole(String responseBody) {
        return responseBody != null && responseBody.contains("requires the 'releaser' role");
    }

    /**
     * Publishing GA is a permission, not merely an authenticated act. The build
     * fails either way; what the message has to supply is the remedy, because
     * the fix is an administrator granting a role and nothing the Producer can
     * change in its own repository. Only the releaser refusal gets that remedy.
     *
     * @param responseBody the server's refusal
     * @return the message to fail the build with
     */
    private String gaForbiddenMessage(String responseBody) {
        if (!namesReleaserRole(responseBody)) {
            return "Refused (403): " + sanitize(responseBody);
        }
        return "Refused (403): " + sanitize(responseBody)
                + " — publishing a GA version requires the 'releaser' role. Grant it to the user or "
                + "token this build authenticates as (administrators and root always hold it), or "
                + "publish as a snapshot by leaving sanshain.ga / SANSHAIN_GA unset and autoGa off "
                + "(or setting SANSHAIN_GA=false).";
    }

    /**
     * Retiring answers a different object from a publish, so it does not reuse
     * the provide response parser; everything else about the exchange — the
     * refusals, the compression, the logging — is the same.
     *
     * @return the raw 202 body, or null if the server sent none
     */
    private String postRetireInternal(String baseUrl, String path, String token, String json,
                            boolean compression) throws MojoExecutionException {
        String url = baseUrl + path;
        HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Content-Type", "application/json")
                .timeout(REQUEST_TIMEOUT);

        if (token != null && !token.isEmpty()) {
            requestBuilder.header("Authorization", "Bearer " + token);
        }

        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        if (compression) {
            body = gzipCompress(body);
            requestBuilder.header("Content-Encoding", "gzip");
        }
        requestBuilder.POST(HttpRequest.BodyPublishers.ofByteArray(body));

        log.debug("POST " + url + " (retire)");
        try {
            HttpResponse<byte[]> response = httpClient.send(requestBuilder.build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            collectWarnings(response);
            int status = response.statusCode();
            String responseBody = extractResponseBody(response);
            log.debug("Response status: " + status);
            log.debug("Response body: " + sanitize(responseBody));

            if (status == 202) {
                return responseBody;
            }
            if (status == 403) {
                logAngryCat();
                log.error("Retire refused (403 Forbidden): " + sanitize(responseBody));
                if (!namesReleaserRole(responseBody)) {
                    throw new MojoExecutionException("Refused (403): " + sanitize(responseBody));
                }
                throw new MojoExecutionException("Refused (403): " + sanitize(responseBody)
                        + " — retiring an API family requires the 'releaser' role or a maintainer grant "
                        + "on this Producer. Grant either to the user or token this build authenticates "
                        + "as; administrators and root always hold both.");
            }
            if (status == 404) {
                logAngryCat();
                log.error("Retire failed (404 Not Found): " + sanitize(responseBody));
                throw new MojoExecutionException("Unknown Producer (404): " + sanitize(responseBody)
                        + " — nothing was ever provided under this name, so there is no family to retire.");
            }
            logAngryCat();
            log.error("Retire failed (" + status + "): " + sanitize(responseBody));
            throw new MojoExecutionException("Unexpected response " + status + ": " + sanitize(responseBody));
        } catch (IOException e) {
            throw new MojoExecutionException("Failed to connect to Sanshain service at " + url, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MojoExecutionException("Request interrupted", e);
        }
    }
}
