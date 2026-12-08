package com.sanshain.maven;

import org.apache.maven.plugin.MojoExecutionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

public class SanshainConfigTest {

    @TempDir
    Path tempDir;

    private SanshainConfig load(String yaml) throws IOException, MojoExecutionException {
        Path configPath = tempDir.resolve("sanshain.yaml");
        Files.writeString(configPath, yaml);
        return new SanshainConfig().loadConfig(configPath.toFile());
    }

    private MojoExecutionException loadExpectingError(String yaml) throws IOException {
        Path configPath = tempDir.resolve("sanshain.yaml");
        Files.writeString(configPath, yaml);
        return assertThrows(MojoExecutionException.class, () ->
                new SanshainConfig().loadConfig(configPath.toFile()));
    }

    @Test
    public void testEmptyProvidesEntryIsRefusedByName() throws IOException {
        MojoExecutionException e = loadExpectingError("serviceName: s\nprovides:\n  -\n");
        assertTrue(e.getMessage().contains("provides[0]: empty entry"), e.getMessage());
    }

    @Test
    public void testEmptyRequiresEntryIsRefusedByName() throws IOException {
        MojoExecutionException e = loadExpectingError("serviceName: s\nrequires:\n  -\n");
        assertTrue(e.getMessage().contains("requires[0]: empty entry"), e.getMessage());
    }

    @Test
    public void testEmptyEndpointEntryIsRefusedByName() throws IOException {
        MojoExecutionException e = loadExpectingError("serviceName: s\nrequires:\n  - serviceName: p\n    version: 1.0.0\n"
                + "    endpoints:\n      - method: GET\n        path: /a\n      -\n");
        assertTrue(e.getMessage().contains("requires[0] (p): endpoints[1] is an empty entry"), e.getMessage());
    }

    @Test
    public void testLoadFullConfig() throws IOException, MojoExecutionException {
        String yaml = "sanshainUrl: https://api.sanshain.com\n" +
                "serviceName: my-service\n" +
                "compression: false\n" +
                "insecure: true\n" +
                "provide:\n" +
                "  openApiFile: src/main/resources/openapi.yaml\n" +
                "requires:\n" +
                "  - serviceName: other-service\n" +
                "    version: 2.3.0\n" +
                "    outputDirectory: target/generated\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/v1/users\n" +
                "      - method: POST\n" +
                "        path: /api/v1/users\n";
        SanshainConfig config = load(yaml);

        assertEquals("https://api.sanshain.com", config.getSanshainUrl());
        assertEquals("my-service", config.getServiceName());
        assertFalse(config.getCompression());
        assertTrue(config.getInsecure());

        assertNotNull(config.getProvide());
        assertEquals("src/main/resources/openapi.yaml", config.getProvide().getOpenApiFile());

        assertNotNull(config.getRequires());
        assertEquals(1, config.getRequires().size());
        SanshainConfig.RequireConfig req = config.getRequires().get(0);
        assertEquals("other-service", req.getServiceName());
        assertEquals("2.3.0", req.getVersion());
        assertEquals("target/generated", req.getOutputDirectory());
        assertEquals(2, req.getEndpoints().size());
        assertEquals("GET", req.getEndpoints().get(0).getMethod());
        assertEquals("/api/v1/users", req.getEndpoints().get(0).getPath());
        assertEquals("POST", req.getEndpoints().get(1).getMethod());
        assertEquals("/api/v1/users", req.getEndpoints().get(1).getPath());
    }

    @Test
    public void testLoadMinimalConfig() throws IOException, MojoExecutionException {
        String yaml = "sanshainUrl: https://api.sanshain.com\n" +
                "clientName: test-client\n";
        SanshainConfig config = load(yaml);

        assertEquals("https://api.sanshain.com", config.getSanshainUrl());
        assertEquals("test-client", config.getClientName());
        assertNull(config.getCompression());
        assertNull(config.getProvide());
        assertNull(config.getRequires());
    }

    @Test
    public void testLoadConfigMissingFile() throws MojoExecutionException {
        File nonExistent = new File(tempDir.toFile(), "nonexistent.yaml");
        SanshainConfig config = new SanshainConfig().loadConfig(nonExistent);

        // Returns a default config when file doesn't exist
        assertNull(config.getSanshainUrl());
        assertNull(config.getClientName());
    }

