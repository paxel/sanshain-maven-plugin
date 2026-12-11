package com.sanshain.maven;

import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugins.annotations.Mojo;
import org.apache.maven.plugins.annotations.Parameter;
import org.apache.maven.settings.Settings;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Prints the compatibility report of every spec a provide would send, without providing
 * (sanmvn-1015): whether Sanshain Service 2.22.0 would accept it under the declared stability,
 * what breaks against its baseline, and how to avoid it. Fails the build when a spec would be
 * refused, after every spec was reported.
 */
@Mojo(name = "compatibility", requiresProject = false)
public class CompatibilityMojo extends AbstractMojo {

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

    /**
     * Fail on unknown sanshain.yaml fields, on a build declaring both trunk and a tag, and on any
     * warning Sanshain sends with a response. Unset, the {@code strict} field of sanshain.yaml
     * decides; set (true or false), it wins.
     */
    @Parameter(property = "sanshain.strict")
    private Boolean strict;

    @Parameter(property = "sanshain.insecure")
    private Boolean insecure;

    @Parameter(property = "sanshain.combine")
    private Boolean combine;

    @Parameter(defaultValue = "${settings}", readonly = true)
    private Settings settings;

    @Parameter(property = "sanshain.openapi.file")
    private File openApiFile;

    @Parameter(property = "sanshain.service.name")
    private String serviceName;

    /**
     * Best effort, as for a provide: a refused spec, a failed call or a missing file is a warning
     * and the build stays green. Unset, {@code SANSHAIN_BEST_EFFORT} decides, then
     * {@code bestEffort} in sanshain.yaml.
     */
    @Parameter(property = "sanshain.bestEffort")
    private Boolean bestEffort;

    /** The stability to check against, as for a provide: true checks as {@code ga}. */
    @Parameter(property = "sanshain.ga")
    private Boolean ga;

    /** Declares this build as the trunk stream's, as for a provide; decides {@code autoGa}. */
    @Parameter(property = "sanshain.trunk")
    private Boolean trunk;

    /** Declares this build as a named sanshain-branch's, as for a provide; decides {@code autoGa}. */
    @Parameter(property = "sanshain.tag")
    private String tag;

    /** One spec a provide of this configuration would send. */
    private static final class Spec {
        final File file;
        final String apiType;
        final boolean combine;

        Spec(File file, String apiType, boolean combine) {
            this.file = file;
            this.apiType = apiType;
            this.combine = combine;
        }
    }

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (baseDir == null) {
            baseDir = new File(".");
        }
        if (configFile == null) {
            configFile = new File(baseDir, "sanshain.yaml");
        }
        if (openApiFile == null) {
            openApiFile = new File(new File(baseDir, "target"), "openapi.yaml");
        }
        if (skip) {
            getLog().info("Skipping sanshain:compatibility (sanshain.skip=true)");
            return;
        }
        SanshainMojoDelegate delegate = new SanshainMojoDelegate(getLog(), settings, serverId, strict);
        Optional<SanshainConfig> loaded = delegate.loadConfig(configFile, bestEffort);
        if (loaded.isEmpty()) {
            return;
        }
        SanshainConfig config = loaded.get();
        boolean resolvedBestEffort = delegate.resolveBestEffort(bestEffort, config);
        String url = delegate.resolveUrl(sanshainUrl, config);
        String resolvedToken = delegate.resolveToken(token);
        String producer = delegate.resolveServiceName(serviceName, config);
        if (producer == null) {
            stop("serviceName is required (either in pom.xml or sanshain.yaml)", resolvedBestEffort);
            return;
        }
        String stability = delegate.resolveStability(ga, delegate.resolveStream(trunk, tag), config);
        boolean defaultCombine = delegate.resolveCombine(combine, config);

        List<Spec> specs = specs(config, delegate, defaultCombine);
        if (specs.isEmpty() && retiresAnything(config)) {
            getLog().info("Sanshain: every provide of sanshain.yaml is retired; nothing to check.");
            return;
        }
        if (specs.isEmpty()) {
            stop("No specification files found to check. Configure provide in sanshain.yaml.", resolvedBestEffort);
            return;
        }

