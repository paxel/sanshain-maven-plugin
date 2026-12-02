package com.sanshain.maven;

import com.fasterxml.jackson.databind.JsonNode;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Moves the pinned versions of {@code sanshain.yaml} to the newest ones none of the required
 * endpoints breaks in (sanmvn-1013), as Sanshain Service 2.20.0's upgrade plan answers, and an
 * endpoint deprecated with a named replacement to that replacement. Only run on purpose: it edits
 * the file and never commits; the change is a diff to review and commit.
 */
@Mojo(name = "upgrade", requiresProject = false)
public class UpgradeMojo extends AbstractMojo {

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

    @Parameter(property = "sanshain.insecure")
    private Boolean insecure;

    @Parameter(defaultValue = "${settings}", readonly = true)
    private Settings settings;

    @Override
    public void execute() throws MojoExecutionException, MojoFailureException {
        if (baseDir == null) {
            baseDir = new File(".");
        }
        if (configFile == null) {
            configFile = new File(baseDir, "sanshain.yaml");
        }
        SanshainMojoDelegate delegate = new SanshainMojoDelegate(getLog(), settings, serverId, null);
        Optional<SanshainConfig> loaded = delegate.loadConfig(configFile, false);
        if (loaded.isEmpty()) {
            return;
        }
        SanshainConfig config = loaded.get();
        String url = delegate.resolveUrl(sanshainUrl, config);
        String resolvedToken = delegate.resolveToken(token);

        List<SanshainConfig.RequireConfig> requires = config.getRequires();
        List<Integer> sentIndex = new ArrayList<>();
        List<Map<String, Object>> request = new ArrayList<>();
        for (int i = 0; requires != null && i < requires.size(); i++) {
            SanshainConfig.RequireConfig req = requires.get(i);
            if (req.getVersion() == null || req.getEndpoints() == null || req.getEndpoints().isEmpty()) {
                continue;
            }
            List<Map<String, String>> endpoints = new ArrayList<>();
            for (SanshainConfig.EndpointConfig endpoint : req.getEndpoints()) {
                Map<String, String> entry = new LinkedHashMap<>();
                entry.put("method", endpoint.getMethod());
                entry.put("path", endpoint.getPath());
                endpoints.add(entry);
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("producername", req.getServiceName());
            entry.put("api_type", req.getCanonicalApiType());
            entry.put("version", req.getVersion());
            entry.put("endpoints", endpoints);
            request.add(entry);
            sentIndex.add(i);
        }
        if (request.isEmpty()) {
            getLog().info("Sanshain: sanshain.yaml has no pinned requires to move.");
            return;
        }

        SanshainHttpClient client = new SanshainHttpClient(getLog(), delegate.resolveInsecure(insecure, config));
        JsonNode plan = client.postUpgradePlan(url, resolvedToken, request);
        if (plan == null) {
            getLog().warn("Sanshain " + url + " has no upgrade plan (needs 2.20.0); sanshain.yaml unchanged");
            return;
        }

        List<SanshainYamlUpgrade.Move> moves = new ArrayList<>();
        List<String> report = new ArrayList<>();
        for (int k = 0; k < plan.size() && k < sentIndex.size(); k++) {
            JsonNode entry = plan.get(k);
            String upgrade = entry.path("upgrade").asText(null);
            if (upgrade == null || upgrade.isEmpty() || entry.path("upgrade").isNull()) {
                continue;
            }
            List<SanshainYamlUpgrade.EndpointMove> endpoints = new ArrayList<>();
            List<String> endpointLines = new ArrayList<>();
            for (JsonNode replaced : entry.path("replaced")) {
                SanshainYamlUpgrade.EndpointMove move = new SanshainYamlUpgrade.EndpointMove(
                        replaced.path("method").asText(), replaced.path("path").asText(),
                        replaced.path("replaced_by").path("method").asText(),
                        replaced.path("replaced_by").path("path").asText());
                endpoints.add(move);
                endpointLines.add("  " + move.method + " " + move.path + " -> " + move.toMethod + " " + move.toPath);
            }
            moves.add(new SanshainYamlUpgrade.Move(sentIndex.get(k), upgrade, endpoints));
            report.add(entry.path("producername").asText() + " " + entry.path("version").asText() + " -> " + upgrade);
            report.addAll(endpointLines);
        }
        if (moves.isEmpty()) {
            getLog().info("Sanshain: every require is on its newest compatible version.");
            return;
        }

        try {
            String text = Files.readString(configFile.toPath(), StandardCharsets.UTF_8);
            Files.writeString(configFile.toPath(), SanshainYamlUpgrade.apply(text, moves), StandardCharsets.UTF_8);
        } catch (IOException | IllegalStateException e) {
            throw new MojoExecutionException("Cannot move " + configFile.getAbsolutePath() + ": " + e.getMessage(), e);
        }
        for (String line : SanshainHttpClient.ALERT_CAT) {
            getLog().info(line);
        }
        for (String line : report) {
            getLog().info(line);
        }
        getLog().info("Sanshain: " + configFile.getAbsolutePath() + " changed; review the diff and commit it.");
    }
}