    @Test
    public void testLoadConfigNullFile() throws MojoExecutionException {
        SanshainConfig config = new SanshainConfig().loadConfig(null);
        assertNull(config.getSanshainUrl());
    }

    @Test
    public void testLoadConfigInvalidYaml() throws IOException {
        String yaml = "invalid: [yaml: {broken";
        Path configPath = tempDir.resolve("sanshain.yaml");
        Files.writeString(configPath, yaml);

        assertThrows(MojoExecutionException.class, () ->
                new SanshainConfig().loadConfig(configPath.toFile()));
    }

    // --- Sanshain 2.0 parse-time validation ---

    @Test
    public void testRequireWithoutVersionIsNamedError() throws IOException {
        String yaml = "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    outputDirectory: out\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/v1/users\n";

        MojoExecutionException ex = loadExpectingError(yaml);
        assertTrue(ex.getMessage().contains("requires[0] (user-service): missing 'version'"), ex.getMessage());
        assertTrue(ex.getMessage().contains("Sanshain 2.0 pins exact versions"), ex.getMessage());
        assertTrue(ex.getMessage().contains("add version: 1.2.0"), ex.getMessage());
        assertTrue(ex.getMessage().contains("GET /producers/user-service/versions"), ex.getMessage());
    }

    @Test
    public void testRequireBranchIsNamedError() throws IOException {
        String yaml = "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    version: 1.0.0\n" +
                "    branch: feature-x\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api\n";

        MojoExecutionException ex = loadExpectingError(yaml);
        assertTrue(ex.getMessage().contains("requires[0] (user-service): 'branch' is no longer supported"), ex.getMessage());
        assertTrue(ex.getMessage().contains("the branch model was removed in Sanshain 2.0"), ex.getMessage());
        assertTrue(ex.getMessage().contains("replace with an exact 'version' pin"), ex.getMessage());
    }

    @Test
    public void testRequireTimeoutIsNamedError() throws IOException {
        String yaml = "serviceName: test-client\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    version: 1.0.0\n" +
                "    timeout: 60\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api\n";

        MojoExecutionException ex = loadExpectingError(yaml);
        assertTrue(ex.getMessage().contains("'timeout' is no longer supported"), ex.getMessage());
        assertTrue(ex.getMessage().contains("fails fast (404)"), ex.getMessage());
    }

    @Test
    public void testGlobalTimeoutIsNamedError() throws IOException {
        String yaml = "serviceName: test-client\n" +
                "timeout: 120\n";

        MojoExecutionException ex = loadExpectingError(yaml);
        assertTrue(ex.getMessage().contains("'timeout' is no longer supported"), ex.getMessage());
        assertTrue(ex.getMessage().contains("no long-polling"), ex.getMessage());
    }

    @Test
    public void testReleaseBranchesIsNamedError() throws IOException {
        String yaml = "serviceName: test-client\n" +
                "releaseBranches:\n" +
                "  - main\n" +
                "  - master\n";

        MojoExecutionException ex = loadExpectingError(yaml);
        assertTrue(ex.getMessage().contains("'releaseBranches' is no longer supported"), ex.getMessage());
        assertTrue(ex.getMessage().contains("SANSHAIN_GA=true"), ex.getMessage());
    }

    @Test
    public void testProvideBaseVersionIsNamedError() throws IOException {
        String yaml = "serviceName: test-client\n" +
                "provide:\n" +
                "  file: openapi.yaml\n" +
                "  baseVersion: 5\n";

        MojoExecutionException ex = loadExpectingError(yaml);
        assertTrue(ex.getMessage().contains("provide: 'baseVersion' is no longer supported"), ex.getMessage());
        assertTrue(ex.getMessage().contains("GA immutability replaced optimistic concurrency"), ex.getMessage());
    }

    @Test
    public void testProvideBranchIsNamedError() throws IOException {
        String yaml = "serviceName: test-client\n" +
                "provides:\n" +
                "  - file: openapi.yaml\n" +
                "    branch: main\n";

        MojoExecutionException ex = loadExpectingError(yaml);
        assertTrue(ex.getMessage().contains("provides[0]: 'branch' is no longer supported"), ex.getMessage());
        assertTrue(ex.getMessage().contains("info.version"), ex.getMessage());
    }

