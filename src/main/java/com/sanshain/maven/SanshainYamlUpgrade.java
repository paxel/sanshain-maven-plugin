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
                int line = replaceValue(lines, item, "path", endpoint.path, endpoint.toPath);
                if (!endpoint.method.equalsIgnoreCase(endpoint.toMethod)) {
                    replaceMethodNear(lines, item, line, endpoint.method, endpoint.toMethod);
                }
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
            Matcher m = pattern.matcher(lines.get(i));
            if (m.find()) {
                lines.set(i, lines.get(i).substring(0, m.start(3)) + newValue + lines.get(i).substring(m.end(3)));
                return i;
            }
        }
        throw new IllegalStateException(key + (oldValue == null ? "" : " " + oldValue)
                + " is not in require " + lines.get(item[0]).trim());
    }

    /** The method of the endpoint whose path is on {@code pathLine}: the same line, else the lines next to it. */
    private static void replaceMethodNear(List<String> lines, int[] item, int pathLine, String method, String toMethod) {
        Pattern pattern = Pattern.compile("(\\bmethod\\s*:\\s*)([\"']?)(" + Pattern.quote(method) + ")([\"']?)",
                Pattern.CASE_INSENSITIVE);
        int[] order = {pathLine, pathLine - 1, pathLine + 1, pathLine - 2, pathLine + 2};
        for (int i : order) {
            if (i < item[0] || i >= item[1]) {
                continue;
            }
            Matcher m = pattern.matcher(lines.get(i));
            if (m.find()) {
                lines.set(i, lines.get(i).substring(0, m.start(3)) + toMethod + lines.get(i).substring(m.end(3)));
                return;
            }
        }
        throw new IllegalStateException("method " + method + " next to path is not in require "
                + lines.get(item[0]).trim());
    }
}
