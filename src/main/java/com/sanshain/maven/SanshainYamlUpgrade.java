package com.sanshain.maven;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Moves the pinned versions of {@code sanshain.yaml} by editing its text (sanmvn-1013): the
 * comments, the order and the formatting stay, only the values change. The file is never
 * committed; the user reviews the diff.
 */
final class SanshainYamlUpgrade {

    /** One require that moves: its index in {@code requires}, the new version and the endpoints that move. */
    static final class Move {
        final int index;
        final String version;
        final List<EndpointMove> endpoints;

        Move(int index, String version, List<EndpointMove> endpoints) {
            this.index = index;
            this.version = version;
            this.endpoints = endpoints;
        }
    }

    /** A required endpoint that moves to its replacement. */
    static final class EndpointMove {
        final String method;
        final String path;
        final String toMethod;
        final String toPath;

        EndpointMove(String method, String path, String toMethod, String toPath) {
            this.method = method;
            this.path = path;
            this.toMethod = toMethod;
            this.toPath = toPath;
        }
    }

    private static final Pattern TOP_LEVEL_KEY = Pattern.compile("^([A-Za-z_][\\w-]*)\\s*:.*$");
    private static final Pattern ITEM_START = Pattern.compile("^(\\s*)-(\\s+|$).*$");

    private SanshainYamlUpgrade() {
    }

    /**
     * The text with the moves applied.
     *
     * @param text  the sanshain.yaml text
     * @param moves the requires that move
     * @return the new text
     * @throws IllegalStateException when a require cannot be found in the text
     */
    static String apply(String text, List<Move> moves) {
        String newline = text.contains("\r\n") ? "\r\n" : "\n";
        List<String> lines = new ArrayList<>(List.of(text.split("\r?\n", -1)));
        List<int[]> items = requireItems(lines);
        for (Move move : moves) {
            if (move.index < 0 || move.index >= items.size()) {
                throw new IllegalStateException("require " + (move.index + 1) + " is not in sanshain.yaml");
            }
            int[] item = items.get(move.index);
            replaceValue(lines, item, "version", null, move.version);
            for (EndpointMove endpoint : move.endpoints) {
                replaceEndpoint(lines, item, endpoint);
            }
        }
        return String.join(newline, lines);
    }