    @Test
    public void testProvideStabilityInYamlIsNamedError() throws IOException {
        String yaml = "serviceName: test-client\n" +
                "provide:\n" +
                "  file: openapi.yaml\n" +
                "  stability: ga\n";

        MojoExecutionException ex = loadExpectingError(yaml);
        assertTrue(ex.getMessage().contains("'stability' is not configured in sanshain.yaml"), ex.getMessage());
        assertTrue(ex.getMessage().contains("-Dsanshain.ga=true"), ex.getMessage());
    }

    @Test
    public void testAllViolationsAreCollectedTogether() throws IOException {
        String yaml = "serviceName: test-client\n" +
                "timeout: 120\n" +
                "releaseBranches: [main]\n" +
                "requires:\n" +
                "  - serviceName: user-service\n" +
                "    branch: feature-x\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api\n";

        MojoExecutionException ex = loadExpectingError(yaml);
        assertTrue(ex.getMessage().contains("'timeout' is no longer supported"), ex.getMessage());
        assertTrue(ex.getMessage().contains("'releaseBranches' is no longer supported"), ex.getMessage());
        assertTrue(ex.getMessage().contains("'branch' is no longer supported"), ex.getMessage());
        assertTrue(ex.getMessage().contains("missing 'version'"), ex.getMessage());
    }

    @Test
    public void testMultipleRequires() throws IOException, MojoExecutionException {
        String yaml = "sanshainUrl: https://api.sanshain.com\n" +
                "clientName: test-client\n" +
                "requires:\n" +
                "  - serviceName: service-a\n" +
                "    version: 1.0.0\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /api/a\n" +
                "  - serviceName: service-b\n" +
                "    version: 2.1.0\n" +
                "    endpoints:\n" +
                "      - method: POST\n" +
                "        path: /api/b\n";
        SanshainConfig config = load(yaml);

        assertEquals(2, config.getRequires().size());
        assertEquals("service-a", config.getRequires().get(0).getServiceName());
        assertEquals("1.0.0", config.getRequires().get(0).getVersion());
        assertEquals("service-b", config.getRequires().get(1).getServiceName());
        assertEquals("2.1.0", config.getRequires().get(1).getVersion());
    }

    @Test
    public void testSettersAndGetters() {
        SanshainConfig config = new SanshainConfig();
        config.setSanshainUrl("https://test.com");
        config.setClientName("client");
        config.setCompression(true);
        config.setInsecure(true);

        assertEquals("https://test.com", config.getSanshainUrl());
        assertEquals("client", config.getClientName());
        assertTrue(config.getCompression());
        assertTrue(config.getInsecure());

        SanshainConfig.ProvideConfig provide = new SanshainConfig.ProvideConfig();
        provide.setOpenApiFile("api.yaml");
        config.setProvide(provide);
        assertEquals("api.yaml", config.getProvide().getOpenApiFile());

        SanshainConfig.EndpointConfig ep = new SanshainConfig.EndpointConfig();
        ep.setMethod("GET");
        ep.setPath("/test");
        assertEquals("GET", ep.getMethod());
        assertEquals("/test", ep.getPath());

        SanshainConfig.RequireConfig req = new SanshainConfig.RequireConfig();
        req.setServiceName("other");
        req.setVersion("1.2.3");
        req.setOutputDirectory("out");
        req.setEndpoints(java.util.List.of(ep));
        assertEquals("other", req.getServiceName());
        assertEquals("1.2.3", req.getVersion());
        assertEquals("out", req.getOutputDirectory());
        assertEquals(1, req.getEndpoints().size());

        config.setRequires(java.util.List.of(req));
        assertEquals(1, config.getRequires().size());
    }

