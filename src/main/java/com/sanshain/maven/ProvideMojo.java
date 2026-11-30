package com.sanshain.maven;

import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.LifecyclePhase;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.settings.Settings;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Optional;
import java.util.Properties;

/**
 * Goal which provides an API specification to the Sanshain service under its declared stability.
 * The version of the Provide is read from the spec file itself ({@code info.version}, or a
 * {@code // sanshain-version:} comment for proto).
 */
@Mojo(name = "provide", defaultPhase = LifecyclePhase.INITIALIZE, requiresProject = false)
public class ProvideMojo extends AbstractMojo {

    @Parameter(defaultValue = "${project.basedir}", readonly = true)
    private File baseDir;

    @Parameter(property = "configFile")
    private File configFile;

    @Parameter(property = "sanshain.url")
    private String sanshainUrl;

    @Parameter(property = "sanshain.token")
    private String token;

    @Parameter(property = "sanshain.serverId", defaultValue = "sanshain")
    private String serverId;

    @Parameter(property = "sanshain.skip", defaultValue = "false")
    private boolean skip;

    @Parameter(property = "sanshain.dry.run", defaultValue = "false")
    private boolean dryRun;

    /**
     * Fail on missing configuration, on unknown sanshain.yaml fields, on a build declaring both
     * trunk and a tag, and on any warning Sanshain sends with a response. Unset, the
     * {@code strict} field of sanshain.yaml decides; set (true or false), it wins.
     */
    @Parameter(property = "sanshain.strict")
    private Boolean strict;

    @Parameter(property = "sanshain.insecure")
    private Boolean insecure;

    @Parameter(property = "sanshain.compression")
    private Boolean compression;

    @Parameter(property = "sanshain.combine")
    private Boolean combine;

    @Parameter(defaultValue = "${settings}", readonly = true)
    private Settings settings;

    @Parameter(property = "sanshain.openapi.file")
    private File openApiFile;

    @Parameter(property = "sanshain.service.name")
    private String serviceName;

    @Parameter(property = "sanshain.provide.skip", defaultValue = "false")
    private boolean skipProvide;

    @Parameter(property = "sanshain.bestEffort")
    private Boolean bestEffort;

    /**
     * The explicit GA switch: true provides as {@code ga}, false as {@code snapshot}, whatever
     * {@code SANSHAIN_GA} or {@code autoGa} say. Unset, {@code SANSHAIN_GA} decides, then
     * {@code autoGa} with a declared stream, then {@code snapshot}.
     */
    @Parameter(property = "sanshain.ga")
    private Boolean ga;

    /**
     * Declares this build as the trunk stream's: its versions and pins maintain the main graph.
     * Set by trunk CI, not committed to sanshain.yaml. Also settable via {@code SANSHAIN_TRUNK=true}.
     */
    @Parameter(property = "sanshain.trunk")
    private Boolean trunk;

    /**
     * Declares this build as a named sanshain-branch's — a release or hotfix pipeline updating
     * that graph instead of trunk. Also settable via {@code SANSHAIN_TAG}. Mutually exclusive
     * with {@link #trunk} (both: recorded in neither, with a warning). An unknown branch is not
     * an error: Sanshain warns and records the build in no release graph.
     */
    @Parameter(property = "sanshain.tag")
    private String tag;

    /**
     * The origin of this build, stored with the version and shown as "why": where the build ran.
     * Defaults to the runner's own variable on GitHub Actions, GitLab CI and Jenkins; also
     * settable via {@code SANSHAIN_BUILD_URL}.
     */
    @Parameter(property = "sanshain.buildUrl")
    private String buildUrl;

    /**
     * The pull or merge request behind this build. Defaults to the runner's own variable; also
     * settable via {@code SANSHAIN_CHANGE_URL}.
     */
    @Parameter(property = "sanshain.changeUrl")
    private String changeUrl;

    /** The ticket ids this build closes, comma-separated. Also settable via {@code SANSHAIN_TICKETS}. */
    @Parameter(property = "sanshain.tickets")
    private String tickets;

    /** One line of intent, at most 200 characters. Also settable via {@code SANSHAIN_NOTE}. */
    @Parameter(property = "sanshain.note")
    private String note;

