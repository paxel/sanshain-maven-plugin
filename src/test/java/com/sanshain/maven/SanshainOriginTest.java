package com.sanshain.maven;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

public class SanshainOriginTest {

    @Test
    public void testNothingKnownIsNone() {
        SanshainOrigin origin = SanshainOrigin.resolve(null, null, null, null, null, new HashMap<>(), () -> null);
        assertTrue(origin.isNone());
        Map<String, Object> payload = new LinkedHashMap<>();
        origin.addTo(payload);
        assertTrue(payload.isEmpty());
    }

    @Test
    public void testPropertiesWinOverEnvironmentAndRunner() {
        Map<String, String> env = new HashMap<>();
        env.put("SANSHAIN_BUILD_URL", "https://ci.acme.corp/env/1");
        env.put("SANSHAIN_CHANGE_URL", "https://git.acme.corp/env/pull/1");
        env.put("SANSHAIN_TICKETS", "ENV-1");
        env.put("SANSHAIN_NOTE", "from env");
        env.put("BUILD_URL", "https://jenkins.acme.corp/job/x/7/");
        SanshainOrigin origin = SanshainOrigin.resolve(" https://ci.acme.corp/prop/2 ", "https://git.acme.corp/prop/pull/2",
                "PROP-2, PROP-3 ,PROP-2,", " from property ", null, env, () -> null);
        assertEquals("https://ci.acme.corp/prop/2", origin.getBuildUrl());
        assertEquals("https://git.acme.corp/prop/pull/2", origin.getChangeUrl());
        assertEquals(Arrays.asList("PROP-2", "PROP-3"), origin.getTickets());
        assertEquals("from property", origin.getNote());
    }

    @Test
    public void testSanshainVariablesWinOverTheRunner() {
        Map<String, String> env = new HashMap<>();
        env.put("SANSHAIN_BUILD_URL", "https://ci.acme.corp/env/1");
        env.put("BUILD_URL", "https://jenkins.acme.corp/job/x/7/");
        env.put("CHANGE_URL", "https://git.acme.corp/x/pull/9");
        SanshainOrigin origin = SanshainOrigin.resolve(null, null, null, null, null, env, () -> null);
        assertEquals("https://ci.acme.corp/env/1", origin.getBuildUrl());
        assertEquals("https://git.acme.corp/x/pull/9", origin.getChangeUrl());
        assertTrue(origin.getTickets().isEmpty());
        assertNull(origin.getNote());
    }

    @Test
    public void testGitHubActionsVariables() {
        Map<String, String> env = new HashMap<>();
        env.put("GITHUB_SERVER_URL", "https://github.com");
        env.put("GITHUB_REPOSITORY", "acme/orders");
        env.put("GITHUB_RUN_ID", "123456");
        env.put("GITHUB_REF", "refs/pull/42/merge");
        SanshainOrigin origin = SanshainOrigin.resolve(null, null, null, null, null, env, () -> null);
        assertEquals("https://github.com/acme/orders/actions/runs/123456", origin.getBuildUrl());
        assertEquals("https://github.com/acme/orders/pull/42", origin.getChangeUrl());
        // A push build belongs to no change.
        env.put("GITHUB_REF", "refs/heads/main");
        assertNull(SanshainOrigin.resolve(null, null, null, null, null, env, () -> null).getChangeUrl());
    }

    @Test
    public void testGitLabCiVariables() {
        Map<String, String> env = new HashMap<>();
        env.put("CI_JOB_URL", "https://gitlab.acme.corp/acme/orders/-/jobs/777");
        env.put("CI_MERGE_REQUEST_PROJECT_URL", "https://gitlab.acme.corp/acme/orders");
        env.put("CI_MERGE_REQUEST_IID", "12");
        SanshainOrigin origin = SanshainOrigin.resolve(null, null, null, null, null, env, () -> null);
        assertEquals("https://gitlab.acme.corp/acme/orders/-/jobs/777", origin.getBuildUrl());
        assertEquals("https://gitlab.acme.corp/acme/orders/-/merge_requests/12", origin.getChangeUrl());
    }

    @Test
    public void testJenkinsVariables() {
        Map<String, String> env = new HashMap<>();
        env.put("BUILD_URL", "https://jenkins.acme.corp/job/orders/7/");
        env.put("CHANGE_URL", "https://bitbucket.acme.corp/projects/ORD/repos/orders/pull-requests/5");
        SanshainOrigin origin = SanshainOrigin.resolve(null, null, null, null, null, env, () -> null);
        assertEquals("https://jenkins.acme.corp/job/orders/7/", origin.getBuildUrl());
        assertEquals("https://bitbucket.acme.corp/projects/ORD/repos/orders/pull-requests/5", origin.getChangeUrl());
    }

    @Test
    public void testAddToSendsOnlyWhatIsSet() {
        SanshainOrigin origin = SanshainOrigin.resolve(null, null, "ORD-7", "Ship it", null, new HashMap<>(), () -> null);
        Map<String, Object> payload = new LinkedHashMap<>();
        origin.addTo(payload);
        assertEquals(2, payload.size());
        assertEquals(Arrays.asList("ORD-7"), payload.get("tickets"));
        assertEquals("Ship it", payload.get("note"));
        assertFalse(payload.containsKey("build_url"));
        assertFalse(payload.containsKey("change_url"));
    }

