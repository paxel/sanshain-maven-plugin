package com.sanshain.maven;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Response body of {@code POST /compatibility-report} (Sanshain Service 2.22.0): whether a spec
 * would be accepted, every breaking change against its baseline and, for OpenAPI, proposals that
 * keep the old endpoint and put the change on a new endpoint version.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class CompatibilityReport {

    @JsonProperty("producername")
    private String producerName;

    @JsonProperty("api_type")
    private String apiType;

    @JsonProperty("version")
    private String version;

    @JsonProperty("stability")
    private String stability;

    @JsonProperty("accepted")
    private boolean accepted;

    @JsonProperty("rule")
    private String rule;

    @JsonProperty("message")
    private String message;

    @JsonProperty("proposed_version")
    private String proposedVersion;

    @JsonProperty("baseline")
    private Baseline baseline;

    @JsonProperty("impact")
    private String impact;

    @JsonProperty("explanation")
    private String explanation;

    @JsonProperty("breaks")
    private List<Break> breaks;

    @JsonProperty("proposals")
    private List<Proposal> proposals;

    /** Creates a new default instance. */
    public CompatibilityReport() {}

    /** Whether the service would accept the spec as declared. @return true if accepted */
    public boolean isAccepted() { return accepted; }

    /** The version rule that refuses the spec, or null when accepted. @return the rule */
    public String getRule() { return rule; }

    /** The breaking changes against the baseline. @return the breaks, never null */
    public List<Break> getBreaks() { return breaks == null ? Collections.emptyList() : breaks; }

    /** The proposals that avoid the breaks. @return the proposals, never null */
    public List<Proposal> getProposals() { return proposals == null ? Collections.emptyList() : proposals; }

    /**
     * The report as build log lines: a header naming the spec and the verdict, then the
     * comparison with the baseline when there is one, the explanation, each break as
     * {@code <kind> <location>: <message>}, then each proposal's text and its YAML as the service
     * sent them.
     *
     * @param file the name of the spec file the report is about
     * @return the lines, in order
     */
    public List<String> lines(String file) {
        List<String> lines = new ArrayList<>();
        StringBuilder header = new StringBuilder("Compatibility of ")
                .append(text(producerName)).append(' ').append(text(version))
                .append(" (").append(text(apiType)).append(", ").append(text(stability)).append(") from ")
                .append(text(file)).append(": ").append(accepted ? "accepted" : "refused");
        if (rule != null) {
            header.append(" (").append(clean(rule)).append(')');
        }
        lines.add(header.toString());
        if (baseline != null) {
            lines.add("Compared with " + baseline.describe() + (impact == null ? "" : ", impact " + clean(impact)));
        }
        if (message != null) {
            addText(lines, message);
        }
        if (proposedVersion != null) {
            lines.add("Proposed version: " + clean(proposedVersion));
        }
        if (explanation != null) {
            addText(lines, explanation);
        }
        for (Break b : getBreaks()) {
            if (b == null) {
                continue;
            }
            lines.add(text(b.kind) + " " + text(b.location) + ": " + text(b.message));
        }
        for (Proposal p : getProposals()) {
            if (p == null) {
                continue;
            }
            if (p.text != null) {
                addText(lines, p.text);
            }
            if (p.yaml != null) {
                addText(lines, p.yaml);
            }
        }
        return lines;
    }

    private static void addText(List<String> lines, String text) {
        for (String line : text.split("\r?\n", -1)) {
            lines.add(clean(line));
        }
    }

    private static String text(String value) {
        return value == null ? "?" : clean(value);
    }

    /** Replaces the control characters a terminal would act on rather than print; a tab stays. */
    private static String clean(String value) {
        return value.replaceAll("[\\p{Cc}&&[^\\t]]", "?");
    }

    /** The version a spec is checked against. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Baseline {
        @JsonProperty("version")
        public String version;
        @JsonProperty("stability")
        public String stability;

        String describe() {
            return text(version) + " (" + text(stability) + ")";
        }
    }

    /** One breaking change. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Break {
        @JsonProperty("kind")
        public String kind;
        @JsonProperty("location")
        public String location;
        @JsonProperty("message")
        public String message;
    }

    /** One proposal that keeps the old endpoint and puts the change on a new one. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class Proposal {
        @JsonProperty("text")
        public String text;
        @JsonProperty("yaml")
        public String yaml;
    }
}
