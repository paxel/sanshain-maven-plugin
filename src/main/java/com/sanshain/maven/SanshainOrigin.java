package com.sanshain.maven;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The origin of a build: what the pipeline knows about why this provide runs — where the
 * build ran, the pull or merge request behind it, the tickets it closes, one line of intent and
 * the git branch it was built from, with the branch its change targets.
 * Sanshain stores it with the version (the latest provide that carries any of it wins; a
 * byte-identical re-provide only fills an empty one) and shows it on the version row, in the
 * diff and the blame.
 *
 * <p>Resolved like stability and stream: an explicit Maven property first, then the
 * {@code SANSHAIN_*} environment, and for the build and change URL the runner's own variables
 * on GitHub Actions, GitLab CI and Jenkins, so every pipeline carries them without editing a
 * job. Tickets and the note are human intent and come only from the property or the
 * {@code SANSHAIN_*} variable. Git is read only for the source branch, and only as the last
 * resort (the repository's {@code HEAD} file); the target branch comes from the runner alone.
 */
public final class SanshainOrigin {

    private static final SanshainOrigin NONE =
            new SanshainOrigin(null, null, Collections.emptyList(), null, null, null);

    /** The line of a {@code .git} file that names the git directory. */
    private static final String GITDIR_PREFIX = "gitdir:";

    /** A {@code HEAD} that names a branch, rather than a commit. */
    private static final String HEAD_REF_PREFIX = "ref: refs/heads/";

    private final String buildUrl;
    private final String changeUrl;
    private final List<String> tickets;
    private final String note;
    private final String gitBranch;
    private final String gitTargetBranch;

    private SanshainOrigin(String buildUrl, String changeUrl, List<String> tickets, String note,
                           String gitBranch, String gitTargetBranch) {
        this.buildUrl = buildUrl;
        this.changeUrl = changeUrl;
        this.tickets = Collections.unmodifiableList(new ArrayList<>(tickets));
        this.note = note;
        this.gitBranch = gitBranch;
        this.gitTargetBranch = gitTargetBranch;
    }

    /** An origin that says nothing. */
    public static SanshainOrigin none() {
        return NONE;
    }

    /**
     * Resolves the origin of this build.
     *
     * @param buildUrl  the {@code sanshain.buildUrl} property, or null
     * @param changeUrl the {@code sanshain.changeUrl} property, or null
     * @param tickets   the {@code sanshain.tickets} property (comma-separated), or null
     * @param note      the {@code sanshain.note} property, or null
     * @param branch    the {@code sanshain.branch} property, or null
     * @param env       the environment variables of the build
     * @param gitHead   the branch git has checked out, asked only when nothing else names one
     * @return the resolved origin, {@link #none()} when nothing is known
     */
    public static SanshainOrigin resolve(String buildUrl, String changeUrl, String tickets, String note,
                                         String branch, Map<String, String> env, Supplier<String> gitHead) {
        String resolvedBuild = first(buildUrl, env.get("SANSHAIN_BUILD_URL"), runnerBuildUrl(env));
        String resolvedChange = first(changeUrl, env.get("SANSHAIN_CHANGE_URL"), runnerChangeUrl(env));
        String resolvedTickets = first(tickets, env.get("SANSHAIN_TICKETS"));
        String resolvedNote = first(note, env.get("SANSHAIN_NOTE"));
        String resolvedBranch = first(branch, env.get("SANSHAIN_BRANCH"), runnerBranch(env));
        if (resolvedBranch == null) {
            resolvedBranch = first(gitHead.get());
        }
        String resolvedTarget = first(env.get("GITHUB_BASE_REF"), env.get("CI_MERGE_REQUEST_TARGET_BRANCH_NAME"),
                env.get("CHANGE_TARGET"));
        List<String> ids = new ArrayList<>();
        if (resolvedTickets != null) {
            for (String raw : resolvedTickets.split(",", -1)) {
                String id = raw.trim();
                if (!id.isEmpty() && !ids.contains(id)) {
                    ids.add(id);
                }
            }
        }
        SanshainOrigin origin = new SanshainOrigin(resolvedBuild, resolvedChange, ids, resolvedNote,
                resolvedBranch, resolvedTarget);
        return origin.isNone() ? NONE : origin;
    }

    /**
     * The source branch the runner names: on GitHub Actions {@code GITHUB_HEAD_REF} for a pull
     * request, else {@code GITHUB_REF_NAME}; on GitLab CI the merge request's
     * {@code CI_MERGE_REQUEST_SOURCE_BRANCH_NAME}, else {@code CI_COMMIT_REF_NAME}; on Jenkins
     * {@code CHANGE_BRANCH}, else {@code BRANCH_NAME}. Null elsewhere.
     */
    static String runnerBranch(Map<String, String> env) {
        return first(env.get("GITHUB_HEAD_REF"), env.get("GITHUB_REF_NAME"),
                env.get("CI_MERGE_REQUEST_SOURCE_BRANCH_NAME"), env.get("CI_COMMIT_REF_NAME"),
                env.get("CHANGE_BRANCH"), env.get("BRANCH_NAME"));
    }

    /**
     * The branch git has checked out in a directory, read from {@code HEAD} in the repository's
     * git directory: the last resort for the source branch. The directory or the closest parent
     * that holds {@code .git} is the work tree; a {@code .git} file (a linked work tree, a
     * submodule) names the git directory in its {@code gitdir:} line. No git program runs.
     * A detached HEAD, a directory outside a repository or an unreadable file give null,
     * without a warning; so does a repository whose git directory is set only through
     * {@code GIT_DIR}.
     *
     * @param directory the directory to ask in, the project's
     * @return the branch name, or null
     */
    static String gitHead(File directory) {
        try {
            for (Path dir = directory.toPath().toAbsolutePath(); dir != null; dir = dir.getParent()) {
                Path dotGit = dir.resolve(".git");
                if (Files.isDirectory(dotGit)) {
                    return branchIn(dotGit);
                }
                if (Files.isRegularFile(dotGit)) {
                    String line = firstLine(dotGit);
                    if (line == null || !line.startsWith(GITDIR_PREFIX)) {
                        return null;
                    }
                    return branchIn(dir.resolve(line.substring(GITDIR_PREFIX.length()).trim()));
                }
            }
            return null;
        } catch (IOException | InvalidPathException e) {
            return null;
        }
    }

    /** The branch {@code HEAD} of a git directory names, null for a detached HEAD. */
    private static String branchIn(Path gitDir) throws IOException {
        String head = firstLine(gitDir.resolve("HEAD"));
        if (head == null || !head.startsWith(HEAD_REF_PREFIX)) {
            return null;
        }
        return first(head.substring(HEAD_REF_PREFIX.length()));
    }

    /** The first line of a file, trimmed; null for an empty file. */
    private static String firstLine(Path file) throws IOException {
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line = reader.readLine();
            return line == null ? null : line.trim();
        }
    }

    /** The first value that is neither null nor blank, trimmed; null when there is none. */
    private static String first(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    /**
     * The URL of this build on the runner: GitHub Actions ({@code GITHUB_SERVER_URL},
     * {@code GITHUB_REPOSITORY}, {@code GITHUB_RUN_ID}), GitLab CI ({@code CI_JOB_URL}) or
     * Jenkins ({@code BUILD_URL}); null elsewhere.
     */
    static String runnerBuildUrl(Map<String, String> env) {
        String server = env.get("GITHUB_SERVER_URL");
        String repository = env.get("GITHUB_REPOSITORY");
        String runId = env.get("GITHUB_RUN_ID");
        if (present(server) && present(repository) && present(runId)) {
            return server.trim() + "/" + repository.trim() + "/actions/runs/" + runId.trim();
        }
        return first(env.get("CI_JOB_URL"), env.get("BUILD_URL"));
    }

    /**
     * The URL of the change this build belongs to: a GitHub pull request (from
     * {@code GITHUB_REF} of the form {@code refs/pull/N/merge}), a GitLab merge request
     * ({@code CI_MERGE_REQUEST_PROJECT_URL} and {@code CI_MERGE_REQUEST_IID}) or Jenkins'
     * {@code CHANGE_URL}; null for a build that belongs to no change.
     */
    static String runnerChangeUrl(Map<String, String> env) {
        String server = env.get("GITHUB_SERVER_URL");
        String repository = env.get("GITHUB_REPOSITORY");
        String ref = env.get("GITHUB_REF");
        if (present(server) && present(repository) && present(ref) && ref.trim().startsWith("refs/pull/")) {
            String[] parts = ref.trim().split("/", -1);
            if (parts.length >= 3 && !parts[2].isEmpty()) {
                return server.trim() + "/" + repository.trim() + "/pull/" + parts[2];
            }
        }
        String project = env.get("CI_MERGE_REQUEST_PROJECT_URL");
        String iid = env.get("CI_MERGE_REQUEST_IID");
        if (present(project) && present(iid)) {
            return project.trim() + "/-/merge_requests/" + iid.trim();
        }
        return first(env.get("CHANGE_URL"));
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }

    /** Whether this origin says nothing at all. */
    public boolean isNone() {
        return buildUrl == null && changeUrl == null && tickets.isEmpty() && note == null
                && !hasGitBranch();
    }

    /** Whether this origin names a source or a target branch. */
    public boolean hasGitBranch() {
        return gitBranch != null || gitTargetBranch != null;
    }

    /**
     * This origin without the branches, for a service before 2.18.0 that refuses them.
     *
     * @return the origin with the other fields only, {@link #none()} when nothing is left
     */
    public SanshainOrigin withoutGitBranch() {
        SanshainOrigin origin = new SanshainOrigin(buildUrl, changeUrl, tickets, note, null, null);
        return origin.isNone() ? NONE : origin;
    }

    public String getBuildUrl() {
        return buildUrl;
    }

    public String getChangeUrl() {
        return changeUrl;
    }

    public List<String> getTickets() {
        return tickets;
    }

    public String getNote() {
        return note;
    }

    public String getGitBranch() {
        return gitBranch;
    }

    public String getGitTargetBranch() {
        return gitTargetBranch;
    }

    /**
     * Adds the origin's fields to a provide payload, only those that are set: the server
     * refuses explicit nulls on a payload that denies unknown shapes, and an absent field is an
     * absent fact.
     *
     * @param payload the payload's extra fields
     */
    public void addTo(Map<String, Object> payload) {
        if (buildUrl != null) {
            payload.put("build_url", buildUrl);
        }
        if (changeUrl != null) {
            payload.put("change_url", changeUrl);
        }
        if (!tickets.isEmpty()) {
            payload.put("tickets", tickets);
        }
        if (note != null) {
            payload.put("note", note);
        }
        if (gitBranch != null) {
            payload.put("git_branch", gitBranch);
        }
        if (gitTargetBranch != null) {
            payload.put("git_target_branch", gitTargetBranch);
        }
    }

    @Override
    public String toString() {
        if (isNone()) {
            return "origin: none";
        }
        return "origin: build=" + buildUrl + ", change=" + changeUrl + ", tickets=" + tickets + ", note=" + note
                + ", branch=" + gitBranch + ", target=" + gitTargetBranch;
    }
}