    private static String noGit() {
        throw new AssertionError("git must not be asked");
    }

    @Test
    public void testBranchPropertyWinsOverEverything() {
        Map<String, String> env = new HashMap<>();
        env.put("SANSHAIN_BRANCH", "env-branch");
        env.put("GITHUB_REF_NAME", "runner-branch");
        SanshainOrigin origin = SanshainOrigin.resolve(null, null, null, null, " prop-branch ", env, SanshainOriginTest::noGit);
        assertEquals("prop-branch", origin.getGitBranch());
        assertFalse(origin.isNone());
    }

    @Test
    public void testSanshainBranchWinsOverTheRunner() {
        Map<String, String> env = new HashMap<>();
        env.put("SANSHAIN_BRANCH", "env-branch");
        env.put("GITHUB_REF_NAME", "runner-branch");
        assertEquals("env-branch", SanshainOrigin.resolve(null, null, null, null, null, env, SanshainOriginTest::noGit).getGitBranch());
    }

    @Test
    public void testGitHubPullRequestNamesHeadAndBase() {
        Map<String, String> env = new HashMap<>();
        env.put("GITHUB_HEAD_REF", "feature/users");
        env.put("GITHUB_REF_NAME", "7/merge");
        env.put("GITHUB_BASE_REF", "main");
        SanshainOrigin origin = SanshainOrigin.resolve(null, null, null, null, null, env, SanshainOriginTest::noGit);
        assertEquals("feature/users", origin.getGitBranch());
        assertEquals("main", origin.getGitTargetBranch());
    }

    @Test
    public void testGitHubPushNamesTheRefAndNoTarget() {
        Map<String, String> env = new HashMap<>();
        env.put("GITHUB_HEAD_REF", "");
        env.put("GITHUB_REF_NAME", "main");
        SanshainOrigin origin = SanshainOrigin.resolve(null, null, null, null, null, env, SanshainOriginTest::noGit);
        assertEquals("main", origin.getGitBranch());
        assertNull(origin.getGitTargetBranch());
    }

    @Test
    public void testGitLabMergeRequestAndBranchPipeline() {
        Map<String, String> env = new HashMap<>();
        env.put("CI_MERGE_REQUEST_SOURCE_BRANCH_NAME", "feature/users");
        env.put("CI_COMMIT_REF_NAME", "refs/merge-requests/7/head");
        env.put("CI_MERGE_REQUEST_TARGET_BRANCH_NAME", "develop");
        SanshainOrigin origin = SanshainOrigin.resolve(null, null, null, null, null, env, SanshainOriginTest::noGit);
        assertEquals("feature/users", origin.getGitBranch());
        assertEquals("develop", origin.getGitTargetBranch());

        Map<String, String> branchPipeline = new HashMap<>();
        branchPipeline.put("CI_COMMIT_REF_NAME", "develop");
        assertEquals("develop", SanshainOrigin.resolve(null, null, null, null, null, branchPipeline, SanshainOriginTest::noGit).getGitBranch());
    }

    @Test
    public void testJenkinsChangeAndBranchBuild() {
        Map<String, String> env = new HashMap<>();
        env.put("CHANGE_BRANCH", "feature/users");
        env.put("BRANCH_NAME", "PR-7");
        env.put("CHANGE_TARGET", "main");
        SanshainOrigin origin = SanshainOrigin.resolve(null, null, null, null, null, env, SanshainOriginTest::noGit);
        assertEquals("feature/users", origin.getGitBranch());
        assertEquals("main", origin.getGitTargetBranch());

        Map<String, String> branchBuild = new HashMap<>();
        branchBuild.put("BRANCH_NAME", "main");
        assertEquals("main", SanshainOrigin.resolve(null, null, null, null, null, branchBuild, SanshainOriginTest::noGit).getGitBranch());
    }

    @Test
    public void testGitIsTheLastResort() {
        SanshainOrigin origin = SanshainOrigin.resolve(null, null, null, null, null, new HashMap<>(), () -> "local-work");
        assertEquals("local-work", origin.getGitBranch());
        assertNull(origin.getGitTargetBranch());
        assertTrue(SanshainOrigin.resolve(null, null, null, null, null, new HashMap<>(), () -> null).isNone());
    }

    @Test
    public void testBranchesTravelInThePayloadAndCanBeDropped() {
        Map<String, String> env = new HashMap<>();
        env.put("GITHUB_HEAD_REF", "feature/users");
        env.put("GITHUB_BASE_REF", "main");
        SanshainOrigin origin = SanshainOrigin.resolve(null, null, null, "Adds users", null, env, SanshainOriginTest::noGit);
        Map<String, Object> payload = new LinkedHashMap<>();
        origin.addTo(payload);
        assertEquals("feature/users", payload.get("git_branch"));
        assertEquals("main", payload.get("git_target_branch"));
        assertTrue(origin.toString().contains("branch=feature/users"), origin.toString());

        SanshainOrigin without = origin.withoutGitBranch();
        assertFalse(without.hasGitBranch());
        assertEquals("Adds users", without.getNote());
        assertTrue(SanshainOrigin.resolve(null, null, null, null, "b", new HashMap<>(), SanshainOriginTest::noGit).withoutGitBranch().isNone());
    }