    @Test
    public void testCombineConfiguration() throws IOException, MojoExecutionException {
        String yaml = "sanshainUrl: https://api.sanshain.com\n" +
                "clientName: test-client\n" +
                "combine: true\n" +
                "provide:\n" +
                "  file: src/main/resources/openapi.yaml\n" +
                "  combine: false\n" +
                "provides:\n" +
                "  - file: src/main/resources/asyncapi.yaml\n" +
                "    combine: true\n";
        SanshainConfig config = load(yaml);

        assertTrue(config.getCombine());
        assertNotNull(config.getProvide());
        assertFalse(config.getProvide().getCombine());

        assertNotNull(config.getProvides());
        assertEquals(1, config.getProvides().size());
        assertTrue(config.getProvides().get(0).getCombine());

        SanshainMojoDelegate delegate = new SanshainMojoDelegate(null, null, null, false);

        // Per-item override
        assertTrue(delegate.resolveCombine(config.getProvides().get(0).getCombine(), null, config));
        assertFalse(delegate.resolveCombine(config.getProvide().getCombine(), null, config));

        // Falls back to global config
        assertTrue(delegate.resolveCombine(null, null, config));

        // Defaults to true when everything is null
        assertTrue(delegate.resolveCombine(null, null, null));
    }

    @Test
    public void testResolvePathIsRelativeToConfigDirectory() throws IOException, MojoExecutionException {
        Path confDir = Files.createDirectories(tempDir.resolve("conf"));
        Path configPath = confDir.resolve("sanshain.yaml");
        Files.writeString(configPath, "serviceName: x\n");
        SanshainConfig config = new SanshainConfig().loadConfig(configPath.toFile());

        assertEquals(confDir.resolve("specs/api.yaml").toFile().getAbsoluteFile(), config.resolvePath("specs/api.yaml"));
        File absolute = tempDir.resolve("abs/api.yaml").toFile().getAbsoluteFile();
        assertEquals(absolute, config.resolvePath(absolute.getPath()));
    }

    @Test
    public void testResolvePathWithMissingConfigUsesItsDirectory() throws MojoExecutionException {
        Path confDir = tempDir.resolve("missing");
        SanshainConfig config = new SanshainConfig().loadConfig(confDir.resolve("sanshain.yaml").toFile());
        assertEquals(confDir.resolve("out").toFile().getAbsoluteFile(), config.resolvePath("out"));
    }

    @Test
    public void testUnknownTopLevelFieldIsIgnoredAndNamed() throws IOException, MojoExecutionException {
        SanshainConfig config = load("serviceName: x\ncatalogInf: catalog-info.yaml\n");
        assertEquals(java.util.Arrays.asList("catalogInf"), config.getUnknownFields());
        assertEquals("x", config.getServiceName());
    }

    @Test
    public void testUnknownNestedFieldsAreNamedByPathInFileOrder() throws IOException, MojoExecutionException {
        SanshainConfig config = load("serviceName: x\n" +
                "provide:\n" +
                "  fiel: a.yaml\n" +
                "requires:\n" +
                "  - serviceName: users\n" +
                "    version: 1.0.0\n" +
                "    outputDirectroy: out\n" +
                "    endpoints:\n" +
                "      - method: GET\n" +
                "        path: /a\n" +
                "      - method: GET\n" +
                "        path: /b\n" +
                "      - methd: GET\n" +
                "        path: /c\n" +
                "catalogInf: c.yaml\n" +
                "provides:\n" +
                "  - file: a.yaml\n" +
                "  - file: b.yaml\n" +
                "    verison: 1.0.0\n");
        assertEquals(java.util.Arrays.asList(
                "provide.fiel",
                "requires[0].outputDirectroy",
                "requires[0].endpoints[2].methd",
                "catalogInf",
                "provides[1].verison"), config.getUnknownFields());
    }

    @Test
    public void testKnownButUnsupportedFieldsAreNotUnknown() throws IOException, MojoExecutionException {
        SanshainConfig config = load("serviceName: x\n" +
                "clientName: x\n" +
                "strict: true\n" +
                "force: true\n" +
                "catalogInfo: catalog-info.yaml\n" +
                "provides:\n" +
                "  - file: a.yaml\n" +
                "    retired: false\n" +
                "    combine: true\n");
        assertTrue(config.getUnknownFields().isEmpty(), config.getUnknownFields().toString());
        assertEquals("catalog-info.yaml", config.getCatalogInfo());
    }

    @Test
    public void testLegacyFieldStillErrorsByNameBeforeUnknownFields() throws IOException {
        MojoExecutionException ex = loadExpectingError("serviceName: x\ncatalogInf: c.yaml\ntimeout: 30\n");
        assertTrue(ex.getMessage().contains("'timeout' is no longer supported"), ex.getMessage());
    }