    /** The {@code [first, last)} line ranges of the items of the top-level {@code requires} list. */
    static List<int[]> requireItems(List<String> lines) {
        int start = -1;
        for (int i = 0; i < lines.size(); i++) {
            Matcher key = TOP_LEVEL_KEY.matcher(lines.get(i));
            if (key.matches() && key.group(1).equals("requires")) {
                start = i + 1;
                break;
            }
        }
        List<int[]> items = new ArrayList<>();
        if (start < 0) {
            return items;
        }
        int itemIndent = -1;
        int current = -1;
        int end = lines.size();
        for (int i = start; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank() || line.trim().startsWith("#")) {
                continue;
            }
            if (TOP_LEVEL_KEY.matcher(line).matches()) {
                end = i;
                break;
            }
            Matcher item = ITEM_START.matcher(line);
            if (item.matches()) {
                int indent = item.group(1).length();
                if (itemIndent < 0) {
                    itemIndent = indent;
                }
                if (indent == itemIndent) {
                    if (current >= 0) {
                        items.add(new int[] {current, i});
                    }
                    current = i;
                }
            }
        }
        if (current >= 0) {
            items.add(new int[] {current, end});
        }
        return items;
    }

    /**
     * Replaces the value of {@code key} in one item; with {@code oldValue} only the occurrence
     * holding that value. Keeps quotes. Answers the line it changed.
     */
    private static int replaceValue(List<String> lines, int[] item, String key, String oldValue, String newValue) {
        // A path may hold braces ({id}), so a known old value is matched literally.
        String value = oldValue == null ? "[^\"',}#\\s]+" : Pattern.quote(oldValue);
        Pattern pattern = Pattern.compile("(\\b" + key + "\\s*:\\s*)([\"']?)(" + value
                + ")(?=[\"']?(?:\\s|,|}|#|$))");
        for (int i = item[0]; i < item[1]; i++) {
            if (isComment(lines.get(i))) {
                continue;
            }
            Matcher m = pattern.matcher(lines.get(i));
            if (m.find()) {
                lines.set(i, lines.get(i).substring(0, m.start(3)) + newValue + lines.get(i).substring(m.end(3)));
                return i;
            }
        }
        throw new IllegalStateException(key + (oldValue == null ? "" : " " + oldValue)
                + " is not in require " + lines.get(item[0]).trim());
    }

    private static boolean isComment(String line) {
        return line.trim().startsWith("#");
    }

    private static boolean isEntry(String line) {
        return line.trim().startsWith("-");
    }

    private static final Pattern METHOD = Pattern.compile("\\bmethod\\s*:\\s*[\"']?([^\"',}#\\s]+)");

    /**
     * The method of the endpoint whose path starts at {@code pathStart} on line {@code at}: within
     * the same braces on a flow-style line, else within the same list entry. As
     * {@code {line, start, end}}, or empty.
     */
    private static java.util.Optional<int[]> endpointMethod(List<String> lines, int[] item, int at, int pathStart) {
        String line = lines.get(at);
        int open = line.lastIndexOf('{', pathStart);
        if (open >= 0) {
            int close = line.indexOf('}', pathStart);
            Matcher m = METHOD.matcher(line.substring(open, close < 0 ? line.length() : close));
            return m.find() ? java.util.Optional.of(new int[] {at, open + m.start(1), open + m.end(1)})
                    : java.util.Optional.empty();
        }
        int entryStart = item[0];
        for (int j = at; j >= item[0]; j--) {
            if (isEntry(lines.get(j))) {
                entryStart = j;
                break;
            }
        }
        int entryEnd = item[1];
        for (int j = at + 1; j < item[1]; j++) {
            if (isEntry(lines.get(j))) {
                entryEnd = j;
                break;
            }
        }
        for (int j = entryStart; j < entryEnd; j++) {
            if (isComment(lines.get(j))) {
                continue;
            }
            Matcher m = METHOD.matcher(lines.get(j));
            if (m.find()) {
                return java.util.Optional.of(new int[] {j, m.start(1), m.end(1)});
            }
        }
        return java.util.Optional.empty();
    }

    /** Moves one required endpoint: the entry whose path and method both match, never another one. */
    private static void replaceEndpoint(List<String> lines, int[] item, EndpointMove endpoint) {
        Pattern path = Pattern.compile("(\\bpath\\s*:\\s*)([\"']?)(" + Pattern.quote(endpoint.path)
                + ")(?=[\"']?(?:\\s|,|}|#|$))");
        for (int at = item[0]; at < item[1]; at++) {
            if (isComment(lines.get(at))) {
                continue;
            }
            Matcher m = path.matcher(lines.get(at));
            if (!m.find()) {
                continue;
            }
            java.util.Optional<int[]> found = endpointMethod(lines, item, at, m.start(3));
            if (found.isEmpty()) {
                continue;
            }
            int[] method = found.get();
            if (!lines.get(method[0]).substring(method[1], method[2]).equalsIgnoreCase(endpoint.method)) {
                continue;
            }
            boolean changeMethod = !endpoint.method.equalsIgnoreCase(endpoint.toMethod);
            boolean methodLater = method[0] > at || (method[0] == at && method[1] > m.start(3));
            if (changeMethod && methodLater) {
                replaceSpan(lines, method[0], method[1], method[2], endpoint.toMethod);
            }
            replaceSpan(lines, at, m.start(3), m.end(3), endpoint.toPath);
            if (changeMethod && !methodLater) {
                replaceSpan(lines, method[0], method[1], method[2], endpoint.toMethod);
            }
            return;
        }
        throw new IllegalStateException(endpoint.method + " " + endpoint.path + " is not in require "
                + lines.get(item[0]).trim());
    }

    private static void replaceSpan(List<String> lines, int line, int start, int end, String value) {
        String text = lines.get(line);
        lines.set(line, text.substring(0, start) + value + text.substring(end));
    }
}
