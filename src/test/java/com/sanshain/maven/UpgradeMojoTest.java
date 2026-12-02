package com.sanshain.maven;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.apache.maven.plugin.logging.Log;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

public class UpgradeMojoTest {

    @TempDir
    Path tempDir;

    private WireMockServer wireMock;
    private Log log;

    private static final String YAML = "# the pins of this service\n"
            + "serviceName: shop\n"
            + "requires:\n"
            + "  - serviceName: orders   # the order API\n"
            + "    version: \"1.0.0\"\n"
            + "    endpoints:\n"
            + "      - method: GET\n"
            + "        path: /v1/orders\n"
            + "      - { method: GET, path: \"/v1/orders/{id}\" }\n"
            + "  - serviceName: billing\n"
            + "    version: 2.0.0\n"
            + "    endpoints: [{ method: POST, path: /invoices }]\n";

    @BeforeEach
    void setUp() {
        wireMock = new WireMockServer(WireMockConfiguration.wireMockConfig().dynamicPort());
        wireMock.start();
        log = Mockito.mock(Log.class);
    }

    @AfterEach
    void tearDown() {
        wireMock.stop();
    }

    private UpgradeMojo mojo() throws Exception {
        Files.writeString(tempDir.resolve("sanshain.yaml"), YAML);
        UpgradeMojo mojo = new UpgradeMojo();
        set(mojo, "baseDir", tempDir.toFile());
        set(mojo, "configFile", tempDir.resolve("sanshain.yaml").toFile());
        set(mojo, "sanshainUrl", "http://localhost:" + wireMock.port());
        set(mojo, "serverId", "sanshain");
        mojo.setLog(log);
        return mojo;
    }

    private static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @Test
    public void testMovesVersionsAndReplacedEndpointsKeepingTheRestOfTheFile() throws Exception {
        wireMock.stubFor(post(urlEqualTo("/upgrade-plan")).willReturn(aResponse().withStatus(200).withBody(
                "{\"plan\":[{\"producername\":\"orders\",\"api_type\":\"openapi\",\"version\":\"1.0.0\",\"found\":true,"
                        + "\"upgrade\":\"1.4.0\",\"stability\":\"ga\",\"replaced\":[{\"method\":\"GET\",\"path\":\"/v1/orders/{id}\","
                        + "\"replaced_by\":{\"method\":\"POST\",\"path\":\"/v2/orders/lookup\"}}],\"deprecated\":[]},"
                        + "{\"producername\":\"billing\",\"api_type\":\"openapi\",\"version\":\"2.0.0\",\"found\":true,"
                        + "\"upgrade\":null,\"stability\":null,\"replaced\":[],\"deprecated\":[]}]}")));

        mojo().execute();

        String moved = Files.readString(tempDir.resolve("sanshain.yaml"));
        assertEquals(YAML.replace("version: \"1.0.0\"", "version: \"1.4.0\"")
                .replace("{ method: GET, path: \"/v1/orders/{id}\" }", "{ method: POST, path: \"/v2/orders/lookup\" }"), moved);
        wireMock.verify(postRequestedFor(urlEqualTo("/upgrade-plan"))
                .withRequestBody(matchingJsonPath("$.requires[0].producername", equalTo("orders")))
                .withRequestBody(matchingJsonPath("$.requires[0].endpoints[1].path", equalTo("/v1/orders/{id}")))
                .withRequestBody(matchingJsonPath("$.requires[1].api_type", equalTo("openapi"))));
        Mockito.verify(log).info("( o.o )  !  upgrade available");
        Mockito.verify(log).info("orders 1.0.0 -> 1.4.0");
        Mockito.verify(log).info("  GET /v1/orders/{id} -> POST /v2/orders/lookup");
    }

    @Test
    public void testNothingToMoveLeavesTheFile() throws Exception {
        wireMock.stubFor(post(urlEqualTo("/upgrade-plan")).willReturn(aResponse().withStatus(200).withBody(
                "{\"plan\":[{\"upgrade\":null},{\"upgrade\":null}]}")));
        mojo().execute();
        assertEquals(YAML, Files.readString(tempDir.resolve("sanshain.yaml")));
        Mockito.verify(log).info("Sanshain: every require is on its newest compatible version.");
    }

    @Test
    public void testAnOlderServiceLeavesTheFileWithAWarning() throws Exception {
        wireMock.stubFor(post(urlEqualTo("/upgrade-plan")).willReturn(aResponse().withStatus(404)));
        mojo().execute();
        assertEquals(YAML, Files.readString(tempDir.resolve("sanshain.yaml")));
        Mockito.verify(log).warn(Mockito.contains("has no upgrade plan (needs 2.20.0)"));
    }

    @Test
    public void testTheRewriterKeepsCrLfAndRefusesAMissingRequire() {
        String crlf = "requires:\r\n  - serviceName: a\r\n    version: 1.0.0\r\n";
        assertEquals("requires:\r\n  - serviceName: a\r\n    version: 1.1.0\r\n", SanshainYamlUpgrade.apply(crlf,
                List.of(new SanshainYamlUpgrade.Move(0, "1.1.0", List.of()))));
        assertThrows(IllegalStateException.class, () -> SanshainYamlUpgrade.apply(crlf,
                List.of(new SanshainYamlUpgrade.Move(3, "1.1.0", List.of()))));
    }
}