    @Test
    public void testFormatOpenApiWithAsyncApiIsKnownAndValid() throws IOException, MojoExecutionException {
        SanshainConfig config = load("serviceName: x\n" +
                "requires:\n" +
                "  - serviceName: events\n" +
                "    apiType: asyncapi\n" +
                "    format: openapi\n" +
                "    version: 1.0.0\n");
        assertTrue(config.getUnknownFields().isEmpty(), config.getUnknownFields().toString());
        assertEquals("openapi", config.getRequires().get(0).getFormat());
    }

    @Test
    public void testFormatWithOtherApiTypeIsRejected() throws IOException {
        MojoExecutionException ex = loadExpectingError("serviceName: x\n" +
                "requires:\n" +
                "  - serviceName: users\n" +
                "    format: openapi\n" +
                "    version: 1.0.0\n");
        assertTrue(ex.getMessage().contains("requires[0] (users): format: openapi is only valid with apiType: asyncapi"), ex.getMessage());
    }

    @Test
    public void testUnknownFormatValueIsRejected() throws IOException {
        MojoExecutionException ex = loadExpectingError("serviceName: x\n" +
                "requires:\n" +
                "  - serviceName: events\n" +
                "    apiType: asyncapi\n" +
                "    format: json-schema\n" +
                "    version: 1.0.0\n");
        assertTrue(ex.getMessage().contains("requires[0] (events): format 'json-schema' is not supported"), ex.getMessage());
        assertTrue(ex.getMessage().contains("apiType: asyncapi with format: openapi"), ex.getMessage());
    }

    private static String requireEntry(String serviceName, String extra, String... paths) {
        StringBuilder entry = new StringBuilder("  - serviceName: " + serviceName + "\n    version: 1.0.0\n" + extra
                + "    endpoints:\n");
        for (String path : paths) {
            entry.append("      - method: GET\n        path: ").append(path).append("\n");
        }
        return entry.toString();
    }

    @Test
    public void testOutputFileIsKnownAndNamesTheFile() throws IOException, MojoExecutionException {
        SanshainConfig config = load("serviceName: x\nrequires:\n"
                + requireEntry("users", "    outputFile: users.yaml\n", "/users")
                + requireEntry("orders", "    outputFile: orders-api.yml\n", "/orders", "/orders/{id}"));
        assertTrue(config.getUnknownFields().isEmpty(), config.getUnknownFields().toString());
        assertEquals("users.yaml", config.getRequires().get(0).getOutputFile());
        assertEquals("users.yaml", config.getRequires().get(0).getOutputFileName());
        assertEquals("orders-api.yml", config.getRequires().get(1).getOutputFileName());
    }

    @Test
    public void testWithoutOutputFileTheNamesStayAsBefore() throws IOException, MojoExecutionException {
        SanshainConfig config = load("serviceName: x\nrequires:\n"
                + requireEntry("users", "", "/api/v1/users")
                + requireEntry("orders", "", "/orders", "/orders/{id}")
                + requireEntry("greeter", "    apiType: grpc\n", "/a", "/b"));
        assertNull(config.getRequires().get(0).getOutputFile());
        assertEquals("users_api_v1_users_GET.yaml", config.getRequires().get(0).getOutputFileName());
        assertEquals("orders_bundle.yaml", config.getRequires().get(1).getOutputFileName());
        assertEquals("greeter_bundle.proto", config.getRequires().get(2).getOutputFileName());
    }

    @Test
    public void testOutputFileThatIsNotAPlainFileNameIsRefusedByName() throws IOException {
        String[][] cases = {
                {"sub/users.yaml", "requires[0] (users): 'outputFile' 'sub/users.yaml' is not a plain file name"},
                {"'sub\\users.yaml'", "requires[0] (users): 'outputFile' 'sub\\users.yaml' is not a plain file name"},
                {"'.'", "requires[0] (users): 'outputFile' '.' is not a file name"},
                {"'..'", "requires[0] (users): 'outputFile' '..' is not a file name"},
                {"''", "requires[0] (users): 'outputFile' is empty"},
                {"'  '", "requires[0] (users): 'outputFile' is empty"},
        };
        for (String[] c : cases) {
            MojoExecutionException ex = loadExpectingError("serviceName: x\nrequires:\n"
                    + requireEntry("users", "    outputFile: " + c[0] + "\n", "/users"));
            assertTrue(ex.getMessage().contains(c[1]), c[0] + " -> " + ex.getMessage());
            assertFalse(ex.getMessage().contains("same outputDirectory"), ex.getMessage());
        }
    }