    private static void git(java.io.File dir, String... args) throws Exception {
        java.util.List<String> command = new java.util.ArrayList<>(Arrays.asList("git", "-c", "user.name=t",
                "-c", "user.email=t@example.com", "-c", "commit.gpgsign=false"));
        command.addAll(Arrays.asList(args));
        Process process = new ProcessBuilder(command).directory(dir).redirectErrorStream(true).start();
        process.getInputStream().transferTo(java.io.OutputStream.nullOutputStream());
        assertEquals(0, process.waitFor(), String.join(" ", command));
    }

    private static boolean gitAvailable() {
        try {
            return new ProcessBuilder("git", "--version").start().waitFor() == 0;
        } catch (java.io.IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Test
    public void testGitHeadReadsTheCheckedOutBranch(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(gitAvailable(), "git is not installed");
        java.io.File repo = dir.toFile();
        git(repo, "init", "-q");
        git(repo, "commit", "-q", "--allow-empty", "-m", "start");
        git(repo, "checkout", "-q", "-b", "feature/users");
        assertEquals("feature/users", SanshainOrigin.gitHead(repo));

        git(repo, "checkout", "-q", "--detach");
        assertNull(SanshainOrigin.gitHead(repo), "a detached HEAD names no branch");
    }

    @Test
    public void testGitHeadReadsTheBranchFromAParentDirectory(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        java.nio.file.Files.createDirectories(dir.resolve(".git"));
        java.nio.file.Files.writeString(dir.resolve(".git/HEAD"), "ref: refs/heads/release/2.6.0\n");
        java.nio.file.Path module = java.nio.file.Files.createDirectories(dir.resolve("module/sub"));
        assertEquals("release/2.6.0", SanshainOrigin.gitHead(module.toFile()));
    }

    @Test
    public void testGitHeadFollowsTheGitdirOfALinkedWorkTree(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir)
            throws Exception {
        java.nio.file.Path gitDir = java.nio.file.Files.createDirectories(dir.resolve("main/.git/worktrees/wt"));
        java.nio.file.Files.writeString(gitDir.resolve("HEAD"), "ref: refs/heads/feature/users\n");
        java.nio.file.Path relative = java.nio.file.Files.createDirectories(dir.resolve("wt"));
        java.nio.file.Files.writeString(relative.resolve(".git"), "gitdir: ../main/.git/worktrees/wt\n");
        assertEquals("feature/users", SanshainOrigin.gitHead(relative.toFile()), "a relative gitdir");

        java.nio.file.Path absolute = java.nio.file.Files.createDirectories(dir.resolve("wt2"));
        java.nio.file.Files.writeString(absolute.resolve(".git"), "gitdir: " + gitDir.toAbsolutePath() + "\n");
        assertEquals("feature/users", SanshainOrigin.gitHead(absolute.toFile()), "an absolute gitdir");
    }

    @Test
    public void testGitHeadNamesNoBranchForADetachedOrUnreadableHead(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        java.nio.file.Path repo = java.nio.file.Files.createDirectories(dir.resolve("repo/.git"));
        java.nio.file.Files.writeString(repo.resolve("HEAD"), "4b825dc642cb6eb9a060e54bf8d69288fbee4904\n");
        assertNull(SanshainOrigin.gitHead(repo.getParent().toFile()), "a detached HEAD");

        java.nio.file.Files.writeString(repo.resolve("HEAD"), "");
        assertNull(SanshainOrigin.gitHead(repo.getParent().toFile()), "an empty HEAD");

        java.nio.file.Files.writeString(repo.resolve("HEAD"), "ref: refs/heads/   \n");
        assertNull(SanshainOrigin.gitHead(repo.getParent().toFile()), "a HEAD without a branch name");

        java.nio.file.Files.delete(repo.resolve("HEAD"));
        assertNull(SanshainOrigin.gitHead(repo.getParent().toFile()), "no HEAD at all");

        java.nio.file.Path file = java.nio.file.Files.createDirectories(dir.resolve("odd"));
        java.nio.file.Files.writeString(file.resolve(".git"), "not a gitdir line\n");
        assertNull(SanshainOrigin.gitHead(file.toFile()), "a .git file without gitdir");

        java.nio.file.Files.writeString(file.resolve(".git"), "");
        assertNull(SanshainOrigin.gitHead(file.toFile()), "an empty .git file");

        java.nio.file.Files.writeString(file.resolve(".git"), "gitdir: \u0000\n");
        assertNull(SanshainOrigin.gitHead(file.toFile()), "a gitdir that is no path");
    }

    @Test
    public void testGitHeadOutsideARepositoryIsNull(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        assertNull(SanshainOrigin.gitHead(dir.toFile()));
        assertNull(SanshainOrigin.gitHead(dir.resolve("missing").toFile()), "a directory that does not exist");
    }
}
