package com.sanshain.maven;

import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.plugin.MojoFailureException;
import org.apache.maven.plugin.logging.Log;
import org.apache.maven.settings.Server;
import org.apache.maven.settings.Settings;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.stream.Collectors;

/**
 * Shared logic for Sanshain Mojos using composition. Centralizes the resolution of URL, token,
 * service name, compression, combine, best-effort, and stability so both Mojos behave the same.
 */
public class SanshainMojoDelegate {

    private final Log log;
    private final Settings settings;
    private final String serverId;
    /** The {@code sanshain.strict} property, or null if the build did not set it. */
    private final Boolean strictProperty;
    /** The resolved strict mode: the property if set, else sanshain.yaml's {@code strict}, else off. */
    private boolean strict;
    private Map<String, String> environmentVariables = System.getenv();
    private Properties systemProperties = System.getProperties();

    public SanshainMojoDelegate(Log log, Settings settings, String serverId, Boolean strict) {
        this.log = log;
        this.settings = settings;
        this.serverId = serverId != null ? serverId : "sanshain";
        this.strictProperty = strict;
        this.strict = strict != null && strict;
    }

    /**
     * Resolves strict mode once sanshain.yaml is read: an explicitly set {@code sanshain.strict}
     * (true or false) wins; otherwise the yaml {@code strict} field decides; otherwise off.
     *
     * @param config the loaded configuration
     */
    public void resolveStrict(SanshainConfig config) {
        if (strictProperty == null && config != null && config.getStrict() != null) {
            strict = config.getStrict();
        }
    }

    /**
     * Whether this execution runs in strict mode (see {@link #resolveStrict(SanshainConfig)}).
     * @return true if strict
     */
    public boolean isStrict() {
        return strict;
    }

    /**
     * Reads a {@code SANSHAIN_*} environment switch the same way in every Sanshain client:
     * trimmed, case-insensitive {@code true} or {@code 1} means on; anything else, or unset, is off.
     *
     * @param value the raw environment value, or null if unset
     * @return true if the switch is on
     */
    static boolean isSwitchOn(String value) {
        if (value == null) return false;
        String v = value.trim();
        return v.equalsIgnoreCase("true") || v.equals("1");
    }

    /**
     * Names the fields of sanshain.yaml no Sanshain client knows, with a puzzled cat, once per
     * execution. They are ignored; under strict the build fails instead. Best-effort does not
     * soften this — it is a configuration error, not a failed call.
     *
     * @param unknown the unknown field paths, in file order
     * @throws MojoFailureException under strict, if there is any unknown field
     */
    public void reportUnknownFields(List<String> unknown) throws MojoFailureException {
        if (unknown == null || unknown.isEmpty()) {
            return;
        }
        String message = "sanshain.yaml: unknown field" + (unknown.size() == 1 ? " " : "s ")
                + unknown.stream().map(f -> "'" + f + "'").collect(Collectors.joining(", "))
                + " - " + (strict ? "rejected (strict)" : "ignored");
        log.warn("   /\\_/\\  ?");
        log.warn("  ( O_o )   " + message);
        log.warn(" ---U-U---");
        if (strict) {
            throw new MojoFailureException(message);
        }
    }

    /**
     * Loads sanshain.yaml for a goal. A broken file (unreadable, invalid YAML, 1.x fields, an
     * unsupported {@code apiType}, any other validation error) fails the goal. With best effort
     * switched on by the property or {@code SANSHAIN_BEST_EFFORT} the goal is skipped with a
     * warning instead; the broken file's own {@code bestEffort} does not count, and the
     * {@code sanshain.strict} property wins over best effort. Unknown fields under strict always
     * fail. A missing file is not an error here (see {@link #abort(String, boolean, SanshainConfig)}).
     *
     * @param configFile the sanshain.yaml to read
     * @param bestEffort the {@code sanshain.bestEffort} property, or null if unset
     * @return the configuration, or empty when best effort skips the goal
     * @throws MojoExecutionException if the file is broken and best effort does not skip
     * @throws MojoFailureException   if unknown fields are rejected under strict
     */
    public Optional<SanshainConfig> loadConfig(File configFile, Boolean bestEffort)
            throws MojoExecutionException, MojoFailureException {
        try {
            return Optional.of(new SanshainConfig().loadConfig(configFile, this));
        } catch (MojoExecutionException e) {
            if (Boolean.TRUE.equals(strictProperty) || !resolveBestEffort(bestEffort, null)) {
                throw e;
            }
            log.warn("Sanshain goal skipped (best effort): " + e.getMessage());
            return Optional.empty();
        }
    }