    /**
     * The git branch this build was built from. Also settable via {@code SANSHAIN_BRANCH};
     * defaults to the runner's variable on GitHub Actions, GitLab CI and Jenkins, and at last to
     * the git {@code HEAD} of the repository the project directory is in.
     */
    @Parameter(property = "sanshain.branch")
    private String branch;

    /**
     * The Maven user properties ({@code -DNAME=value}): the values of the {@code {{NAME}}}
     * placeholders in the annotations of sanshain.yaml, before {@code SANSHAIN_SET_NAME}.
     */
    @Parameter(defaultValue = "${session.userProperties}", readonly = true)
    private Properties userProperties;

    /** Set in {@link #execute()}; read by the provide helpers, like {@code baseDir}. */
    private SanshainMojoDelegate delegate;

    /** Resolved once in {@link #execute()}; the stability declared on every Provide of this run. */
    private String stability;

    /** Resolved once in {@link #execute()}; the graph every call of this run speaks for. */
    private SanshainStream stream;

    /** Resolved once in {@link #execute()}; what this build says about why. */
    private SanshainOrigin origin;

    /** Resolved once in {@link #execute()}; the filled annotations every provide of this run sends. */
    private SanshainAnnotations annotations;

    private void initDefaults() {
        if (baseDir == null) {
            baseDir = new File(".");
        }
        if (configFile == null) {
            configFile = new File(baseDir, "sanshain.yaml");
        }
    }

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        initDefaults();
        delegate = new SanshainMojoDelegate(getLog(), settings, serverId, strict);

        if (openApiFile == null) {
            openApiFile = new File(new File(baseDir, "target"), "openapi.yaml");
        }

        if (skip || skipProvide) {
            getLog().info("Skipping sanshain:provide (" + (skipProvide ? "sanshain.provide.skip" : "sanshain.skip") + "=true)");
            return;
        }

        getLog().debug("Sanshain Maven Plugin v" + getClass().getPackage().getImplementationVersion());
        getLog().debug("Config file: " + configFile.getAbsolutePath() + " (exists: " + configFile.exists() + ")");

        // A broken sanshain.yaml fails; best effort from the property or the variable skips.
        Optional<SanshainConfig> loaded = delegate.loadConfig(configFile, bestEffort);
        if (loaded.isEmpty()) {
            return;
        }
        SanshainConfig config = loaded.get();
        boolean resolvedBestEffort = delegate.resolveBestEffort(bestEffort, config);

        String resolvedUrl = delegate.resolveUrl(sanshainUrl, config);
        String resolvedServiceName = delegate.resolveServiceName(serviceName, config);
        String resolvedToken = delegate.resolveToken(token);
        boolean resolvedCompression = delegate.resolveCompression(compression, config);
        boolean resolvedInsecure = delegate.resolveInsecure(insecure, config);
        boolean resolvedCombine = delegate.resolveCombine(combine, config);
        // The stream first: autoGa makes a provide GA on a build that declares one.
        stream = delegate.resolveStream(trunk, tag);
        stability = delegate.resolveStability(ga, stream, config);
        origin = delegate.resolveOrigin(buildUrl, changeUrl, tickets, note, branch, baseDir);
        annotations = delegate.resolveAnnotations(config, userProperties);

        if (resolvedToken == null) {
            getLog().warn("No authentication token configured. Requests will be unauthenticated.");
        }

        if (resolvedServiceName == null) {
            delegate.abort("serviceName is required (either in pom.xml or sanshain.yaml)", resolvedBestEffort, config);
            return;
        }

        logResolvedValues(resolvedUrl, resolvedServiceName, resolvedCompression, resolvedInsecure, resolvedToken, resolvedBestEffort, resolvedCombine);

        SanshainHttpClient client = new SanshainHttpClient(getLog(), resolvedInsecure);

        if (dryRun) {
            getLog().info("Dry-run mode enabled — spec will be validated but not stored.");
        }

