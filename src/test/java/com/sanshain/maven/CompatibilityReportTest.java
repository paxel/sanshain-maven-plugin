package com.sanshain.maven;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.logging.Log;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.Mockito;

import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** The compatibility report of Sanshain Service 2.22.0, as a refused provide and the client print it (sanmvn-1015). */
public class CompatibilityReportTest {

    static final String REFUSED_REPORT = "{\"producername\":\"my-service\",\"api_type\":\"openapi\","
            + "\"version\":\"1.1.0\",\"stability\":\"ga\",\"accepted\":false,\"rule\":\"breaking_without_major\","
            + "\"proposed_version\":\"2.0.0\",\"baseline\":{\"version\":\"1.0.0\",\"stability\":\"ga\"},"
            + "\"impact\":\"major\",\"explanation\":\"1.1.0 breaks 1.0.0; a break needs a new major.\","
            + "\"breaks\":[{\"kind\":\"field_removed\",\"location\":\"GET /pets 200 $.name\","
            + "\"message\":\"the response no longer has name\",\"operation\":{\"method\":\"GET\",\"path\":\"/pets\"}}],"
            + "\"proposals\":[{\"method\":\"GET\",\"path\":\"/pets\",\"new_path\":\"/v2/pets\","
            + "\"text\":\"Keep GET /pets and add GET /v2/pets.\",\"yaml\":\"paths:\\n  /v2/pets:\\n    get: {}\"}]}";

    static final String ACCEPTED_REPORT = "{\"producername\":\"my-service\",\"api_type\":\"openapi\","
            + "\"version\":\"1.0.1\",\"stability\":\"snapshot\",\"accepted\":true,\"baseline\":null,"
            + "\"explanation\":\"No baseline: the first version is accepted.\",\"breaks\":[]}";

    private WireMockServer wireMock;
    private String baseUrl;
    private Log log;
    private SanshainHttpClient client;

    @BeforeEach
    public void setUp() {
        wireMock = new WireMockServer(WireMockConfiguration.wireMockConfig().dynamicPort());
        wireMock.start();
        baseUrl = "http://localhost:" + wireMock.port();
        log = Mockito.mock(Log.class);
        client = new SanshainHttpClient(log);
    }

    @AfterEach
    public void tearDown() {
        wireMock.stop();
    }

    private void provide() throws MojoExecutionException {
        client.postProvide(baseUrl, "token123", "my-service", "openapi: 3.0.0\r\ninfo: {}", "ga", false, false,
                "openapi", "openapi.yaml", SanshainStream.none(), SanshainOrigin.none(), SanshainAnnotations.none());
    }

    private void refuseProvide(String rule) {
        wireMock.stubFor(post(urlEqualTo("/provide")).willReturn(aResponse().withStatus(409)
                .withBody("{\"error\":\"1.1.0 breaks 1.0.0\",\"proposed_version\":\"2.0.0\",\"rule\":\"" + rule + "\"}")));
    }

    @Test
    public void linesPrintExplanationBreaksAndProposals() throws Exception {
        CompatibilityReport report = new ObjectMapper().readValue(REFUSED_REPORT, CompatibilityReport.class);

        List<String> lines = report.lines("openapi.yaml");

        assertFalse(report.isAccepted());
        assertEquals("breaking_without_major", report.getRule());
        assertEquals("Compatibility of my-service 1.1.0 (openapi, ga) from openapi.yaml: refused "
                + "(breaking_without_major)", lines.get(0));
        assertEquals("Compared with 1.0.0 (ga), impact major", lines.get(1));
        int explanation = lines.indexOf("1.1.0 breaks 1.0.0; a break needs a new major.");
        int breakLine = lines.indexOf("field_removed GET /pets 200 $.name: the response no longer has name");
        int proposal = lines.indexOf("Keep GET /pets and add GET /v2/pets.");
        assertTrue(explanation > 0 && breakLine > explanation && proposal > breakLine, lines.toString());
        assertEquals(List.of("paths:", "  /v2/pets:", "    get: {}"), lines.subList(proposal + 1, proposal + 4));
        assertTrue(lines.contains("Proposed version: 2.0.0"), lines.toString());
    }