    /**
     * Stops the goal on missing configuration. Under strict that is an error, also with best
     * effort, which covers failed calls only. When sanshain.yaml does not exist, the goal lacks
     * what neither the file nor the POM gave: that is an error naming the file, which best effort
     * turns into a skip with a warning. Otherwise the goal warns and skips.
     *
     * @param message    what is missing
     * @param bestEffort whether best effort is on
     * @param config     the loaded configuration, which knows whether its file is missing
     * @throws MojoExecutionException under strict, or when the file is missing without best effort
     */
    public void abort(String message, boolean bestEffort, SanshainConfig config) throws MojoExecutionException {
        File missingFile = config.getMissingFile();
        String reason = missingFile == null ? message
                : "Configuration file " + missingFile.getPath() + " not found: " + message;
        if (strict || (missingFile != null && !bestEffort)) {
            throw new MojoExecutionException(reason);
        }
        if (bestEffort) {
            log.warn("Sanshain goal skipped (best effort): " + reason);
            return;
        }
        log.warn(message + " Skipping. Set sanshain.strict=true to fail in this case.");
    }

    public String resolveUrl(String sanshainUrl, SanshainConfig config) {
        if (sanshainUrl != null) return sanshainUrl;

        String settingsUrl = resolveUrlFromSettings();
        if (settingsUrl != null) return settingsUrl;

        if (config.getSanshainUrl() != null) return config.getSanshainUrl();

        return "http://localhost:3000";
    }

    private String resolveUrlFromSettings() {
        if (settings == null) return null;
        Server server = settings.getServer(serverId);
        if (server == null) return null;
        String url = getServerConfigProperty(server, "url");
        if (url == null) {
            url = getServerConfigProperty(server, "sanshainUrl");
        }
        return url;
    }

    public String resolveToken(String token) {
        String envToken = environmentVariables.get("SANSHAIN_TOKEN");
        if (envToken != null) return envToken;

        if (settings != null) {
            Server server = settings.getServer(serverId);
            if (server != null && server.getPassword() != null) {
                return server.getPassword();
            }
        }

        return token;
    }

    public boolean resolveCompression(Boolean compression, SanshainConfig config) {
        if (compression != null) return compression;
        if (config.getCompression() != null) return config.getCompression();
        return true;
    }

    public boolean resolveInsecure(Boolean insecure, SanshainConfig config) {
        if (insecure != null) return insecure;
        if (config.getInsecure() != null) return config.getInsecure();
        return false;
    }

    public boolean resolveBestEffort(Boolean bestEffort, SanshainConfig config) {
        if (bestEffort != null) return bestEffort;
        String envBestEffort = environmentVariables.get("SANSHAIN_BEST_EFFORT");
        if (envBestEffort != null) return isSwitchOn(envBestEffort);
        if (config != null && config.getBestEffort() != null) return config.getBestEffort();
        return false;
    }

    public boolean resolveCombine(Boolean combine, SanshainConfig config) {
        if (combine != null) return combine;
        String envCombine = environmentVariables.get("SANSHAIN_COMBINE");
        if (envCombine != null) return isSwitchOn(envCombine);
        if (config != null && config.getCombine() != null) return config.getCombine();
        return true;
    }

    public boolean resolveCombine(Boolean itemCombine, Boolean mojoCombine, SanshainConfig config) {
        if (itemCombine != null) return itemCombine;
        return resolveCombine(mojoCombine, config);
    }