        processProvides(config, client, resolvedUrl, resolvedToken, resolvedServiceName, resolvedCompression, resolvedCombine, resolvedBestEffort);
    }

    /** One provide or retire of this run; best effort applies to each on its own. */
    @FunctionalInterface
    private interface ProvideStep {
        void run() throws IOException, MojoExecutionException, MojoFailureException;
    }

    /**
     * Runs one entry. Under best effort its failure is a warning and the next entry still runs,
     * as require does per entry; without best effort the first failure stops the goal.
     */
    private void each(boolean bestEffort, ProvideStep step) throws MojoExecutionException, MojoFailureException {
        try {
            step.run();
        } catch (IOException | MojoExecutionException | MojoFailureException | RuntimeException e) {
            delegate.handleException(e, bestEffort);
        }
    }

    private void logResolvedValues(String url, String name, boolean comp, boolean ins, String tok, boolean be, boolean comb) {
        getLog().debug("Resolved sanshainUrl: " + url);
        getLog().debug("Resolved serviceName: " + name);
        getLog().debug("Resolved compression: " + comp);
        getLog().debug("Resolved insecure: " + ins);
        getLog().debug("Resolved token: " + (tok != null ? "[set]" : "[not set]"));
        getLog().debug("Best effort: " + be);
        getLog().debug("Resolved combine: " + comb);
        getLog().debug("Resolved stability: " + stability);
        getLog().debug("Resolved stream: " + stream);
        getLog().debug("Resolved " + origin);
        getLog().debug("Resolved " + annotations);
    }

    private void processProvides(SanshainConfig config, SanshainHttpClient client, String url, String token, String serviceName, boolean compression, boolean defaultCombine, boolean bestEffort) throws MojoExecutionException, MojoFailureException {
        boolean providedAnything = false;

        // Handle 'provides' list
        if (config.getProvides() != null && !config.getProvides().isEmpty()) {
            for (SanshainConfig.ProvideConfig p : config.getProvides()) {
                if (p.isRetired()) {
                    each(bestEffort, () -> retireFamily(client, url, token, serviceName, p.getApiType(), compression));
                    providedAnything = true;
                } else if (p.getFile() != null) {
                    boolean itemCombine = delegate.resolveCombine(p.getCombine(), defaultCombine, config);
                    each(bestEffort, () -> provideFile(client, url, token, serviceName, config.resolvePath(p.getFile()), p.getApiType(), compression, itemCombine, dryRun));
                    providedAnything = true;
                }
            }
        }

        // Handle single 'provide'
        if (config.getProvide() != null) {
            SanshainConfig.ProvideConfig p = config.getProvide();
            if (p.isRetired()) {
                each(bestEffort, () -> retireFamily(client, url, token, serviceName, p.getApiType(), compression));
                providedAnything = true;
            } else if (p.getFile() != null || p.getOpenApiFile() != null || p.getAsyncApiFile() != null || p.getProtoFile() != null) {
                boolean itemCombine = delegate.resolveCombine(p.getCombine(), defaultCombine, config);
                provideSingleConfig(client, url, token, serviceName, config, p, compression, itemCombine, bestEffort);
                providedAnything = true;
            }
        }

        // Fallback to default openApiFile
        if (!providedAnything && openApiFile != null && openApiFile.exists()) {
            each(bestEffort, () -> provideFile(client, url, token, serviceName, openApiFile, "openapi", compression, defaultCombine, dryRun));
            providedAnything = true;
        }

        if (!providedAnything) {
            String message = config.getMissingFile() != null && openApiFile != null
                    ? "No specification file to provide: " + openApiFile.getPath() + " does not exist."
                    : "No specification files found to provide. Configure provide in sanshain.yaml.";
            delegate.abort(message, bestEffort, config);
        }
    }

    private void provideSingleConfig(SanshainHttpClient client, String url, String token, String serviceName, SanshainConfig config, SanshainConfig.ProvideConfig p, boolean compression, boolean combine, boolean bestEffort) throws MojoExecutionException, MojoFailureException {
        if (p.getFile() != null) {
            each(bestEffort, () -> provideFile(client, url, token, serviceName, config.resolvePath(p.getFile()), p.getApiType(), compression, combine, dryRun));
        }
        if (p.getOpenApiFile() != null) {
            each(bestEffort, () -> provideFile(client, url, token, serviceName, config.resolvePath(p.getOpenApiFile()), "openapi", compression, combine, dryRun));
        }
        if (p.getAsyncApiFile() != null) {
            each(bestEffort, () -> provideFile(client, url, token, serviceName, config.resolvePath(p.getAsyncApiFile()), "asyncapi", compression, combine, dryRun));
        }
        if (p.getProtoFile() != null) {
            each(bestEffort, () -> provideFile(client, url, token, serviceName, config.resolvePath(p.getProtoFile()), "proto", compression, combine, dryRun));
        }
    }

    private void provideFile(SanshainHttpClient client, String url, String token, String serviceName, File file, String apiType, boolean compression, boolean combine, boolean dryRun) throws IOException, MojoExecutionException, MojoFailureException {
        if (!file.exists()) {
            throw new MojoExecutionException("Specification file does not exist: " + file.getAbsolutePath());
        }

        String content;
        if (combine) {
            getLog().info("Combining multi-file specification: " + file.getAbsolutePath());
            content = new SpecCombiner().combine(file, apiType);
        } else {
            content = Files.readString(file.toPath());
        }

        String type;
        if (apiType == null || apiType.equalsIgnoreCase("openapi")) {
            type = "openapi";
            getLog().info("Providing OpenAPI: " + serviceName + " (stability: " + stability + ")");
        } else if (apiType.equalsIgnoreCase("asyncapi")) {
            type = "asyncapi";
            getLog().info("Providing AsyncAPI: " + serviceName + " (stability: " + stability + ")");
        } else if (apiType.equalsIgnoreCase("proto") || apiType.equalsIgnoreCase("grpc")) {
            type = "proto";
            getLog().info("Providing Protocol Buffers: " + serviceName + " (stability: " + stability + ")");
        } else {
            throw new MojoExecutionException("Unsupported apiType: " + apiType);
        }

        ProvideResponse response = delegate.checked(client, () -> client.postProvide(url, token, serviceName,
                content, stability, compression, dryRun, type, file.getName(), stream, origin, annotations));

        if (response != null) {
            reportHarvestedSubscriptions(response);
        }
    }

    /**
     * Surfaces the {@code subscribe} operations Sanshain harvested from an AsyncAPI
     * document. Without this the feature is invisible: the server accepts the
     * provide and records the consumer edges either way, so a subscription that
     * expects a field no contract guarantees would only ever be discovered later,
     * on the GA provide that refuses it.
     *
     * <p>Advisories never fail the build. The server already answers 409 for a GA
     * provide whose expectation is unsatisfiable; failing here as well would
     * punish the snapshot build that is telling you about it in time to fix it.
     */
    private void reportHarvestedSubscriptions(ProvideResponse response) {
        if (response.getHarvestedSubscriptions().isEmpty()) {
            return;
        }
        for (ProvideResponse.HarvestedSubscription sub : response.getHarvestedSubscriptions()) {
            if (sub.isAdvisory()) {
                getLog().warn("Subscription: " + sub.describe());
            } else {
                getLog().info("Subscription: " + sub.describe());
            }
        }
    }

    /**
     * Declares that this project no longer provides an API family, because its
     * {@code sanshain.yaml} entry says {@code retired: true}.
     */
    private void retireFamily(SanshainHttpClient client, String url, String token, String serviceName,
                              String apiType, boolean compression)
            throws IOException, MojoExecutionException, MojoFailureException {
        String type = apiType == null ? "openapi" : apiType.toLowerCase(java.util.Locale.ROOT);
        if (!type.equals("openapi") && !type.equals("asyncapi") && !type.equals("proto") && !type.equals("grpc")) {
            throw new MojoExecutionException("Unsupported apiType: " + apiType);
        }

        getLog().info("Retiring " + type + " for " + serviceName
                + (dryRun ? " (dry run — checking permission only)" : ""));
        RetiredProtocol result = delegate.checked(client,
                () -> client.postRetire(url, token, serviceName, compression, dryRun, type));
        if (dryRun) {
            getLog().info("✓ Retire would be permitted. Nothing was retired.");
        } else if (result != null) {
            getLog().info(result.toSummary());
        } else {
            getLog().info("✓ Family retired.");
        }
    }
}
