package com.sanshain.maven;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.settings.Server;
import org.apache.maven.settings.Settings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

public class RequireMojoTest {

    @TempDir
    Path tempDir;

    private WireMockServer wireMock;
    private String baseUrl;

    @BeforeEach
    public void setUp() {
        wireMock = new WireMockServer(WireMockConfiguration.wireMockConfig().dynamicPort());
        wireMock.start();
        baseUrl = "http://localhost:" + wireMock.port();
    }

    @AfterEach
    public void tearDown() {
        wireMock.stop();
    }

    private RequireMojo createMojo(String yamlContent) throws Exception {
        Path configPath = tempDir.resolve("sanshain.yaml");
        Files.writeString(configPath, yamlContent);

        RequireMojo mojo = new RequireMojo();
        setField(mojo, "baseDir", tempDir.toFile());
        setField(mojo, "configFile", configPath.toFile());
        setField(mojo, "sanshainUrl", baseUrl);
        setField(mojo, "serviceName", "test-client");
        setField(mojo, "token", null);
        setField(mojo, "compression", false);
        setField(mojo, "serverId", "sanshain");
        setField(mojo, "settings", null);
        return mojo;
    }

    private void setField(Object target, String fieldName, Object value) throws Exception {
        Field field = findField(target.getClass(), fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }

    private Field findField(Class<?> clazz, String fieldName) throws NoSuchFieldException {
        try {
            return clazz.getDeclaredField(fieldName);
        } catch (NoSuchFieldException e) {
            if (clazz.getSuperclass() != null) {
                return findField(clazz.getSuperclass(), fieldName);
            }
            throw e;
        }
    }

    @Test
    public void testSingleEndpointUsesGetRequireWithVersion() throws Exception {
        String yaml = "sanshainUrl: " + baseUrl + "\n" +
                "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    version: 1.2.0\n" +
                "    outputDirectory: output\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/v1/users\n";

        wireMock.stubFor(get(urlPathEqualTo("/require"))
                .willReturn(aResponse().withStatus(200).withBody("openapi: 3.0.0")));

        RequireMojo mojo = createMojo(yaml);
        mojo.execute();

        wireMock.verify(getRequestedFor(urlPathEqualTo("/require"))
                .withQueryParam("consumername", equalTo("test-client"))
                .withQueryParam("producername", equalTo("user-service"))
                .withQueryParam("version", equalTo("1.2.0"))
                .withQueryParam("method", equalTo("GET"))
                .withQueryParam("path", equalTo("/api/v1/users")));

        Path outputFile = tempDir.resolve("output/user-service_api_v1_users_GET.yaml");
        assertTrue(Files.exists(outputFile));
        assertEquals("openapi: 3.0.0", Files.readString(outputFile));
    }

    @Test
    public void testAnUpgradeProposalIsLoggedWithTheAlertCatAndNeverFailsAStrictBuild() throws Exception {
        String yaml = "sanshainUrl: " + baseUrl + "\n" +
                "serviceName: test-client\n" +
                "strict: true\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    version: 1.2.0\n" +
                "    outputDirectory: output\n" +
                "    endpoints: [{ method: GET, path: /api/v1/users }]\n";
        wireMock.stubFor(get(urlPathEqualTo("/require"))
                .willReturn(aResponse().withStatus(200).withHeader("X-Sanshain-Upgrade", "1.5.0")
                        .withBody("openapi: 3.0.0")));
        RequireMojo mojo = createMojo(yaml);
        org.apache.maven.plugin.logging.Log upgradeLog = org.mockito.Mockito.mock(org.apache.maven.plugin.logging.Log.class);
        mojo.setLog(upgradeLog);

        mojo.execute();

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(upgradeLog);
        order.verify(upgradeLog).info("( o.o )  !  upgrade available");
        order.verify(upgradeLog).info("Sanshain: user-service 1.2.0 -> 1.5.0 breaks none of your endpoints. "
                + "Run 'mvn sanshain:upgrade' to move sanshain.yaml.");
    }

    @Test
    public void testEveryRequireSendsTheHashOfTheRequiresSection() throws Exception {
        String yaml = "sanshainUrl: " + baseUrl + "\n" +
                "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: orders\n" +
                "    version: 2.5.0\n" +
                "    outputDirectory: output\n" +
                "    endpoints: [{ method: GET, path: /orders }]\n" +
                "  - serviceName: billing\n" +
                "    version: 1.0.0\n" +
                "    outputDirectory: output\n" +
                "    endpoints: [{ method: POST, path: /invoices }]\n";

        wireMock.stubFor(get(urlPathEqualTo("/require"))
                .willReturn(aResponse().withStatus(200).withBody("openapi: 3.0.0")));

        createMojo(yaml).execute();

        wireMock.verify(2, getRequestedFor(urlPathEqualTo("/require")).withQueryParam("requires_hash",
                equalTo("9ec074b7c58fcb5bf4dae1e12d285a617adf3310785b31d33ac4e0820afa35ca")));
    }

    @Test
    public void testRequireSendsNoBranchEraParams() throws Exception {
        String yaml = "sanshainUrl: " + baseUrl + "\n" +
                "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    version: 1.2.0\n" +
                "    outputDirectory: output\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/v1/users\n";

        wireMock.stubFor(get(urlPathEqualTo("/require"))
                .willReturn(aResponse().withStatus(200).withBody("openapi: 3.0.0")));

        RequireMojo mojo = createMojo(yaml);
        mojo.execute();

        wireMock.verify(getRequestedFor(urlPathEqualTo("/require"))
                .withQueryParam("branch", absent())
                .withQueryParam("timeout", absent())
                .withQueryParam("pull_from_branch", absent())
                .withQueryParam("source_protected_branch", absent()));
    }

    @Test
    public void testMultipleEndpointsUsesRequireBundleWithVersion() throws Exception {
        String yaml = "sanshainUrl: " + baseUrl + "\n" +
                "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    version: 2.0.1\n" +
                "    outputDirectory: output\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/v1/users\n" +
                "      - method: GET\n" +
                "        path: /api/v1/users/{id}\n";

        wireMock.stubFor(post(urlEqualTo("/require-bundle"))
                .willReturn(aResponse().withStatus(200).withBody("merged yaml")));

        RequireMojo mojo = createMojo(yaml);
        mojo.execute();

        wireMock.verify(postRequestedFor(urlEqualTo("/require-bundle"))
                .withRequestBody(matchingJsonPath("$.consumername", equalTo("test-client")))
                .withRequestBody(matchingJsonPath("$.producername", equalTo("user-service")))
                .withRequestBody(matchingJsonPath("$.version", equalTo("2.0.1")))
                .withRequestBody(matchingJsonPath("$.endpoints[0].path", equalTo("/api/v1/users")))
                .withRequestBody(matchingJsonPath("$.endpoints[1].path", equalTo("/api/v1/users/{id}"))));

        String body = wireMock.getAllServeEvents().get(0).getRequest().getBodyAsString();
        assertFalse(body.contains("\"branch\""), "branch must not be sent in 2.0: " + body);
        assertFalse(body.contains("\"timeout\""), "timeout must not be sent in 2.0: " + body);

        // No individual /require calls should have been made
        wireMock.verify(0, getRequestedFor(urlPathEqualTo("/require")));

        Path outputFile = tempDir.resolve("output/user-service_bundle.yaml");
        assertTrue(Files.exists(outputFile));
        assertEquals("merged yaml", Files.readString(outputFile));
    }

    @Test
    public void testGrpcRequireIsProtoOnTheWireAndOnDisk() throws Exception {
        String yaml = "sanshainUrl: " + baseUrl + "\n" +
                "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: greeter\n" +
                "    apiType: grpc\n" +
                "    version: 1.0.0\n" +
                "    outputDirectory: single\n" +
                "    endpoints:\n" +
                "      - method: SayHello\n" +
                "        path: helloworld.Greeter\n" +
                "  - serviceName: greeter\n" +
                "    apiType: GRPC\n" +
                "    version: 1.0.0\n" +
                "    outputDirectory: bundle\n" +
                "    endpoints:\n" +
                "      - method: SayHello\n" +
                "        path: helloworld.Greeter\n" +
                "      - method: SayBye\n" +
                "        path: helloworld.Greeter\n";

        wireMock.stubFor(get(urlPathEqualTo("/require/grpc"))
                .willReturn(aResponse().withStatus(200).withBody("syntax = \"proto3\";")));
        wireMock.stubFor(post(urlEqualTo("/require-bundle"))
                .willReturn(aResponse().withStatus(200).withBody("syntax = \"proto3\"; // bundle")));

        createMojo(yaml).execute();

        wireMock.verify(getRequestedFor(urlPathEqualTo("/require/grpc"))
                .withQueryParam("producername", equalTo("greeter"))
                .withQueryParam("method", equalTo("SayHello")));
        wireMock.verify(postRequestedFor(urlEqualTo("/require-bundle"))
                .withRequestBody(matchingJsonPath("$.api_type", equalTo("proto"))));
        assertEquals("syntax = \"proto3\";",
                Files.readString(tempDir.resolve("single/greeter_helloworld.Greeter_SayHello.proto")));
        assertEquals("syntax = \"proto3\"; // bundle",
                Files.readString(tempDir.resolve("bundle/greeter_bundle.proto")));
    }

    // --- Config validation: parse-time named errors, before any network call ---

    @Test
    public void testMissingVersionIsAHardErrorWithMigrationHint() throws Exception {
        String yaml = "sanshainUrl: " + baseUrl + "\n" +
                "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    outputDirectory: output\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/v1/users\n";

        RequireMojo mojo = createMojo(yaml);
        MojoExecutionException ex = assertThrows(MojoExecutionException.class, mojo::execute);

        assertTrue(ex.getMessage().contains("requires[0] (user-service): missing 'version'"), ex.getMessage());
        assertTrue(ex.getMessage().contains("Sanshain 2.0 pins exact versions"), ex.getMessage());
        assertTrue(ex.getMessage().contains("GET /producers/user-service/versions"), ex.getMessage());
        // Validation happens before any network call
        wireMock.verify(0, getRequestedFor(urlPathEqualTo("/require")));
        wireMock.verify(0, postRequestedFor(urlEqualTo("/require-bundle")));
    }

    @Test
    public void testUnknownApiTypeIsAConfigErrorAlsoWithBestEffort() throws Exception {
        String yaml = "sanshainUrl: " + baseUrl + "\n" +
                "serviceName: test-client\n" +
                "bestEffort: true\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    apiType: raml\n" +
                "    version: 1.0.0\n" +
                "    outputDirectory: output\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/v1/users\n";

        RequireMojo mojo = createMojo(yaml);
        MojoExecutionException ex = assertThrows(MojoExecutionException.class, mojo::execute);

        assertTrue(ex.getMessage().contains("requires[0] (user-service): Unsupported apiType: raml"), ex.getMessage());
        wireMock.verify(0, getRequestedFor(urlPathEqualTo("/require")));
        wireMock.verify(0, postRequestedFor(urlEqualTo("/require-bundle")));
    }

    @Test
    public void testBranchEraFieldIsAHardErrorByName() throws Exception {
        String yaml = "sanshainUrl: " + baseUrl + "\n" +
                "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    version: 1.0.0\n" +
                "    branch: feature-x\n" +
                "    outputDirectory: output\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/v1/users\n";

        RequireMojo mojo = createMojo(yaml);
        MojoExecutionException ex = assertThrows(MojoExecutionException.class, mojo::execute);

        assertTrue(ex.getMessage().contains("'branch' is no longer supported"), ex.getMessage());
        assertTrue(ex.getMessage().contains("replace with an exact 'version' pin"), ex.getMessage());
        wireMock.verify(0, getRequestedFor(urlPathEqualTo("/require")));
    }

    @Test
    public void testTimeoutFieldIsAHardErrorByName() throws Exception {
        String yaml = "sanshainUrl: " + baseUrl + "\n" +
                "serviceName: test-client\n" +
                "timeout: 120\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    version: 1.0.0\n" +
                "    outputDirectory: output\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/v1/users\n";

        RequireMojo mojo = createMojo(yaml);
        MojoExecutionException ex = assertThrows(MojoExecutionException.class, mojo::execute);

        assertTrue(ex.getMessage().contains("'timeout' is no longer supported"), ex.getMessage());
        wireMock.verify(0, getRequestedFor(urlPathEqualTo("/require")));
    }

    @Test
    public void testEmptyEndpointsSkipsService() throws Exception {
        String yaml = "sanshainUrl: " + baseUrl + "\n" +
                "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    version: 1.0.0\n" +
                "    endpoints: []\n";

        RequireMojo mojo = createMojo(yaml);
        mojo.execute();

        // No HTTP calls should have been made
        wireMock.verify(0, getRequestedFor(urlPathEqualTo("/require")));
        wireMock.verify(0, postRequestedFor(urlEqualTo("/require-bundle")));
    }

    @Test
    public void testDefaultOutputDirectory() throws Exception {
        String yaml = "sanshainUrl: " + baseUrl + "\n" +
                "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    version: 1.0.0\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/v1/users\n";

        wireMock.stubFor(get(urlPathEqualTo("/require"))
                .willReturn(aResponse().withStatus(200).withBody("yaml content")));

        RequireMojo mojo = createMojo(yaml);
        mojo.execute();

        Path outputFile = tempDir.resolve("target/generated-sources/sanshain/user-service_api_v1_users_GET.yaml");
        assertTrue(Files.exists(outputFile));
    }

    @Test
    public void testSanshainUrlFromConfig() throws Exception {
        String yaml = "sanshainUrl: " + baseUrl + "\n" +
                "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    version: 1.0.0\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/v1/users\n";

        wireMock.stubFor(get(urlPathEqualTo("/require"))
                .willReturn(aResponse().withStatus(200).withBody("yaml")));

        RequireMojo mojo = createMojo(yaml);
        setField(mojo, "sanshainUrl", null);
        mojo.execute();

        wireMock.verify(1, getRequestedFor(urlPathEqualTo("/require")));
    }

    @Test
    public void testSanshainUrlFromSettings() throws Exception {
        String yaml = "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    version: 1.0.0\n" +
                "    outputDirectory: output\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/v1/users\n";

        wireMock.stubFor(get(urlPathEqualTo("/require"))
                .willReturn(aResponse().withStatus(200).withBody("openapi: 3.0.0")));

        RequireMojo mojo = createMojo(yaml);
        setField(mojo, "sanshainUrl", null);

        Settings settings = new Settings();
        Server server = new Server();
        server.setId("sanshain");
        org.codehaus.plexus.util.xml.Xpp3Dom config = new org.codehaus.plexus.util.xml.Xpp3Dom("configuration");
        org.codehaus.plexus.util.xml.Xpp3Dom urlNode = new org.codehaus.plexus.util.xml.Xpp3Dom("sanshainUrl");
        urlNode.setValue(baseUrl);
        config.addChild(urlNode);
        server.setConfiguration(config);
        settings.addServer(server);
        setField(mojo, "settings", settings);

        mojo.execute();

        wireMock.verify(1, getRequestedFor(urlPathEqualTo("/require")));
    }

    @Test
    public void testMultipleServicesProcessed() throws Exception {
        String yaml = "sanshainUrl: " + baseUrl + "\n" +
                "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: service-a\n" +
                "    version: 1.0.0\n" +
                "    outputDirectory: output\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/a\n" +
                "  - serviceName: service-b\n" +
                "    version: 3.1.4\n" +
                "    outputDirectory: output\n" +
                "    endpoints:\n" +
                "      - method: POST\n" +
                "        path: /api/b\n";

        wireMock.stubFor(get(urlPathEqualTo("/require"))
                .willReturn(aResponse().withStatus(200).withBody("yaml")));

        RequireMojo mojo = createMojo(yaml);
        mojo.execute();

        wireMock.verify(2, getRequestedFor(urlPathEqualTo("/require")));
        wireMock.verify(getRequestedFor(urlPathEqualTo("/require"))
                .withQueryParam("producername", equalTo("service-b"))
                .withQueryParam("version", equalTo("3.1.4")));

        assertTrue(Files.exists(tempDir.resolve("output/service-a_api_a_GET.yaml")));
        assertTrue(Files.exists(tempDir.resolve("output/service-b_api_b_POST.yaml")));
    }

    @Test
    public void testNoRequiresWarnsAndSkipsByDefault() throws Exception {
        String yaml = "sanshainUrl: " + baseUrl + "\n" +
                "serviceName: test-client\n";

        RequireMojo mojo = createMojo(yaml);
        assertDoesNotThrow(mojo::execute);
    }

    @Test
    public void testNoRequiresFailsWhenStrict() throws Exception {
        String yaml = "sanshainUrl: " + baseUrl + "\n" +
                "serviceName: test-client\n";

        RequireMojo mojo = createMojo(yaml);
        setField(mojo, "strict", true);
        assertThrows(MojoExecutionException.class, mojo::execute);
    }

    @Test
    public void testNoServiceNameWarnsAndSkipsByDefault() throws Exception {
        String yaml = "sanshainUrl: " + baseUrl + "\n";

        RequireMojo mojo = createMojo(yaml);
        setField(mojo, "serviceName", null);
        assertDoesNotThrow(mojo::execute);
    }

    @Test
    public void testNoServiceNameFailsWhenStrict() throws Exception {
        String yaml = "sanshainUrl: " + baseUrl + "\n";

        RequireMojo mojo = createMojo(yaml);
        setField(mojo, "serviceName", null);
        setField(mojo, "strict", true);
        assertThrows(MojoExecutionException.class, mojo::execute);
    }

    @Test
    public void testBestEffortSkipsTheGoalOnInvalidYaml() throws Exception {
        // Create an invalid YAML file
        Path configPath = tempDir.resolve("sanshain.yaml");
        Files.writeString(configPath, "invalid: yaml: : content");

        RequireMojo mojo = new RequireMojo();
        setField(mojo, "baseDir", tempDir.toFile());
        setField(mojo, "configFile", configPath.toFile());
        setField(mojo, "bestEffort", true);
        setField(mojo, "settings", null);
        setField(mojo, "serverId", "sanshain");

        org.apache.maven.plugin.logging.Log log = org.mockito.Mockito.mock(org.apache.maven.plugin.logging.Log.class);
        mojo.setLog(log);

        // A broken sanshain.yaml skips the goal under best effort from the property.
        mojo.execute();

        org.mockito.Mockito.verify(log).warn("Sanshain goal skipped (best effort): Failed to load configuration from "
                + configPath.toFile().getAbsolutePath());
        assertTrue(wireMock.getAllServeEvents().isEmpty());
    }

    @Test
    public void testInvalidYamlFailsWithoutBestEffort() throws Exception {
        RequireMojo mojo = createMojo("invalid: yaml: : content");
        MojoExecutionException ex = assertThrows(MojoExecutionException.class, mojo::execute);
        assertTrue(ex.getMessage().startsWith("Failed to load configuration from"), ex.getMessage());
    }

    @Test
    public void testStrictWinsOverBestEffortOnInvalidYaml() throws Exception {
        RequireMojo mojo = createMojo("invalid: yaml: : content");
        setField(mojo, "bestEffort", true);
        setField(mojo, "strict", true);
        MojoExecutionException ex = assertThrows(MojoExecutionException.class, mojo::execute);
        assertTrue(ex.getMessage().startsWith("Failed to load configuration from"), ex.getMessage());
    }

    @Test
    public void testBestEffortSkipsTheGoalOnARemovedField() throws Exception {
        String yaml = "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    version: 1.0.0\n" +
                "    branch: main\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/v1/users\n";
        RequireMojo mojo = createMojo(yaml);
        setField(mojo, "bestEffort", true);
        org.apache.maven.plugin.logging.Log log = org.mockito.Mockito.mock(org.apache.maven.plugin.logging.Log.class);
        mojo.setLog(log);

        mojo.execute();

        org.mockito.Mockito.verify(log).warn(org.mockito.ArgumentMatchers.contains("'branch' is no longer supported"));
        assertTrue(wireMock.getAllServeEvents().isEmpty());

        RequireMojo strictMojo = createMojo(yaml);
        setField(strictMojo, "bestEffort", true);
        setField(strictMojo, "strict", true);
        MojoExecutionException ex = assertThrows(MojoExecutionException.class, strictMojo::execute);
        assertTrue(ex.getMessage().contains("'branch' is no longer supported"), ex.getMessage());

        RequireMojo plain = createMojo(yaml);
        ex = assertThrows(MojoExecutionException.class, plain::execute);
        assertTrue(ex.getMessage().contains("'branch' is no longer supported"), ex.getMessage());
        assertTrue(wireMock.getAllServeEvents().isEmpty());
    }

    @Test
    public void testBestEffortSuppressesIoException() throws Exception {
        String yaml = "sanshainUrl: " + baseUrl + "\n" +
                "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    version: 1.0.0\n" +
                "    outputDirectory: output\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/v1/users\n";

        wireMock.stubFor(get(urlPathEqualTo("/require"))
                .willReturn(aResponse().withStatus(200).withBody("yaml content")));

        // Create a directory where the file should be
        Files.createDirectories(tempDir.resolve("output/user-service_api_v1_users_GET.yaml"));

        RequireMojo mojo = createMojo(yaml);
        setField(mojo, "bestEffort", true);

        // Files.writeString will throw IOException if target is a directory, but bestEffort suppresses it
        assertDoesNotThrow(mojo::execute);
    }

    @Test
    public void testStrictAndBestEffortAbort() throws Exception {
        RequireMojo mojo = new RequireMojo();
        setField(mojo, "baseDir", tempDir.toFile());
        setField(mojo, "configFile", tempDir.resolve("non-existent.yaml").toFile());
        setField(mojo, "strict", true);
        setField(mojo, "bestEffort", true);
        setField(mojo, "serviceName", null); // This should trigger abort()
        setField(mojo, "settings", null);
        setField(mojo, "serverId", "sanshain");

        // Missing configuration under strict is an error best effort does not soften.
        MojoExecutionException ex = assertThrows(MojoExecutionException.class, mojo::execute);
        assertEquals("Configuration file " + tempDir.resolve("non-existent.yaml").toFile().getAbsolutePath()
                + " not found: serviceName is required (either in pom.xml or sanshain.yaml)", ex.getMessage());
    }

    private RequireMojo missingFileMojo() throws Exception {
        RequireMojo mojo = new RequireMojo();
        setField(mojo, "baseDir", tempDir.toFile());
        setField(mojo, "configFile", tempDir.resolve("sanshain.yaml").toFile());
        setField(mojo, "sanshainUrl", baseUrl);
        setField(mojo, "serviceName", "test-client");
        setField(mojo, "settings", null);
        setField(mojo, "serverId", "sanshain");
        return mojo;
    }

    @Test
    public void testMissingFileFailsWithNothingToRequire() throws Exception {
        MojoExecutionException ex = assertThrows(MojoExecutionException.class, missingFileMojo()::execute);
        assertEquals("Configuration file " + tempDir.resolve("sanshain.yaml").toFile().getAbsolutePath()
                + " not found: No requires configured in sanshain.yaml.", ex.getMessage());
        assertTrue(wireMock.getAllServeEvents().isEmpty());
    }

    @Test
    public void testMissingFileWithoutServiceNameFails() throws Exception {
        RequireMojo mojo = missingFileMojo();
        setField(mojo, "serviceName", null);
        MojoExecutionException ex = assertThrows(MojoExecutionException.class, mojo::execute);
        assertTrue(ex.getMessage().endsWith(" not found: serviceName is required (either in pom.xml or sanshain.yaml)"), ex.getMessage());
    }

    @Test
    public void testMissingFileIsSkippedWithBestEffort() throws Exception {
        RequireMojo mojo = missingFileMojo();
        setField(mojo, "bestEffort", true);
        org.apache.maven.plugin.logging.Log log = org.mockito.Mockito.mock(org.apache.maven.plugin.logging.Log.class);
        mojo.setLog(log);

        mojo.execute();

        org.mockito.Mockito.verify(log).warn("Sanshain goal skipped (best effort): Configuration file "
                + tempDir.resolve("sanshain.yaml").toFile().getAbsolutePath() + " not found: No requires configured in sanshain.yaml.");
        assertTrue(wireMock.getAllServeEvents().isEmpty());
    }

    @Test
    public void testMissingFileFailsUnderStrictEvenWithBestEffort() throws Exception {
        RequireMojo mojo = missingFileMojo();
        setField(mojo, "bestEffort", true);
        setField(mojo, "strict", true);
        MojoExecutionException ex = assertThrows(MojoExecutionException.class, mojo::execute);
        assertTrue(ex.getMessage().endsWith(" not found: No requires configured in sanshain.yaml."), ex.getMessage());
    }

    @Test
    public void testStrictAbortFails() throws Exception {
        RequireMojo mojo = new RequireMojo();
        setField(mojo, "baseDir", tempDir.toFile());
        setField(mojo, "configFile", tempDir.resolve("non-existent.yaml").toFile());
        setField(mojo, "strict", true);
        setField(mojo, "bestEffort", false);
        setField(mojo, "serviceName", null); // This should trigger abort()
        setField(mojo, "settings", null);
        setField(mojo, "serverId", "sanshain");

        // With strict=true and bestEffort=false, it SHOULD throw
        assertThrows(MojoExecutionException.class, mojo::execute);
    }

    @Test
    public void testBestEffortDoesNotFailOnServerError() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/require"))
                .willReturn(aResponse().withStatus(500).withBody("Internal Server Error")));