    @Test
    public void testTwoEntriesWithTheSameOutputFileAreRefusedNamingBoth() throws IOException {
        MojoExecutionException ex = loadExpectingError("serviceName: x\nrequires:\n"
                + requireEntry("users", "    outputDirectory: gen\n    outputFile: api.yaml\n", "/users")
                + requireEntry("orders", "    outputDirectory: ./gen/\n    outputFile: api.yaml\n", "/orders"));
        assertTrue(ex.getMessage().contains("requires[1] (orders): writes api.yaml into the same outputDirectory as "
                + "requires[0] (users)"), ex.getMessage());
    }

    @Test
    public void testOutputFileAgainstAComputedNameIsRefusedNamingBoth() throws IOException {
        MojoExecutionException ex = loadExpectingError("serviceName: x\nrequires:\n"
                + requireEntry("orders", "", "/orders", "/orders/{id}")
                + requireEntry("users", "    outputFile: orders_bundle.yaml\n", "/users"));
        assertTrue(ex.getMessage().contains("requires[1] (users): writes orders_bundle.yaml into the same outputDirectory as "
                + "requires[0] (orders)"), ex.getMessage());
    }

    @Test
    public void testTheSameOutputFileInAnotherOutputDirectoryIsAccepted() throws IOException, MojoExecutionException {
        SanshainConfig config = load("serviceName: x\nrequires:\n"
                + requireEntry("users", "    outputDirectory: a\n    outputFile: api.yaml\n", "/users")
                + requireEntry("orders", "    outputDirectory: b\n    outputFile: api.yaml\n", "/orders")
                + requireEntry("billing", "    outputFile: api.yaml\n", "/invoices"));
        assertEquals(3, config.getRequires().size());
    }

    @Test
    public void testAnEntryWithoutANameToComputeIsLeftToTheGoal() throws IOException, MojoExecutionException {
        assertNull(new SanshainConfig.RequireConfig().getOutputFileName());
        SanshainConfig config = load("serviceName: x\nrequires:\n"
                + "  - serviceName: users\n    version: 1.0.0\n    endpoints:\n      - method: GET\n"
                + "  - serviceName: users\n    version: 1.0.0\n    endpoints:\n      - method: GET\n");
        assertNull(config.getRequires().get(0).getOutputFileName());
    }

    @Test
    public void testAnOutputDirectoryThatIsNoPathIsLeftToTheGoal() throws IOException, MojoExecutionException {
        // A NUL is no path on any platform; the require names it when it writes.
        SanshainConfig config = load("serviceName: x\nrequires:\n"
                + requireEntry("users", "    outputDirectory: \"a\\0b\"\n", "/users")
                + requireEntry("users", "    outputDirectory: \"a\\0b\"\n", "/users"));
        assertEquals(2, config.getRequires().size());
    }

    @Test
    public void testRequiresHashIgnoresOutputFile() throws Exception {
        assertEquals(hash(requireEntry("orders", "", "/orders")),
                hash(requireEntry("orders", "    outputFile: orders.yaml\n", "/orders")));
    }

    @Test
    public void testAutoGaIsKnownAndRead() throws IOException, MojoExecutionException {
        SanshainConfig config = load("serviceName: x\nautoGa: true\n");
        assertTrue(config.getUnknownFields().isEmpty(), config.getUnknownFields().toString());
        assertEquals(true, config.getAutoGa());
        assertNull(load("serviceName: x\n").getAutoGa());
    }

    private static final String ANNOTATIONS_YAML = "serviceName: x\n" +
            "annotations:\n" +
            "  - scope: version\n" +
            "    name: requirements\n" +
            "    value: \"http://solar.system/id-{{AREA}}/requirements/{{ID}}\"\n" +
            "  - scope: system\n" +
            "    name: jenkins\n" +
            "    value: \"https://jenkins.corp/job/payments\"\n";