    /**
     * Resolves the stability declared on every Provide; the first rule that is set decides:
     * <ol>
     *   <li>the {@code -Dsanshain.ga} Maven property, true or false;</li>
     *   <li>the {@code SANSHAIN_GA} environment variable, unless absent or blank (an explicit
     *       {@code false} counts as set);</li>
     *   <li>{@code autoGa: true} in sanshain.yaml on a build that declares a stream (trunk, a
     *       tag, or both);</li>
     *   <li>otherwise {@code snapshot}.</li>
     * </ol>
     * There is no git magic and no stability field in sanshain.yaml: CI sets the switch, or
     * declares the stream, on its protected pipelines, and that is the whole mechanism.
     *
     * @param ga     the {@code sanshain.ga} Maven property, or null if unset
     * @param stream the stream this build declared (resolve it first)
     * @param config the loaded configuration, for {@code autoGa}
     * @return {@code "ga"} or {@code "snapshot"}
     */
    public String resolveStability(Boolean ga, SanshainStream stream, SanshainConfig config) {
        if (ga != null) return ga ? "ga" : "snapshot";
        String envGa = environmentVariables.get("SANSHAIN_GA");
        if (envGa != null && !envGa.isBlank()) return isSwitchOn(envGa) ? "ga" : "snapshot";
        boolean autoGa = config != null && Boolean.TRUE.equals(config.getAutoGa());
        if (autoGa && stream != null && stream.isDeclared()) return "ga";
        return "snapshot";
    }

    /**
     * Resolves which graph this build speaks for, on the same terms as stability:
     * a Maven property or an environment variable, set by the pipeline, absent
     * from sanshain.yaml. Trunk CI declares {@code trunk}; a release or hotfix
     * pipeline declares the sanshain-branch it builds for.
     *
     * <p>Nothing is inferred from the git branch. A checkout is the same on a
     * developer's laptop and on the trunk runner, and the trunk pin store is
     * last-writer-wins — guessing would let a local build quietly overwrite CI.
     *
     * <p>A build declaring both trunk and a tag is recorded in neither graph: this
     * warns and sends neither, or under strict fails before any request. Best-effort
     * does not soften that.
     *
     * @param trunk the {@code sanshain.trunk} Maven property, or null if unset
     * @param tag   the {@code sanshain.tag} Maven property, or null if unset
     * @return the resolved stream
     * @throws MojoFailureException under strict, if the build declares both trunk and a tag
     */
    public SanshainStream resolveStream(Boolean trunk, String tag) throws MojoFailureException {
        SanshainStream stream = SanshainStream.resolve(trunk, tag,
                environmentVariables.get("SANSHAIN_TRUNK"),
                environmentVariables.get("SANSHAIN_TAG"));
        String warning = stream.getWarning();
        if (warning != null) {
            log.warn(warning);
            if (strict) {
                throw new MojoFailureException("strict: " + warning);
            }
        }
        return stream;
    }

    /**
     * Resolves the origin of this build (what the pipeline knows about why it runs), on the
     * same terms as stability and stream: Maven properties first, then {@code SANSHAIN_*}
     * variables, then — for the build and change URL and the branches only — the runner's own
     * variables, and for the source branch at last the git {@code HEAD} of the repository the
     * project directory is in.
     *
     * @param buildUrl  the {@code sanshain.buildUrl} property, or null
     * @param changeUrl the {@code sanshain.changeUrl} property, or null
     * @param tickets   the {@code sanshain.tickets} property, or null
     * @param note      the {@code sanshain.note} property, or null
     * @param branch    the {@code sanshain.branch} property, or null
     * @param baseDir   the project directory, where git is asked for the branch
     * @return the resolved origin
     */
    public SanshainOrigin resolveOrigin(String buildUrl, String changeUrl, String tickets, String note,
                                        String branch, File baseDir) {
        return SanshainOrigin.resolve(buildUrl, changeUrl, tickets, note, branch, environmentVariables,
                () -> SanshainOrigin.gitHead(baseDir));
    }

    /**
     * Fills the {@code annotations} of sanshain.yaml, on the same terms as the other build facts:
     * a placeholder {@code {{NAME}}} takes the Maven property {@code NAME} ({@code -DNAME=value}:
     * the user property, else the system property of that name), else the environment variable
     * {@code SANSHAIN_SET_NAME}. Every entry left out for an unfilled placeholder is warned
     * about; under strict the first such warning fails the goal before any request. Best-effort
     * does not soften that.
     *
     * @param config         the loaded configuration
     * @param userProperties the Maven user properties ({@code -D}), or null
     * @return the filled annotations
     * @throws MojoFailureException under strict, if an entry was left out
     */
    public SanshainAnnotations resolveAnnotations(SanshainConfig config, Properties userProperties)
            throws MojoFailureException {
        SanshainAnnotations annotations = SanshainAnnotations.resolve(config.getAnnotations(), name -> {
            String value = userProperties != null ? userProperties.getProperty(name) : null;
            return value != null ? value : systemProperties.getProperty(name);
        }, environmentVariables);
        for (String warning : annotations.getWarnings()) {
            log.warn(warning);
        }
        if (strict && !annotations.getWarnings().isEmpty()) {
            throw new MojoFailureException("strict: " + annotations.getWarnings().get(0));
        }
        return annotations;
    }