    @Test
    public void linesOfAnAcceptedFirstVersion() throws Exception {
        CompatibilityReport report = new ObjectMapper().readValue(ACCEPTED_REPORT, CompatibilityReport.class);

        assertTrue(report.isAccepted());
        assertNull(report.getRule());
        assertTrue(report.getBreaks().isEmpty());
        assertTrue(report.getProposals().isEmpty());
        assertEquals(List.of("Compatibility of my-service 1.0.1 (openapi, snapshot) from api.yaml: accepted",
                "No baseline: the first version is accepted."), report.lines("api.yaml"));
    }

    @Test
    public void comparisonLeavesOutAnAbsentImpact() throws Exception {
        CompatibilityReport report = new ObjectMapper().readValue("{\"producername\":\"p\",\"api_type\":\"proto\","
                + "\"version\":\"1.0.1\",\"stability\":\"snapshot\",\"accepted\":true,"
                + "\"baseline\":{\"version\":\"1.0.0\",\"stability\":\"ga\"}}", CompatibilityReport.class);

        assertEquals(List.of("Compatibility of p 1.0.1 (proto, snapshot) from a.proto: accepted",
                "Compared with 1.0.0 (ga)"), report.lines("a.proto"));
    }

    @Test
    public void linesReplaceTerminalControlCharacters() throws Exception {
        CompatibilityReport report = new ObjectMapper().readValue("{\"accepted\":false,"
                + "\"breaks\":[{\"kind\":\"k\\u001b[2J\",\"message\":\"m\"}]}", CompatibilityReport.class);

        List<String> lines = report.lines(null);

        assertEquals("Compatibility of ? ? (?, ?) from ?: refused", lines.get(0));
        assertEquals("k?[2J ?: m", lines.get(1));
    }

    @Test
    public void linesKeepTextBeyondAscii() throws Exception {
        CompatibilityReport report = new ObjectMapper().readValue("{\"accepted\":false,"
                + "\"explanation\":\"Größe — entfernt\",\"breaks\":[null],"
                + "\"proposals\":[null,{\"text\":\"Prüfen\",\"yaml\":\"description: \\\"Café\\\"\\tx\"}]}",
                CompatibilityReport.class);

        assertEquals(List.of("Compatibility of ? ? (?, ?) from x.yaml: refused", "Größe — entfernt", "Prüfen",
                "description: \"Café\"\tx"), report.lines("x.yaml"));
    }

    @Test
    public void malformedReportAfterARefusalIsAWarning() {
        refuseProvide("breaking_without_major");
        wireMock.stubFor(post(urlEqualTo("/compatibility-report")).willReturn(aResponse().withStatus(200)
                .withBody("{\"accepted\":false,\"breaks\":{\"kind\":1}}")));

        MojoExecutionException ex = assertThrows(MojoExecutionException.class, this::provide);

        assertTrue(ex.getMessage().startsWith("Provide rejected (409)"), ex.getMessage());
        verify(log).warn(contains("No compatibility report: "));
    }

    @Test
    public void refusedBreakingProvidePrintsTheReportAndStillFails() {
        refuseProvide("breaking_without_major");
        wireMock.stubFor(post(urlEqualTo("/compatibility-report")).willReturn(aResponse().withStatus(200)
                .withBody(REFUSED_REPORT)));

        MojoExecutionException ex = assertThrows(MojoExecutionException.class, this::provide);

        assertTrue(ex.getMessage().startsWith("Provide rejected (409): 1.1.0 breaks 1.0.0"), ex.getMessage());
        assertTrue(ex.getMessage().contains("Publish as 2.0.0"), ex.getMessage());
        wireMock.verify(postRequestedFor(urlEqualTo("/compatibility-report"))
                .withHeader("Authorization", equalTo("Bearer token123"))
                .withRequestBody(equalToJson("{\"producername\":\"my-service\",\"api_type\":\"openapi\","
                        + "\"content\":\"openapi: 3.0.0\\ninfo: {}\",\"stability\":\"ga\"}")));
        InOrder order = Mockito.inOrder(log);
        order.verify(log).error(contains("Provide rejected by the version rules (409)"));
        order.verify(log).error(eq("Compatibility of my-service 1.1.0 (openapi, ga) from openapi.yaml: refused "
                + "(breaking_without_major)"));
        order.verify(log).error(eq("Compared with 1.0.0 (ga), impact major"));
        order.verify(log).error(eq("1.1.0 breaks 1.0.0; a break needs a new major."));
        order.verify(log).error(eq("field_removed GET /pets 200 $.name: the response no longer has name"));
        order.verify(log).error(eq("Keep GET /pets and add GET /v2/pets."));
        order.verify(log).error(eq("  /v2/pets:"));
    }