        SanshainHttpClient client = new SanshainHttpClient(getLog(), delegate.resolveInsecure(insecure, config));
        List<String> refused = new ArrayList<>();
        for (Spec spec : specs) {
            CompatibilityReport report;
            try {
                String type = canonicalType(spec.apiType);
                String content = read(spec);
                getLog().info("Checking " + spec.file.getName() + ": " + producer + " (" + type + ", stability: "
                        + stability + ")");
                report = delegate.checked(client, () -> client.postCompatibilityReport(url, resolvedToken,
                        producer, type, content, stability));
            } catch (IOException | MojoExecutionException | RuntimeException e) {
                delegate.handleException(e, resolvedBestEffort);
                continue;
            }
            if (report == null) {
                getLog().warn(SanshainHttpClient.noCompatibilityReport(url));
                return;
            }
            for (String line : report.lines(spec.file.getName())) {
                if (report.isAccepted()) {
                    getLog().info(line);
                } else {
                    getLog().error(line);
                }
            }
            if (!report.isAccepted()) {
                refused.add(spec.file.getName());
            }
        }
        if (!refused.isEmpty()) {
            String message = "Sanshain would refuse " + String.join(", ", refused)
                    + "; see the compatibility report above.";
            if (resolvedBestEffort) {
                getLog().warn(message + " (best effort)");
                return;
            }
            throw new MojoFailureException(message);
        }
    }

    /** Stops the goal: a warning under best effort, else the failure. */
    private void stop(String message, boolean bestEffort) throws MojoExecutionException {
        if (bestEffort) {
            getLog().warn("Sanshain goal skipped (best effort): " + message);
            return;
        }
        throw new MojoExecutionException(message);
    }

    /** The specs a provide would send, in the order it sends them; retired entries send none. */
    private List<Spec> specs(SanshainConfig config, SanshainMojoDelegate delegate, boolean defaultCombine) {
        List<Spec> specs = new ArrayList<>();
        if (config.getProvides() != null) {
            for (SanshainConfig.ProvideConfig p : config.getProvides()) {
                if (!p.isRetired() && p.getFile() != null) {
                    specs.add(new Spec(config.resolvePath(p.getFile()), p.getApiType(),
                            delegate.resolveCombine(p.getCombine(), defaultCombine, config)));
                }
            }
        }
        SanshainConfig.ProvideConfig p = config.getProvide();
        if (p != null && !p.isRetired()) {
            boolean itemCombine = delegate.resolveCombine(p.getCombine(), defaultCombine, config);
            if (p.getFile() != null) {
                specs.add(new Spec(config.resolvePath(p.getFile()), p.getApiType(), itemCombine));
            }
            if (p.getOpenApiFile() != null) {
                specs.add(new Spec(config.resolvePath(p.getOpenApiFile()), "openapi", itemCombine));
            }
            if (p.getAsyncApiFile() != null) {
                specs.add(new Spec(config.resolvePath(p.getAsyncApiFile()), "asyncapi", itemCombine));
            }
            if (p.getProtoFile() != null) {
                specs.add(new Spec(config.resolvePath(p.getProtoFile()), "proto", itemCombine));
            }
        }
        if (specs.isEmpty() && !retiresAnything(config) && openApiFile != null && openApiFile.exists()) {
            specs.add(new Spec(openApiFile, "openapi", defaultCombine));
        }
        return specs;
    }

    /** Whether sanshain.yaml retires a family: a provide counts that as done, without a default spec. */
    private static boolean retiresAnything(SanshainConfig config) {
        if (config.getProvide() != null && config.getProvide().isRetired()) {
            return true;
        }
        if (config.getProvides() != null) {
            for (SanshainConfig.ProvideConfig p : config.getProvides()) {
                if (p.isRetired()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String canonicalType(String apiType) throws MojoExecutionException {
        String type = apiType == null ? "openapi" : apiType.toLowerCase(Locale.ROOT);
        switch (type) {
            case "openapi":
            case "asyncapi":
            case "proto":
                return type;
            case "grpc":
                return "proto";
            default:
                throw new MojoExecutionException("Unsupported apiType: " + apiType);
        }
    }

    private String read(Spec spec) throws MojoExecutionException {
        if (!spec.file.exists()) {
            throw new MojoExecutionException("Specification file does not exist: " + spec.file.getAbsolutePath());
        }
        try {
            if (spec.combine) {
                getLog().info("Combining multi-file specification: " + spec.file.getAbsolutePath());
                return new SpecCombiner().combine(spec.file, canonicalType(spec.apiType));
            }
            return Files.readString(spec.file.toPath(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new MojoExecutionException("Cannot read " + spec.file.getAbsolutePath() + ": " + e.getMessage(), e);
        }
    }
}
