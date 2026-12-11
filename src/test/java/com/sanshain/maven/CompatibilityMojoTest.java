package com.sanshain.maven;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.logging.Log;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

/** {@code mvn sanshain:compatibility} (sanmvn-1015). */
public class CompatibilityMojoTest {

    @TempDir
    Path tempDir;

    private WireMockServer wireMock;
    private String baseUrl;
    private Log log;

    @BeforeEach
    public void setUp() {
        wireMock = new WireMockServer(WireMockConfiguration.wireMockConfig().dynamicPort());
        wireMock.start();
        baseUrl = "http://localhost:" + wireMock.port();
        log = Mockito.mock(Log.class);
    }

    @AfterEach
    public void tearDown() {
        wireMock.stop();
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private CompatibilityMojo mojo(String provideSection) throws Exception {
        Path config = tempDir.resolve("sanshain.yaml");
        Files.writeString(config, "sanshainUrl: " + baseUrl + "\nserviceName: my-service\n" + provideSection);
        CompatibilityMojo mojo = new CompatibilityMojo();
        setField(mojo, "baseDir", tempDir.toFile());
        setField(mojo, "configFile", config.toFile());
        setField(mojo, "serverId", "sanshain");
        setField(mojo, "token", "read-only");
        setField(mojo, "ga", false);
        setField(mojo, "trunk", false);
        mojo.setLog(log);
        return mojo;
    }

    private void spec(String name, String content) throws Exception {
        Files.writeString(tempDir.resolve(name), content);
    }

    private void answer(String apiType, String body) {
        wireMock.stubFor(post(urlEqualTo("/compatibility-report"))
                .withRequestBody(matchingJsonPath("$.api_type", equalTo(apiType)))
                .willReturn(aResponse().withStatus(200).withBody(body)));
    }

    @Test
    public void acceptedSpecIsReportedAndTheBuildStaysGreen() throws Exception {
        spec("openapi.yaml", "openapi: 3.0.0\ninfo:\n  version: 1.0.1\n");
        answer("openapi", CompatibilityReportTest.ACCEPTED_REPORT);
        CompatibilityMojo mojo = mojo("provide:\n  openApiFile: openapi.yaml\n");
        setField(mojo, "ga", null);
        setField(mojo, "combine", false);

        mojo.execute();

        wireMock.verify(postRequestedFor(urlEqualTo("/compatibility-report"))
                .withHeader("Authorization", equalTo("Bearer read-only"))
                .withRequestBody(equalToJson("{\"producername\":\"my-service\",\"api_type\":\"openapi\","
                        + "\"content\":\"openapi: 3.0.0\\ninfo:\\n  version: 1.0.1\\n\",\"stability\":\"snapshot\"}")));
        wireMock.verify(0, postRequestedFor(urlMatching("/provide.*")));
        verify(log).info(eq("No baseline: the first version is accepted."));
    }

    @Test
    public void everySpecIsReportedThenARefusalFailsTheBuild() throws Exception {
        spec("openapi.yaml", "openapi: 3.0.0\n");
        spec("events.yaml", "asyncapi: 2.6.0\n");
        spec("old.yaml", "openapi: 3.0.0\n");
        answer("openapi", CompatibilityReportTest.REFUSED_REPORT);
        answer("asyncapi", CompatibilityReportTest.ACCEPTED_REPORT);
        CompatibilityMojo mojo = mojo("provides:\n"
                + "  - file: openapi.yaml\n"
                + "  - file: events.yaml\n    apiType: asyncapi\n"
                + "  - apiType: proto\n    retired: true\n");
        setField(mojo, "ga", true);

        MojoFailureException ex = assertThrows(MojoFailureException.class, mojo::execute);

        assertEquals("Sanshain would refuse openapi.yaml; see the compatibility report above.", ex.getMessage());
        wireMock.verify(2, postRequestedFor(urlEqualTo("/compatibility-report"))
                .withRequestBody(matchingJsonPath("$.stability", equalTo("ga"))));
        verify(log).error(eq("field_removed GET /pets 200 $.name: the response no longer has name"));
        verify(log).error(eq("Compatibility of my-service 1.1.0 (openapi, ga) from openapi.yaml: refused "
                + "(breaking_without_major)"));
        verify(log).info(eq("Compatibility of my-service 1.0.1 (openapi, snapshot) from events.yaml: accepted"));
        verify(log).info(eq("No baseline: the first version is accepted."));
    }

    @Test
    public void singleProvideChecksEveryFileItNames() throws Exception {
        spec("api.yaml", "openapi: 3.0.0\n");
        spec("events.yaml", "asyncapi: 2.6.0\n");
        spec("service.proto", "syntax = \"proto3\";\n");
        spec("other.yaml", "openapi: 3.0.0\n");
        answer("openapi", CompatibilityReportTest.ACCEPTED_REPORT);
        answer("asyncapi", CompatibilityReportTest.ACCEPTED_REPORT);
        answer("proto", CompatibilityReportTest.ACCEPTED_REPORT);

        mojo("provide:\n  file: other.yaml\n  openApiFile: api.yaml\n  asyncApiFile: events.yaml\n"
                + "  protoFile: service.proto\n").execute();

        wireMock.verify(2, postRequestedFor(urlEqualTo("/compatibility-report"))
                .withRequestBody(matchingJsonPath("$.api_type", equalTo("openapi"))));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/compatibility-report"))
                .withRequestBody(matchingJsonPath("$.api_type", equalTo("asyncapi"))));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/compatibility-report"))
                .withRequestBody(matchingJsonPath("$.api_type", equalTo("proto"))));
    }

    @Test
    public void grpcIsSentAsProto() throws Exception {
        spec("service.proto", "syntax = \"proto3\";\n");
        answer("proto", CompatibilityReportTest.ACCEPTED_REPORT);

        mojo("provides:\n  - file: service.proto\n    apiType: grpc\n").execute();

        wireMock.verify(1, postRequestedFor(urlEqualTo("/compatibility-report")));
    }

    @Test
    public void combinedSpecIsSentInlined() throws Exception {
        spec("api.yaml", "openapi: 3.0.0\npaths:\n  /pets:\n    $ref: 'pets.yaml'\n");
        spec("pets.yaml", "get:\n  summary: list\n");
        answer("openapi", CompatibilityReportTest.ACCEPTED_REPORT);

        mojo("combine: true\nprovide:\n  openApiFile: api.yaml\n").execute();

        wireMock.verify(postRequestedFor(urlEqualTo("/compatibility-report"))
                .withRequestBody(matchingJsonPath("$.content", containing("summary: \"list\""))));
    }

    @Test
    public void defaultOpenApiFileIsCheckedWithoutAProvideEntry() throws Exception {
        Files.createDirectories(tempDir.resolve("target"));
        spec("target/openapi.yaml", "openapi: 3.0.0\n");
        answer("openapi", CompatibilityReportTest.ACCEPTED_REPORT);

        mojo("").execute();

        wireMock.verify(1, postRequestedFor(urlEqualTo("/compatibility-report")));
    }

    @Test
    public void serviceWithoutTheReportWarnsAndGoesOn() throws Exception {
        spec("a.yaml", "openapi: 3.0.0\n");
        spec("b.yaml", "openapi: 3.0.0\n");
        wireMock.stubFor(post(urlEqualTo("/compatibility-report")).willReturn(aResponse().withStatus(404)));

        mojo("provides:\n  - file: a.yaml\n  - file: b.yaml\n").execute();

        verify(log).warn("Sanshain " + baseUrl + " has no compatibility report (needs 2.22.0)");
        wireMock.verify(1, postRequestedFor(urlEqualTo("/compatibility-report")));
    }

    @Test
    public void retiredOnlyChecksNothingAndStaysGreen() throws Exception {
        Files.createDirectories(tempDir.resolve("target"));
        spec("target/openapi.yaml", "openapi: 3.0.0\n");

        mojo("provides:\n  - apiType: openapi\n    retired: true\n").execute();

        verify(log).info(contains("every provide of sanshain.yaml is retired"));
        wireMock.verify(0, postRequestedFor(urlEqualTo("/compatibility-report")));
    }

    @Test
    public void bestEffortTurnsARefusalIntoAWarning() throws Exception {
        spec("openapi.yaml", "openapi: 3.0.0\n");
        answer("openapi", CompatibilityReportTest.REFUSED_REPORT);
        CompatibilityMojo mojo = mojo("provides:\n  - file: openapi.yaml\n");
        setField(mojo, "bestEffort", true);

        mojo.execute();

        verify(log).warn("Sanshain would refuse openapi.yaml; see the compatibility report above. (best effort)");
        verify(log).error(eq("field_removed GET /pets 200 $.name: the response no longer has name"));
    }

    @Test
    public void bestEffortFromSanshainYamlGoesOnAfterAFailedSpec() throws Exception {
        spec("b.yaml", "openapi: 3.0.0\n");
        answer("openapi", CompatibilityReportTest.ACCEPTED_REPORT);

        mojo("bestEffort: true\nprovides:\n  - file: gone.yaml\n  - file: b.yaml\n").execute();

        verify(log).warn(contains("Sanshain goal failed (best effort): Specification file does not exist"));
        wireMock.verify(1, postRequestedFor(urlEqualTo("/compatibility-report")));
    }

    @Test
    public void bestEffortSoftensAFailedCall() throws Exception {
        spec("a.yaml", "openapi: 3.0.0\n");
        wireMock.stubFor(post(urlEqualTo("/compatibility-report")).willReturn(aResponse().withStatus(500)));
        CompatibilityMojo mojo = mojo("provides:\n  - file: a.yaml\n");
        setField(mojo, "bestEffort", true);

        mojo.execute();

        verify(log).warn(contains("Sanshain goal failed (best effort): Compatibility report failed (500)"));
    }

    @Test
    public void bestEffortSkipsWithNothingToCheck() throws Exception {
        CompatibilityMojo mojo = mojo("");
        setField(mojo, "bestEffort", true);

        mojo.execute();

        verify(log).warn(contains("Sanshain goal skipped (best effort): No specification files found to check"));
    }

    @Test
    public void nothingToCheckFails() throws Exception {
        MojoExecutionException ex = assertThrows(MojoExecutionException.class, () -> mojo("").execute());

        assertTrue(ex.getMessage().startsWith("No specification files found to check"), ex.getMessage());
    }

    @Test
    public void missingSpecFileFails() throws Exception {
        MojoExecutionException ex = assertThrows(MojoExecutionException.class,
                () -> mojo("provides:\n  - file: gone.yaml\n").execute());

        assertTrue(ex.getMessage().startsWith("Specification file does not exist"), ex.getMessage());
    }

    @Test
    public void unsupportedApiTypeFails() throws Exception {
        spec("x.yaml", "x\n");
        CompatibilityMojo mojo = mojo("provides:\n  - file: x.yaml\n    apiType: graphql\n");

        assertThrows(Exception.class, mojo::execute);
        wireMock.verify(0, postRequestedFor(urlEqualTo("/compatibility-report")));
    }

    @Test
    public void skipChecksNothing() throws Exception {
        CompatibilityMojo mojo = mojo("");
        setField(mojo, "skip", true);

        mojo.execute();

        verify(log).info(contains("Skipping sanshain:compatibility"));
    }
}