    @Test
    public void testAnnotationsAreReadInFileOrder() throws IOException, MojoExecutionException {
        SanshainConfig config = load(ANNOTATIONS_YAML);
        assertTrue(config.getUnknownFields().isEmpty(), config.getUnknownFields().toString());
        assertEquals(2, config.getAnnotations().size());
        SanshainConfig.AnnotationConfig first = config.getAnnotations().get(0);
        assertEquals("version", first.getScope());
        assertEquals("requirements", first.getName());
        assertEquals("http://solar.system/id-{{AREA}}/requirements/{{ID}}", first.getValue());
        assertEquals("system", config.getAnnotations().get(1).getScope());
    }

    @Test
    public void testNoAnnotationsIsEmpty() throws IOException, MojoExecutionException {
        assertTrue(load("serviceName: x\n").getAnnotations().isEmpty());
    }

    @Test
    public void testAnnotationMissingFieldIsNamedError() throws IOException {
        MojoExecutionException ex = loadExpectingError("serviceName: x\nannotations:\n  - scope: system\n    name: jenkins\n");
        assertTrue(ex.getMessage().contains("annotations[0] (jenkins): missing 'value'"), ex.getMessage());
    }

    @Test
    public void testAnnotationWrongTypeIsNamedError() throws IOException {
        MojoExecutionException ex = loadExpectingError(
                "serviceName: x\nannotations:\n  - scope: system\n    name: build\n    value: 42\n");
        assertTrue(ex.getMessage().contains("annotations[0] (build): 'value' must be a string"), ex.getMessage());
    }

    @Test
    public void testAnnotationOtherScopeIsNamedError() throws IOException {
        MojoExecutionException ex = loadExpectingError(
                "serviceName: x\nannotations:\n  - scope: product\n    name: a\n    value: b\n");
        assertTrue(ex.getMessage().contains("annotations[0] (a): scope 'product' is not supported — use version or system"),
                ex.getMessage());
    }

    @Test
    public void testAnnotationsNotAListIsNamedError() throws IOException {
        MojoExecutionException ex = loadExpectingError("serviceName: x\nannotations: jenkins\n");
        assertTrue(ex.getMessage().contains("annotations: must be a list of entries with scope, name and value"),
                ex.getMessage());
    }

    @Test
    public void testAnnotationEntryNotAnObjectIsNamedError() throws IOException {
        MojoExecutionException ex = loadExpectingError("serviceName: x\nannotations:\n  - jenkins\n");
        assertTrue(ex.getMessage().contains("annotations[0]: must be an entry with scope, name and value"), ex.getMessage());
    }

    @Test
    public void testUnknownAnnotationFieldIsNamedByPath() throws IOException, MojoExecutionException {
        SanshainConfig config = load("serviceName: x\nannotations:\n  - scope: system\n    name: a\n    value: b\n    vlaue: c\n");
        assertEquals(java.util.Arrays.asList("annotations[0].vlaue"), config.getUnknownFields());
        assertEquals(1, config.getAnnotations().size());
    }

    @Test
    public void testDocumentThatIsOnlyNullIsRefused() throws IOException {
        // Found by ConfigFuzzTest: YAML reads each of these as null, which binds to no configuration.
        for (String yaml : new String[] {"~\n", "null\n", "!"}) {
            MojoExecutionException e = loadExpectingError(yaml);
            assertTrue(e.getMessage().startsWith("Failed to load configuration from "), e.getMessage());
        }
    }

    private static final String VECTOR_HASH = "9ec074b7c58fcb5bf4dae1e12d285a617adf3310785b31d33ac4e0820afa35ca";

    private String hash(String requires) throws IOException, MojoExecutionException {
        return load("serviceName: shop\nrequires:\n" + requires).getRequiresHash();
    }

    @Test
    public void testRequiresHashMatchesTheSharedTestVector() throws Exception {
        assertEquals(VECTOR_HASH, hash(
                "  - serviceName: orders\n    version: 2.5.0\n    endpoints: [{ method: GET, path: /orders }]\n"
                + "  - serviceName: billing\n    version: 1.0.0\n    endpoints: [{ method: POST, path: /invoices }]\n"));
    }