        String yaml = "sanshainUrl: " + baseUrl + "\n" +
                "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    version: 1.0.0\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/v1/users\n";

        RequireMojo mojo = createMojo(yaml);
        setField(mojo, "bestEffort", true);

        // Should not throw even though server returned 500
        assertDoesNotThrow(mojo::execute);
    }

    @Test
    public void testOutputDirectoryResolvesNextToConfigInAnotherFolder() throws Exception {
        String yaml = "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    version: 1.2.0\n" +
                "    outputDirectory: output\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/v1/users\n";

        wireMock.stubFor(get(urlPathEqualTo("/require"))
                .willReturn(aResponse().withStatus(200).withBody("openapi: 3.0.0")));

        RequireMojo mojo = createMojo(yaml);
        Path confDir = Files.createDirectories(tempDir.resolve("conf"));
        Files.writeString(confDir.resolve("sanshain.yaml"), yaml);
        setField(mojo, "configFile", confDir.resolve("sanshain.yaml").toFile());
        mojo.execute();

        assertTrue(Files.exists(confDir.resolve("output/user-service_api_v1_users_GET.yaml")));
        assertFalse(Files.exists(tempDir.resolve("output")));
    }

    @Test
    public void testUnknownEndpointFieldIsNamedAndRequireContinues() throws Exception {
        String yaml = "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    version: 1.2.0\n" +
                "    outputDirectory: output\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/v1/users\n" +
                "        methd: POST\n";
        wireMock.stubFor(get(urlPathEqualTo("/require"))
                .willReturn(aResponse().withStatus(200).withBody("openapi: 3.0.0")));

        RequireMojo mojo = createMojo(yaml);
        org.apache.maven.plugin.logging.Log log = org.mockito.Mockito.mock(org.apache.maven.plugin.logging.Log.class);
        mojo.setLog(log);
        mojo.execute();

        org.mockito.Mockito.verify(log).warn("  ( O_o )   sanshain.yaml: unknown field 'requires[0].endpoints[0].methd' - ignored");
        wireMock.verify(1, getRequestedFor(urlPathEqualTo("/require")));
    }

    @Test
    public void testCatShowsOnBestEffortPathWhenConfigFails() throws Exception {
        String yaml = "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    verison: 1.2.0\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/v1/users\n";
        RequireMojo mojo = createMojo(yaml);
        setField(mojo, "bestEffort", true);
        org.apache.maven.plugin.logging.Log log = org.mockito.Mockito.mock(org.apache.maven.plugin.logging.Log.class);
        mojo.setLog(log);
        mojo.execute();

        org.mockito.Mockito.verify(log).warn("  ( O_o )   sanshain.yaml: unknown field 'requires[0].verison' - ignored");
        org.mockito.Mockito.verify(log).warn(org.mockito.ArgumentMatchers.startsWith("Sanshain goal skipped (best effort): Invalid sanshain.yaml"));
        wireMock.verify(0, getRequestedFor(urlPathEqualTo("/require")));
    }

    @Test
    public void testStrictUnknownFailsBeforeMissingVersionEvenWithBestEffort() throws Exception {
        String yaml = "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    verison: 1.2.0\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/v1/users\n";
        RequireMojo mojo = createMojo(yaml);
        setField(mojo, "bestEffort", true);
        setField(mojo, "strict", true);

        org.apache.maven.plugin.MojoFailureException ex = assertThrows(org.apache.maven.plugin.MojoFailureException.class, mojo::execute);
        assertEquals("sanshain.yaml: unknown field 'requires[0].verison' - rejected (strict)", ex.getMessage());
    }

    @Test
    public void testNoRequiresFailsWhenYamlStrict() throws Exception {
        RequireMojo mojo = createMojo("serviceName: test-client\nstrict: true\n");
        MojoExecutionException ex = assertThrows(MojoExecutionException.class, mojo::execute);
        assertTrue(ex.getMessage().contains("No requires configured"), ex.getMessage());
    }

    @Test
    public void testNoRequiresOnlyWarnsWhenPropertyOverridesYamlStrict() throws Exception {
        org.apache.maven.plugin.logging.Log log = org.mockito.Mockito.mock(org.apache.maven.plugin.logging.Log.class);
        RequireMojo mojo = createMojo("serviceName: test-client\nstrict: true\n", log);
        setField(mojo, "strict", false);
        mojo.execute();

        org.mockito.Mockito.verify(log).warn(
                "No requires configured in sanshain.yaml. Skipping. Set sanshain.strict=true to fail in this case.");
        assertTrue(wireMock.getAllServeEvents().isEmpty());
    }

    private static final String ONE_ENDPOINT = "serviceName: test-client\n" +
            "requires:\n" +
            "  - serviceName: user-service\n" +
            "    version: 1.2.0\n" +
            "    outputDirectory: output\n" +
            "    endpoints:\n" +
            "      - method: GET\n" +
            "        path: /api/v1/users\n";

    private static final String TWO_ENDPOINTS = ONE_ENDPOINT +
            "      - method: GET\n" +
            "        path: /api/v1/users/{id}\n";

    @Test
    public void testDryRunRequireWritesNoEtag() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/require"))
                .willReturn(aResponse().withStatus(200).withHeader("ETag", "\"e1\"").withBody("openapi: 3.0.0")));
        wireMock.stubFor(post(urlEqualTo("/require-bundle"))
                .willReturn(aResponse().withStatus(200).withHeader("ETag", "\"b1\"").withBody("openapi: 3.0.0")));

        RequireMojo single = createMojo(ONE_ENDPOINT);
        setField(single, "dryRun", true);
        single.execute();
        RequireMojo bundle = createMojo(TWO_ENDPOINTS);
        setField(bundle, "dryRun", true);
        bundle.execute();

        SanshainCache cache = new SanshainCache(tempDir.resolve("target").toFile());
        assertNull(cache.getRequireEntry(SanshainCache.requireKey("user-service", "1.2.0", "GET", "/api/v1/users", null, "output", null)));
        assertNull(cache.getRequireEntry(SanshainCache.requireBundleKey("user-service", "1.2.0", null, "output", null)));

        // The next real run therefore asks without If-None-Match.
        createMojo(ONE_ENDPOINT).execute();
        wireMock.verify(2, getRequestedFor(urlPathEqualTo("/require")).withoutHeader("If-None-Match"));
    }

    @Test
    public void testNormalRequireSendsIfNoneMatchOnNextRun() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/require"))
                .willReturn(aResponse().withStatus(200).withHeader("ETag", "\"e1\"").withBody("openapi: 3.0.0")));

        createMojo(ONE_ENDPOINT).execute();
        createMojo(ONE_ENDPOINT).execute();

        wireMock.verify(1, getRequestedFor(urlPathEqualTo("/require")).withHeader("If-None-Match", equalTo("\"e1\"")));
    }

    @Test
    public void testSameEndpointInTwoOutputDirectoriesIsWrittenToBoth() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/require")).withHeader("If-None-Match", absent())
                .willReturn(aResponse().withStatus(200).withHeader("ETag", "\"e1\"").withBody("openapi: 3.0.0")));
        wireMock.stubFor(get(urlPathEqualTo("/require")).withHeader("If-None-Match", equalTo("\"e1\""))
                .willReturn(aResponse().withStatus(304).withHeader("ETag", "\"e1\"")));
        String yaml = ONE_ENDPOINT + ONE_ENDPOINT.substring(ONE_ENDPOINT.indexOf("  - serviceName"))
                .replace("outputDirectory: output", "outputDirectory: other");

        createMojo(yaml).execute();

        assertEquals("openapi: 3.0.0", Files.readString(tempDir.resolve("output/user-service_api_v1_users_GET.yaml")));
        assertEquals("openapi: 3.0.0", Files.readString(tempDir.resolve("other/user-service_api_v1_users_GET.yaml")));
        wireMock.verify(0, getRequestedFor(urlPathEqualTo("/require")).withHeader("If-None-Match", equalTo("\"e1\"")));
    }

    @Test
    public void testDeletedOutputFileIsFetchedAgainWithoutIfNoneMatch() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/require")).withHeader("If-None-Match", absent())
                .willReturn(aResponse().withStatus(200).withHeader("ETag", "\"e1\"").withBody("openapi: 3.0.0")));
        wireMock.stubFor(get(urlPathEqualTo("/require")).withHeader("If-None-Match", equalTo("\"e1\""))
                .willReturn(aResponse().withStatus(304).withHeader("ETag", "\"e1\"")));
        wireMock.stubFor(post(urlEqualTo("/require-bundle")).withHeader("If-None-Match", absent())
                .willReturn(aResponse().withStatus(200).withHeader("ETag", "\"b1\"").withBody("bundle: 1")));
        wireMock.stubFor(post(urlEqualTo("/require-bundle")).withHeader("If-None-Match", equalTo("\"b1\""))
                .willReturn(aResponse().withStatus(304).withHeader("ETag", "\"b1\"")));
        Path single = tempDir.resolve("output/user-service_api_v1_users_GET.yaml");
        Path bundle = tempDir.resolve("output/user-service_bundle.yaml");

        createMojo(ONE_ENDPOINT).execute();
        createMojo(TWO_ENDPOINTS).execute();
        Files.delete(single);
        Files.delete(bundle);
        createMojo(ONE_ENDPOINT).execute();
        createMojo(TWO_ENDPOINTS).execute();

        assertEquals("openapi: 3.0.0", Files.readString(single));
        assertEquals("bundle: 1", Files.readString(bundle));
        wireMock.verify(0, getRequestedFor(urlPathEqualTo("/require")).withHeader("If-None-Match", equalTo("\"e1\"")));
        wireMock.verify(0, postRequestedFor(urlEqualTo("/require-bundle")).withHeader("If-None-Match", equalTo("\"b1\"")));
    }

    @Test
    public void testOutputFileNamesTheFileOfASingleRequireAndABundle() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/require"))
                .willReturn(aResponse().withStatus(200).withBody("single: 1")));
        wireMock.stubFor(post(urlEqualTo("/require-bundle"))
                .willReturn(aResponse().withStatus(200).withBody("bundle: 1")));

        createMojo(ONE_ENDPOINT.replace("    endpoints:", "    outputFile: users.yaml\n    endpoints:")).execute();
        createMojo(TWO_ENDPOINTS.replace("    endpoints:", "    outputFile: users-api.yml\n    endpoints:")).execute();

        assertEquals("single: 1", Files.readString(tempDir.resolve("output/users.yaml")));
        assertEquals("bundle: 1", Files.readString(tempDir.resolve("output/users-api.yml")));
        assertFalse(Files.exists(tempDir.resolve("output/user-service_api_v1_users_GET.yaml")));
        assertFalse(Files.exists(tempDir.resolve("output/user-service_bundle.yaml")));
    }

    @Test
    public void testAddingAnEndpointKeepsTheNamedFile() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/require"))
                .willReturn(aResponse().withStatus(200).withBody("single: 1")));
        wireMock.stubFor(post(urlEqualTo("/require-bundle"))
                .willReturn(aResponse().withStatus(200).withBody("bundle: 1")));
        String named = "    outputFile: users.yaml\n    endpoints:";

        createMojo(ONE_ENDPOINT.replace("    endpoints:", named)).execute();
        assertEquals("single: 1", Files.readString(tempDir.resolve("output/users.yaml")));
        createMojo(TWO_ENDPOINTS.replace("    endpoints:", named)).execute();
        assertEquals("bundle: 1", Files.readString(tempDir.resolve("output/users.yaml")));
    }

    @Test
    public void testRenamedOutputFileIsFetchedWithoutIfNoneMatchAndTheOldFileStays() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/require")).withHeader("If-None-Match", absent())
                .willReturn(aResponse().withStatus(200).withHeader("ETag", "\"e1\"").withBody("openapi: 3.0.0")));
        wireMock.stubFor(get(urlPathEqualTo("/require")).withHeader("If-None-Match", equalTo("\"e1\""))
                .willReturn(aResponse().withStatus(304).withHeader("ETag", "\"e1\"")));
        wireMock.stubFor(post(urlEqualTo("/require-bundle")).withHeader("If-None-Match", absent())
                .willReturn(aResponse().withStatus(200).withHeader("ETag", "\"b1\"").withBody("bundle: 1")));
        wireMock.stubFor(post(urlEqualTo("/require-bundle")).withHeader("If-None-Match", equalTo("\"b1\""))
                .willReturn(aResponse().withStatus(304).withHeader("ETag", "\"b1\"")));

        createMojo(ONE_ENDPOINT).execute();
        createMojo(TWO_ENDPOINTS).execute();
        createMojo(ONE_ENDPOINT.replace("    endpoints:", "    outputFile: users.yaml\n    endpoints:")).execute();
        createMojo(TWO_ENDPOINTS.replace("    endpoints:", "    outputFile: bundle.yaml\n    endpoints:")).execute();

        assertEquals("openapi: 3.0.0", Files.readString(tempDir.resolve("output/users.yaml")));
        assertEquals("bundle: 1", Files.readString(tempDir.resolve("output/bundle.yaml")));
        assertTrue(Files.exists(tempDir.resolve("output/user-service_api_v1_users_GET.yaml")));
        assertTrue(Files.exists(tempDir.resolve("output/user-service_bundle.yaml")));
        wireMock.verify(0, getRequestedFor(urlPathEqualTo("/require")).withHeader("If-None-Match", equalTo("\"e1\"")));
        wireMock.verify(0, postRequestedFor(urlEqualTo("/require-bundle")).withHeader("If-None-Match", equalTo("\"b1\"")));
    }

    @Test
    public void testSwappedOutputFilesAreFetchedWithoutIfNoneMatch() throws Exception {
        for (String service : new String[] {"user-service", "order-service"}) {
            wireMock.stubFor(get(urlPathEqualTo("/require")).withQueryParam("producername", equalTo(service))
                    .withHeader("If-None-Match", absent())
                    .willReturn(aResponse().withStatus(200).withHeader("ETag", "\"" + service + "\"").withBody(service)));
            wireMock.stubFor(get(urlPathEqualTo("/require")).withQueryParam("producername", equalTo(service))
                    .withHeader("If-None-Match", equalTo("\"" + service + "\""))
                    .willReturn(aResponse().withStatus(304).withHeader("ETag", "\"" + service + "\"")));
        }
        String orders = ONE_ENDPOINT.substring(ONE_ENDPOINT.indexOf("  - serviceName")).replace("user-service", "order-service");

        createMojo(ONE_ENDPOINT.replace("    endpoints:", "    outputFile: a.yaml\n    endpoints:")
                + orders.replace("    endpoints:", "    outputFile: b.yaml\n    endpoints:")).execute();
        assertEquals("user-service", Files.readString(tempDir.resolve("output/a.yaml")));
        assertEquals("order-service", Files.readString(tempDir.resolve("output/b.yaml")));
        createMojo(ONE_ENDPOINT.replace("    endpoints:", "    outputFile: b.yaml\n    endpoints:")
                + orders.replace("    endpoints:", "    outputFile: a.yaml\n    endpoints:")).execute();

        assertEquals("order-service", Files.readString(tempDir.resolve("output/a.yaml")));
        assertEquals("user-service", Files.readString(tempDir.resolve("output/b.yaml")));
        wireMock.verify(4, getRequestedFor(urlPathEqualTo("/require")));
        wireMock.verify(0, getRequestedFor(urlPathEqualTo("/require")).withHeader("If-None-Match", matching(".*")));
    }

    @Test
    public void testTwoRequiresWritingTheSameFileAreRefusedBeforeAnyCall() throws Exception {
        String yaml = ONE_ENDPOINT + ONE_ENDPOINT.substring(ONE_ENDPOINT.indexOf("  - serviceName"))
                .replace("user-service", "order-service")
                .replace("    endpoints:", "    outputFile: user-service_api_v1_users_GET.yaml\n    endpoints:");

        MojoExecutionException ex = assertThrows(MojoExecutionException.class, createMojo(yaml)::execute);
        assertTrue(ex.getMessage().contains("requires[1] (order-service): writes user-service_api_v1_users_GET.yaml "
                + "into the same outputDirectory as requires[0] (user-service)"), ex.getMessage());
        assertTrue(wireMock.getAllServeEvents().isEmpty());
    }

    private static String asyncYaml(String format, String extraEndpoint) {
        return "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: events\n" +
                "    apiType: asyncapi\n" +
                (format != null ? "    format: " + format + "\n" : "") +
                "    version: 1.0.0\n" +
                "    outputDirectory: out\n" +
                "    endpoints:\n" +
                "      - method: SUB\n" +
                "        path: orders\n" +
                (extraEndpoint != null ? extraEndpoint : "");
    }

    private static final String OPENAPI_DOC = "openapi: 3.0.3\ninfo:\n  title: events\n  version: 1.0.0\npaths: {}\n";
    private static final String ASYNCAPI_DOC = "asyncapi: 3.0.0\ninfo:\n  title: events\n  version: 1.0.0\n";

    @Test
    public void testFormatSentOnSingleAsyncApiRequire() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/require/asyncapi"))
                .willReturn(aResponse().withStatus(200).withBody(OPENAPI_DOC)));
        createMojo(asyncYaml("openapi", null)).execute();

        wireMock.verify(getRequestedFor(urlPathEqualTo("/require/asyncapi")).withQueryParam("format", equalTo("openapi")));
        assertEquals(OPENAPI_DOC, Files.readString(tempDir.resolve("out/events_orders_SUB.yaml")));
    }

    @Test
    public void testFormatSentOnBundle() throws Exception {
        wireMock.stubFor(post(urlPathEqualTo("/require-bundle"))
                .willReturn(aResponse().withStatus(200).withBody(OPENAPI_DOC)));
        createMojo(asyncYaml("openapi", "      - method: PUB\n        path: payments\n")).execute();

        wireMock.verify(postRequestedFor(urlPathEqualTo("/require-bundle")).withQueryParam("format", equalTo("openapi")));
        assertTrue(Files.exists(tempDir.resolve("out/events_bundle.yaml")));
    }

    @Test
    public void testNoFormatParamWithoutFormat() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/require/asyncapi"))
                .willReturn(aResponse().withStatus(200).withBody(ASYNCAPI_DOC)));
        wireMock.stubFor(post(urlPathEqualTo("/require-bundle"))
                .willReturn(aResponse().withStatus(200).withBody(ASYNCAPI_DOC)));
        createMojo(asyncYaml(null, null)).execute();
        createMojo(asyncYaml(null, "      - method: PUB\n        path: payments\n")).execute();

        wireMock.verify(getRequestedFor(urlPathEqualTo("/require/asyncapi")).withQueryParam("format", absent()));
        wireMock.verify(postRequestedFor(urlEqualTo("/require-bundle")));
    }

    @Test
    public void testFormatWithWrongApiTypeRejectedBeforeAnyCall() throws Exception {
        String yaml = "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: users\n" +
                "    apiType: openapi\n" +
                "    format: openapi\n" +
                "    version: 1.0.0\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /users\n";
        MojoExecutionException ex = assertThrows(MojoExecutionException.class, createMojo(yaml)::execute);
        assertTrue(ex.getMessage().contains("format: openapi is only valid with apiType: asyncapi"), ex.getMessage());
        assertTrue(wireMock.getAllServeEvents().isEmpty());
    }

    @Test
    public void testUnknownFormatRejectedBeforeAnyCall() throws Exception {
        MojoExecutionException ex = assertThrows(MojoExecutionException.class, createMojo(asyncYaml("avro", null))::execute);
        assertTrue(ex.getMessage().contains("format 'avro' is not supported"), ex.getMessage());
        assertTrue(wireMock.getAllServeEvents().isEmpty());
    }

    @Test
    public void testNonOpenApiAnswerNeedsService240WithVersion() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/require/asyncapi"))
                .willReturn(aResponse().withStatus(200).withBody(ASYNCAPI_DOC)));
        wireMock.stubFor(get(urlEqualTo("/version"))
                .willReturn(aResponse().withStatus(200).withBody("{\"version\":\"2.3.1\"}")));

        MojoExecutionException ex = assertThrows(MojoExecutionException.class, createMojo(asyncYaml("openapi", null))::execute);
        assertEquals("format: openapi needs Sanshain Service 2.4.0 or later (server is 2.3.1)", ex.getMessage());
        assertFalse(Files.exists(tempDir.resolve("out/events_orders_SUB.yaml")));
    }

    @Test
    public void testNonOpenApiBundleAnswerNeedsService240VersionUnknown() throws Exception {
        wireMock.stubFor(post(urlPathEqualTo("/require-bundle"))
                .willReturn(aResponse().withStatus(200).withBody(ASYNCAPI_DOC)));
        wireMock.stubFor(get(urlEqualTo("/version")).willReturn(aResponse().withStatus(404)));

        MojoExecutionException ex = assertThrows(MojoExecutionException.class,
                createMojo(asyncYaml("openapi", "      - method: PUB\n        path: payments\n"))::execute);
        assertEquals("format: openapi needs Sanshain Service 2.4.0 or later (server version unknown)", ex.getMessage());
    }

    @Test
    public void testNonOpenApiAnswerUnderBestEffortWarnsAndWritesNothing() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/require/asyncapi"))
                .willReturn(aResponse().withStatus(200).withHeader("ETag", "\"a1\"").withBody(ASYNCAPI_DOC)));
        wireMock.stubFor(get(urlEqualTo("/version"))
                .willReturn(aResponse().withStatus(200).withBody("{\"version\":\"2.3.1\"}")));
        RequireMojo mojo = createMojo(asyncYaml("openapi", null));
        setField(mojo, "bestEffort", true);
        org.apache.maven.plugin.logging.Log log = org.mockito.Mockito.mock(org.apache.maven.plugin.logging.Log.class);
        mojo.setLog(log);
        mojo.execute();

        org.mockito.Mockito.verify(log).warn("Sanshain goal failed (best effort): "
                + "format: openapi needs Sanshain Service 2.4.0 or later (server is 2.3.1)");
        assertFalse(Files.exists(tempDir.resolve("out/events_orders_SUB.yaml")));
        assertNull(new SanshainCache(tempDir.resolve("target").toFile())
                .getRequireEntry(SanshainCache.requireKey("events", "1.0.0", "SUB", "orders", "openapi", "out", null)));
    }

    @Test
    public void testEtagIsKeyedPerFormat() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/require/asyncapi")).withQueryParam("format", absent())
                .willReturn(aResponse().withStatus(200).withHeader("ETag", "\"native\"").withBody(ASYNCAPI_DOC)));
        wireMock.stubFor(get(urlPathEqualTo("/require/asyncapi")).withQueryParam("format", equalTo("openapi"))
                .willReturn(aResponse().withStatus(200).withHeader("ETag", "\"converted\"").withBody(OPENAPI_DOC)));

        createMojo(asyncYaml(null, null)).execute();
        createMojo(asyncYaml("openapi", null)).execute();
        createMojo(asyncYaml("openapi", null)).execute();

        wireMock.verify(1, getRequestedFor(urlPathEqualTo("/require/asyncapi"))
                .withQueryParam("format", equalTo("openapi")).withoutHeader("If-None-Match"));
        wireMock.verify(1, getRequestedFor(urlPathEqualTo("/require/asyncapi"))
                .withQueryParam("format", equalTo("openapi")).withHeader("If-None-Match", equalTo("\"converted\"")));
        wireMock.verify(0, getRequestedFor(urlPathEqualTo("/require/asyncapi"))
                .withHeader("If-None-Match", equalTo("\"native\"")));
    }

    @Test
    public void testFormatConfigErrorUnderBestEffortSkipsAndCallsNothing() throws Exception {
        RequireMojo mojo = createMojo(asyncYaml("avro", null));
        setField(mojo, "bestEffort", true);
        org.apache.maven.plugin.logging.Log log = org.mockito.Mockito.mock(org.apache.maven.plugin.logging.Log.class);
        mojo.setLog(log);

        mojo.execute();

        org.mockito.Mockito.verify(log).warn(org.mockito.ArgumentMatchers.contains("format 'avro' is not supported"));
        assertTrue(wireMock.getAllServeEvents().isEmpty());
    }

    private void stubFormatRejected() {
        wireMock.stubFor(get(urlPathEqualTo("/require/asyncapi"))
                .willReturn(aResponse().withStatus(400)
                        .withBody("{\"error\":\"Failed to deserialize query string: unknown field `format`\"}")));
    }

    @Test
    public void testOldServerRejectingFormatNeedsService240() throws Exception {
        stubFormatRejected();
        wireMock.stubFor(get(urlEqualTo("/version"))
                .willReturn(aResponse().withStatus(200).withBody("{\"version\":\"2.3.0\"}")));

        MojoExecutionException ex = assertThrows(MojoExecutionException.class, createMojo(asyncYaml("openapi", null))::execute);
        assertEquals("format: openapi needs Sanshain Service 2.4.0 or later (server is 2.3.0)", ex.getMessage());
    }

    @Test
    public void testFormatRejectedWithUnknownVersion() throws Exception {
        stubFormatRejected();
        wireMock.stubFor(get(urlEqualTo("/version")).willReturn(aResponse().withStatus(500)));

        MojoExecutionException ex = assertThrows(MojoExecutionException.class, createMojo(asyncYaml("openapi", null))::execute);
        assertEquals("format: openapi needs Sanshain Service 2.4.0 or later (server version unknown)", ex.getMessage());
    }

    @Test
    public void testNewServerConversionErrorPassesThrough() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/require/asyncapi"))
                .willReturn(aResponse().withStatus(400)
                        .withBody("{\"error\":\"cannot convert Avro payload of 'orders' to format openapi\"}")));
        wireMock.stubFor(get(urlEqualTo("/version"))
                .willReturn(aResponse().withStatus(200).withBody("{\"version\":\"2.4.0\"}")));

        MojoExecutionException ex = assertThrows(MojoExecutionException.class, createMojo(asyncYaml("openapi", null))::execute);
        assertTrue(ex.getMessage().contains("cannot convert Avro payload of 'orders' to format openapi"), ex.getMessage());
        assertFalse(ex.getMessage().contains("needs Sanshain Service 2.4.0"), ex.getMessage());
    }

    @Test
    public void testOldServerRejectingFormatUnderBestEffortWarns() throws Exception {
        stubFormatRejected();
        wireMock.stubFor(get(urlEqualTo("/version"))
                .willReturn(aResponse().withStatus(200).withBody("{\"version\":\"2.3.0\"}")));
        RequireMojo mojo = createMojo(asyncYaml("openapi", null));
        setField(mojo, "bestEffort", true);
        org.apache.maven.plugin.logging.Log log = org.mockito.Mockito.mock(org.apache.maven.plugin.logging.Log.class);
        mojo.setLog(log);
        mojo.execute();

        org.mockito.Mockito.verify(log).warn("Sanshain goal failed (best effort): "
                + "format: openapi needs Sanshain Service 2.4.0 or later (server is 2.3.0)");
        assertFalse(Files.exists(tempDir.resolve("out/events_orders_SUB.yaml")));
    }

    private static final String UNKNOWN_TAG =
            "no sanshain-branch 'release-9' - this build was not recorded in a release graph";

    private RequireMojo createMojo(String yaml, org.apache.maven.plugin.logging.Log log) throws Exception {
        RequireMojo mojo = createMojo(yaml);
        mojo.setLog(log);
        return mojo;
    }

    @Test
    public void testWarningHeaderIsPrintedAndRequireSucceeds() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/require")).willReturn(aResponse().withStatus(200)
                .withHeader("Sanshain-Warning", UNKNOWN_TAG).withBody("openapi: 3.0.0")));
        org.apache.maven.plugin.logging.Log log = org.mockito.Mockito.mock(org.apache.maven.plugin.logging.Log.class);
        RequireMojo mojo = createMojo(ONE_ENDPOINT, log);
        setField(mojo, "tag", "release-9");
        mojo.execute();

        org.mockito.Mockito.verify(log).warn(UNKNOWN_TAG);
        wireMock.verify(getRequestedFor(urlPathEqualTo("/require")).withQueryParam("tag", equalTo("release-9")));
        assertTrue(Files.exists(tempDir.resolve("output/user-service_api_v1_users_GET.yaml")));
    }

    /** Each header line is one warning; a comma inside a value does not split it. */
    @Test
    public void testSeveralWarningHeadersArePrintedOnePerLine() throws Exception {
        wireMock.stubFor(post(urlEqualTo("/require-bundle")).willReturn(aResponse().withStatus(200)
                .withHeader("Sanshain-Warning", "first, with a comma", UNKNOWN_TAG).withBody("openapi: 3.0.0")));
        org.apache.maven.plugin.logging.Log log = org.mockito.Mockito.mock(org.apache.maven.plugin.logging.Log.class);
        createMojo(TWO_ENDPOINTS, log).execute();

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(log);
        order.verify(log).warn("first, with a comma");
        order.verify(log).warn(UNKNOWN_TAG);
        org.mockito.Mockito.verify(log, org.mockito.Mockito.never()).warn("first");
    }

    @Test
    public void testWarningOnNotModifiedIsPrinted() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/require")).willReturn(aResponse().withStatus(304)
                .withHeader("Sanshain-Warning", UNKNOWN_TAG)));
        org.apache.maven.plugin.logging.Log log = org.mockito.Mockito.mock(org.apache.maven.plugin.logging.Log.class);
        createMojo(ONE_ENDPOINT, log).execute();
        org.mockito.Mockito.verify(log).warn(UNKNOWN_TAG);
    }

    @Test
    public void testWarningUnderStrictFailsAfterTheCall() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/require")).willReturn(aResponse().withStatus(200)
                .withHeader("Sanshain-Warning", UNKNOWN_TAG).withBody("openapi: 3.0.0")));
        RequireMojo mojo = createMojo(ONE_ENDPOINT, org.mockito.Mockito.mock(org.apache.maven.plugin.logging.Log.class));
        setField(mojo, "strict", true);
        org.apache.maven.plugin.MojoFailureException ex =
                assertThrows(org.apache.maven.plugin.MojoFailureException.class, mojo::execute);
        assertEquals("strict: Sanshain warned: " + UNKNOWN_TAG, ex.getMessage());
        wireMock.verify(1, getRequestedFor(urlPathEqualTo("/require")));
    }

    @Test
    public void testBundleWarningUnderStrictFailsEvenWithBestEffort() throws Exception {
        wireMock.stubFor(post(urlEqualTo("/require-bundle")).willReturn(aResponse().withStatus(200)
                .withHeader("Sanshain-Warning", "first", "second").withBody("openapi: 3.0.0")));
        RequireMojo mojo = createMojo(TWO_ENDPOINTS, org.mockito.Mockito.mock(org.apache.maven.plugin.logging.Log.class));
        setField(mojo, "strict", true);
        setField(mojo, "bestEffort", true);
        org.apache.maven.plugin.MojoFailureException ex =
                assertThrows(org.apache.maven.plugin.MojoFailureException.class, mojo::execute);
        assertEquals("strict: Sanshain warned: first", ex.getMessage());
    }

    @Test
    public void testFailedCallWithWarningUnderStrictPrintsErrorThenFails() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/require")).willReturn(aResponse().withStatus(500)
                .withHeader("Sanshain-Warning", UNKNOWN_TAG).withBody("down")));
        org.apache.maven.plugin.logging.Log log = org.mockito.Mockito.mock(org.apache.maven.plugin.logging.Log.class);
        RequireMojo mojo = createMojo(ONE_ENDPOINT, log);
        setField(mojo, "strict", true);
        setField(mojo, "bestEffort", true);
        org.apache.maven.plugin.MojoFailureException ex =
                assertThrows(org.apache.maven.plugin.MojoFailureException.class, mojo::execute);
        assertEquals("strict: Sanshain warned: " + UNKNOWN_TAG, ex.getMessage());
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(log);
        order.verify(log).warn(UNKNOWN_TAG);
        order.verify(log).error("Unexpected response 500 from /require: down");
    }

    @Test
    public void testWarningOnFailedCallWithBestEffortIsPrintedAndSoftened() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/require")).willReturn(aResponse().withStatus(500)
                .withHeader("Sanshain-Warning", UNKNOWN_TAG).withBody("down")));
        org.apache.maven.plugin.logging.Log log = org.mockito.Mockito.mock(org.apache.maven.plugin.logging.Log.class);
        RequireMojo mojo = createMojo(ONE_ENDPOINT, log);
        setField(mojo, "bestEffort", true);
        mojo.execute();
        org.mockito.Mockito.verify(log).warn(UNKNOWN_TAG);
        org.mockito.Mockito.verify(log).warn("Sanshain goal failed (best effort): Unexpected response 500 from /require: down");
    }

    @Test
    public void testLocalTrunkAndTagWarnsAndSendsNeither() throws Exception {
        wireMock.stubFor(get(urlPathEqualTo("/require")).willReturn(aResponse().withStatus(200).withBody("openapi: 3.0.0")));
        wireMock.stubFor(post(urlEqualTo("/require-bundle")).willReturn(aResponse().withStatus(200).withBody("openapi: 3.0.0")));
        org.apache.maven.plugin.logging.Log log = org.mockito.Mockito.mock(org.apache.maven.plugin.logging.Log.class);
        RequireMojo single = createMojo(ONE_ENDPOINT, log);
        setField(single, "trunk", true);
        setField(single, "tag", "release-9");
        single.execute();
        RequireMojo bundle = createMojo(TWO_ENDPOINTS, log);
        setField(bundle, "trunk", true);
        setField(bundle, "tag", "release-9");
        bundle.execute();

        org.mockito.Mockito.verify(log, org.mockito.Mockito.times(2))
                .warn("trunk and tag are mutually exclusive - this build is recorded in neither");
        wireMock.verify(getRequestedFor(urlPathEqualTo("/require"))
                .withQueryParam("trunk", absent()).withQueryParam("tag", absent()));
        wireMock.verify(postRequestedFor(urlEqualTo("/require-bundle"))
                .withRequestBody(matchingJsonPath("$.trunk", absent()))
                .withRequestBody(matchingJsonPath("$.tag", absent())));
    }

    @Test
    public void testLocalTrunkAndTagUnderStrictFailsBeforeAnyRequest() throws Exception {
        RequireMojo mojo = createMojo(ONE_ENDPOINT, org.mockito.Mockito.mock(org.apache.maven.plugin.logging.Log.class));
        setField(mojo, "trunk", true);
        setField(mojo, "tag", "release-9");
        setField(mojo, "strict", true);
        setField(mojo, "bestEffort", true);
        org.apache.maven.plugin.MojoFailureException ex =
                assertThrows(org.apache.maven.plugin.MojoFailureException.class, mojo::execute);
        assertEquals("strict: trunk and tag are mutually exclusive - this build is recorded in neither", ex.getMessage());
        assertTrue(wireMock.getAllServeEvents().isEmpty());
    }

    @Test
    public void testRequireSendsOnlySystemAnnotations() throws Exception {
        String yaml = "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    version: 1.2.0\n" +
                "    outputDirectory: output\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/v1/users\n" +
                "annotations:\n" +
            "  - scope: version\n" +
            "    name: requirements\n" +
            "    value: \"http://solar.system/id-{{PLUGIN_TEST_AREA}}/requirements/{{PLUGIN_TEST_ID}}\"\n" +
            "  - scope: system\n" +
            "    name: jenkins\n" +
            "    value: \"https://jenkins.corp/job/payments\"\n";
        wireMock.stubFor(get(urlPathEqualTo("/require"))
                .willReturn(aResponse().withStatus(200).withBody("openapi: 3.0.0")));

        RequireMojo mojo = createMojo(yaml);
        java.util.Properties props = new java.util.Properties();
        props.setProperty("PLUGIN_TEST_AREA", "pay");
        props.setProperty("PLUGIN_TEST_ID", "42");
        setField(mojo, "userProperties", props);
        mojo.execute();

        wireMock.verify(getRequestedFor(urlPathEqualTo("/require"))
                .withQueryParam("annotations", equalToJson(
                        "[{\"scope\":\"system\",\"name\":\"jenkins\",\"value\":\"https://jenkins.corp/job/payments\"}]")));
    }
}