    /**
     * Applies strict mode to the warnings Sanshain sent with a call (already printed by the
     * client as they arrived). Without strict, nothing happens. Under strict, any warning fails
     * the goal with the first one — best-effort does not soften this. A call that also failed
     * has its error printed first, since the strict failure replaces it.
     *
     * @param warnings  the warnings the call carried, in order
     * @param callError the call's own failure, or null if it succeeded
     * @throws MojoFailureException under strict, if there is any warning
     */
    public void failOnWarnings(List<String> warnings, Exception callError) throws MojoFailureException {
        if (!strict || warnings.isEmpty()) {
            return;
        }
        if (callError != null) {
            log.error(callError.getMessage());
        }
        throw new MojoFailureException("strict: Sanshain warned: " + warnings.get(0));
    }

    /**
     * Runs one call to Sanshain and applies {@link #failOnWarnings(List, Exception)} to the
     * warnings it carried, whether it succeeded or failed.
     *
     * @param client the client making the call
     * @param call   the call
     * @param <T>    the call's result type
     * @return the call's result
     * @throws MojoExecutionException if the call failed and strict did not take over
     * @throws MojoFailureException   under strict, if the call carried any warning
     * @throws IOException            if the call failed reading local files
     */
    public <T> T checked(SanshainHttpClient client, SanshainCall<T> call)
            throws MojoExecutionException, MojoFailureException, IOException {
        T result;
        try {
            result = call.call();
        } catch (MojoExecutionException | IOException | RuntimeException e) {
            failOnWarnings(client.takeWarnings(), e);
            throw e;
        }
        failOnWarnings(client.takeWarnings(), null);
        return result;
    }

    /**
     * One call to Sanshain, as {@link #checked(SanshainHttpClient, SanshainCall)} runs it.
     * @param <T> the call's result type
     */
    @FunctionalInterface
    public interface SanshainCall<T> {
        /**
         * Makes the call.
         * @return the call's result
         * @throws MojoExecutionException if the call fails
         * @throws IOException            if reading local files fails
         */
        T call() throws MojoExecutionException, IOException;
    }

    public void handleException(Exception e, boolean bestEffort) throws MojoExecutionException, MojoFailureException {
        if (e instanceof MojoFailureException) {
            // A strict failure: best-effort never softens it.
            throw (MojoFailureException) e;
        }
        if (bestEffort) {
            log.warn("Sanshain goal failed (best effort): " + e.getMessage());
        } else if (e instanceof MojoExecutionException) {
            throw (MojoExecutionException) e;
        } else {
            throw new MojoExecutionException(e.getMessage(), e);
        }
    }

    void setEnvironmentVariables(Map<String, String> environmentVariables) {
        this.environmentVariables = environmentVariables;
    }

    void setSystemProperties(Properties systemProperties) {
        this.systemProperties = systemProperties;
    }

    public String resolveServiceName(String serviceName, SanshainConfig config) {
        if (serviceName != null) return serviceName;
        String name = config.getServiceName();
        if (name == null) {
            name = config.getClientName();
        }
        return name;
    }

    private String getServerConfigProperty(Server server, String property) {
        if (server == null || server.getConfiguration() == null) return null;
        Object config = server.getConfiguration();
        if (config instanceof org.codehaus.plexus.util.xml.Xpp3Dom) {
            org.codehaus.plexus.util.xml.Xpp3Dom dom = (org.codehaus.plexus.util.xml.Xpp3Dom) config;
            org.codehaus.plexus.util.xml.Xpp3Dom child = dom.getChild(property);
            if (child != null) return child.getValue();
        }
        return null;
    }
}
