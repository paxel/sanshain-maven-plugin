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
import java.util.List;
import java.util.Optional;
import java.util.Properties;

/**
 * Goal which pushes this system's Backstage {@code catalog-info.yaml} (the {@code catalogInfo}
 * path in sanshain.yaml) to {@code PUT /catalog/<serviceName>}, so the network graph can show the
 * peripheral resources it depends on. Needs Sanshain Service 2.4.0 or later.
 */
@Mojo(name = "catalog", defaultPhase = LifecyclePhase.INITIALIZE, requiresProject = false)
public class CatalogMojo extends AbstractMojo {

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

    /** Read and check the catalogInfo file locally, but push nothing. */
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

    @Parameter(defaultValue = "${settings}", readonly = true)
    private Settings settings;

    @Parameter(property = "sanshain.service.name")
    private String serviceName;

    @Parameter(property = "sanshain.bestEffort")
    private Boolean bestEffort;

    /**
     * Declares this build as the trunk stream's: the periphery updates the main graph as well as
     * the dev graph. Also settable via {@code SANSHAIN_TRUNK=true}.
     */
    @Parameter(property = "sanshain.trunk")
    private Boolean trunk;

    /**
     * A sanshain-branch build: Sanshain Service 2.20.0 keeps the periphery and the context of the
     * push in that sanshain-branch instead of the present day. Also settable via
     * {@code SANSHAIN_TAG}. Trunk and tag together behave as on the other goals (recorded in
     * neither, with a warning; strict fails).
     */
    @Parameter(property = "sanshain.tag")
    private String tag;

    /**
     * The Maven user properties ({@code -DNAME=value}): the values of the {@code {{NAME}}}
     * placeholders in the annotations of sanshain.yaml, before {@code SANSHAIN_SET_NAME}.
     */
    @Parameter(defaultValue = "${session.userProperties}", readonly = true)
    private Properties userProperties;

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
        SanshainMojoDelegate delegate = new SanshainMojoDelegate(getLog(), settings, serverId, strict);

        if (skip) {
            getLog().info("Skipping sanshain:catalog (sanshain.skip=true)");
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
        SanshainStream stream = delegate.resolveStream(trunk, tag);
        SanshainAnnotations annotations = delegate.resolveAnnotations(config, userProperties);

        if (resolvedServiceName == null) {
            delegate.abort("serviceName is required (either in pom.xml or sanshain.yaml)", resolvedBestEffort, config);
            return;
        }

        // In an existing sanshain.yaml only the missing catalogInfo itself is strict's business;
        // best-effort covers failed calls, not this configuration check. Without the file the
        // goal lacks what only the file can give, which fails unless best effort skips it.
        if (config.getCatalogInfo() == null) {
            if (config.getMissingFile() != null) {
                delegate.abort("No catalogInfo configured.", resolvedBestEffort, config);
                return;
            }
            if (delegate.isStrict()) {
                throw new MojoExecutionException("strict: sanshain.yaml has no catalogInfo");
            }
            getLog().warn("No catalogInfo in sanshain.yaml - skipping catalog.");
            return;
        }

        if (resolvedToken == null) {
            getLog().warn("No authentication token configured. Requests will be unauthenticated.");
        }
        getLog().debug("Resolved sanshainUrl: " + resolvedUrl);
        getLog().debug("Resolved serviceName: " + resolvedServiceName);
        getLog().debug("Resolved compression: " + resolvedCompression);
        getLog().debug("Resolved insecure: " + resolvedInsecure);
        getLog().debug("Resolved token: " + (resolvedToken != null ? "[set]" : "[not set]"));
        getLog().debug("Best effort: " + resolvedBestEffort);
        getLog().debug("Resolved stream: " + stream);
        getLog().debug("Resolved " + annotations);
        getLog().debug("Dry run: " + dryRun);

        try {
            File catalogFile = config.resolvePath(config.getCatalogInfo());
            String content;
            try {
                content = Files.readString(catalogFile.toPath());
            } catch (IOException e) {
                throw new MojoExecutionException("Cannot read catalogInfo file " + catalogFile.getAbsolutePath()
                        + ": " + e.getMessage(), e);
            }

            if (dryRun) {
                getLog().info("Dry run - catalog not pushed: " + catalogFile.getAbsolutePath());
                return;
            }

            getLog().info("Pushing catalog for " + resolvedServiceName + ": " + catalogFile.getAbsolutePath());
            SanshainHttpClient client = new SanshainHttpClient(getLog(), resolvedInsecure);
            CatalogResponse response;
            try {
                response = client.putCatalog(resolvedUrl, resolvedToken, resolvedServiceName, content,
                        resolvedCompression, stream.isTrunk(), stream.getTag(), annotations);
            } catch (MojoExecutionException e) {
                delegate.failOnWarnings(client.takeWarnings(), e);
                throw e;
            }

            List<String> warnings = client.takeWarnings();
            // The header names the reason; a service sending none still warns.
            if (!response.isRecorded() && warnings.isEmpty()) {
                String warning = "Sanshain did not record " + catalogFile.getAbsolutePath();
                getLog().warn(warning);
                warnings.add(warning);
            }
            delegate.failOnWarnings(warnings, null);
            if (!response.isRecorded()) {
                return;
            }

            getLog().info(response.toSummary());
            for (String resource : response.getResources()) {
                getLog().info("  " + resource);
            }
        } catch (MojoExecutionException | MojoFailureException | RuntimeException e) {
            delegate.handleException(e, resolvedBestEffort);
        }
    }
}