    @Test
    public void refusedImmutableGaProvidePrintsTheReport() {
        refuseProvide("immutable_ga");
        wireMock.stubFor(post(urlEqualTo("/compatibility-report")).willReturn(aResponse().withStatus(200)
                .withBody(REFUSED_REPORT)));

        assertThrows(MojoExecutionException.class, this::provide);

        wireMock.verify(1, postRequestedFor(urlEqualTo("/compatibility-report")));
    }

    @Test
    public void otherRulesAndOldServicesGetNoReport() {
        for (String body : List.of("{\"error\":\"owned\",\"rule\":\"snapshot_owned\"}",
                "{\"error\":\"snapshot on GA\",\"rule\":\"snapshot_on_ga\"}",
                "{\"error\":\"GA is immutable\",\"proposed_version\":\"1.3.0\"}")) {
            wireMock.stubFor(post(urlEqualTo("/provide")).willReturn(aResponse().withStatus(409).withBody(body)));

            assertThrows(MojoExecutionException.class, this::provide);
        }

        wireMock.verify(0, postRequestedFor(urlEqualTo("/compatibility-report")));
    }

    @Test
    public void serviceWithoutTheReportWarnsAndTheProvideFailsAsBefore() {
        refuseProvide("breaking_without_major");
        wireMock.stubFor(post(urlEqualTo("/compatibility-report")).willReturn(aResponse().withStatus(404)));

        MojoExecutionException ex = assertThrows(MojoExecutionException.class, this::provide);

        assertTrue(ex.getMessage().startsWith("Provide rejected (409)"), ex.getMessage());
        verify(log).warn("Sanshain " + baseUrl + " has no compatibility report (needs 2.22.0)");
    }

    @Test
    public void failedReportIsAWarningNotTheFailure() {
        refuseProvide("breaking_without_major");
        wireMock.stubFor(post(urlEqualTo("/compatibility-report")).willReturn(aResponse().withStatus(500)
                .withBody("boom")));

        MojoExecutionException ex = assertThrows(MojoExecutionException.class, this::provide);

        assertTrue(ex.getMessage().startsWith("Provide rejected (409)"), ex.getMessage());
        verify(log).warn("No compatibility report: Compatibility report failed (500): boom");
        verify(log, never()).warn(contains("has no compatibility report"));
    }

    @Test
    public void reportOfAnUnreadableSpecFails() {
        wireMock.stubFor(post(urlEqualTo("/compatibility-report")).willReturn(aResponse().withStatus(400)
                .withBody("{\"error\":\"not YAML\"}")));

        MojoExecutionException ex = assertThrows(MojoExecutionException.class, () ->
                client.postCompatibilityReport(baseUrl, null, "my-service", "openapi", ":", "snapshot"));

        assertTrue(ex.getMessage().contains("400"), ex.getMessage());
        assertTrue(ex.getMessage().contains("not YAML"), ex.getMessage());
        wireMock.verify(postRequestedFor(urlEqualTo("/compatibility-report")).withoutHeader("Authorization"));
    }

    @Test
    public void reportThatIsNotJsonFails() {
        wireMock.stubFor(post(urlEqualTo("/compatibility-report")).willReturn(aResponse().withStatus(200)
                .withBody("<html>proxy</html>")));

        MojoExecutionException ex = assertThrows(MojoExecutionException.class, () ->
                client.postCompatibilityReport(baseUrl, "t", "my-service", "proto", "x", "ga"));

        assertTrue(ex.getMessage().startsWith("Could not read the compatibility report"), ex.getMessage());
    }

    @Test
    public void reportOfAnUnreachableServiceFails() {
        MojoExecutionException ex = assertThrows(MojoExecutionException.class, () ->
                client.postCompatibilityReport("http://localhost:1", "t", "my-service", "openapi", "x", "ga"));

        assertTrue(ex.getMessage().startsWith("Failed to connect"), ex.getMessage());
    }
}