    @Test
    public void testRequiresHashIgnoresOrderOutputFormatRepeatsAndApiTypeSpelling() throws Exception {
        assertEquals(VECTOR_HASH, hash(
                "  - serviceName: billing\n    apiType: OpenAPI\n    version: 1.0.0\n    outputDirectory: gen\n"
                + "    endpoints: [{ method: post, path: /invoices }, { method: POST, path: /invoices }]\n"
                + "  - serviceName: orders\n    apiType: openapi\n    version: 2.5.0\n"
                + "    endpoints: [{ method: get, path: /orders }]\n"));
    }

    @Test
    public void testRequiresHashChangesWithAPinOrAnEndpoint() throws Exception {
        String base = "  - serviceName: orders\n    version: 2.5.0\n    endpoints: [{ method: GET, path: /orders }]\n";
        String pin = "  - serviceName: orders\n    version: 2.6.0\n    endpoints: [{ method: GET, path: /orders }]\n";
        String endpoint = "  - serviceName: orders\n    version: 2.5.0\n    endpoints: [{ method: GET, path: /order }]\n";
        assertNotEquals(hash(base), hash(pin));
        assertNotEquals(hash(base), hash(endpoint));
        assertTrue(hash(base).matches("[0-9a-f]{64}"), hash(base));
    }

    @Test
    public void testRequiresHashSpellsGrpcAsProtoAndKeepsTheMethodOfOtherTypes() throws Exception {
        String grpc = "  - serviceName: pay\n    apiType: grpc\n    version: 1.0.0\n"
                + "    endpoints: [{ method: Charge, path: pay.v1.Payments }]\n";
        String proto = "  - serviceName: pay\n    apiType: proto\n    version: 1.0.0\n"
                + "    endpoints: [{ method: Charge, path: pay.v1.Payments }]\n";
        String upper = "  - serviceName: pay\n    apiType: proto\n    version: 1.0.0\n"
                + "    endpoints: [{ method: CHARGE, path: pay.v1.Payments }]\n";
        assertEquals(hash(grpc), hash(proto));
        assertNotEquals(hash(proto), hash(upper));
    }

    @Test
    public void testRequiresHashComparesLinesAsUtf8Bytes() throws Exception {
        // U+FF5E sorts after U+1F600 by UTF-16 units but before it by UTF-8 bytes; the hash is the
        // one of the byte order either way the entries are written.
        String a = "  - serviceName: \"\uFF5E\"\n    version: 1.0.0\n    endpoints: [{ method: GET, path: /a }]\n";
        String b = "  - serviceName: \"\uD83D\uDE00\"\n    version: 1.0.0\n    endpoints: [{ method: GET, path: /a }]\n";
        assertEquals(hash(a + b), hash(b + a));
        String lines = "\uFF5E\topenapi\t1.0.0\tGET\t/a\n\uD83D\uDE00\topenapi\t1.0.0\tGET\t/a\n";
        assertEquals(sha256(lines), hash(b + a));
    }

    private static String sha256(String text) throws java.security.NoSuchAlgorithmException {
        byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder();
        for (byte b : digest) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }

    @Test
    public void testRequiresHashSkipsEmptyEntries() {
        SanshainConfig.EndpointConfig endpoint = new SanshainConfig.EndpointConfig();
        endpoint.setMethod("GET");
        endpoint.setPath("/orders");
        SanshainConfig.RequireConfig orders = new SanshainConfig.RequireConfig();
        orders.setServiceName("orders");
        orders.setVersion("2.5.0");
        orders.setEndpoints(java.util.Arrays.asList(null, endpoint));
        SanshainConfig.RequireConfig empty = new SanshainConfig.RequireConfig();
        SanshainConfig config = new SanshainConfig();
        config.setRequires(java.util.Arrays.asList(null, empty, orders));
        String withEmptyEntries = config.getRequiresHash();

        orders.setEndpoints(java.util.Collections.singletonList(endpoint));
        config.setRequires(java.util.Collections.singletonList(orders));
        assertEquals(config.getRequiresHash(), withEmptyEntries);
    }

    @Test
    public void testRequiresHashIsNullWithoutEndpoints() throws Exception {
        assertNull(load("serviceName: shop\n").getRequiresHash());
        assertNull(hash("  - serviceName: orders\n    version: 2.5.0\n"));
    }
}
