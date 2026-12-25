package com.hdhr.nibs.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {

    @Test
    fun `isNewerVersion compares semantic versions accurately`() {
        assertTrue(GitHubUpdateChecker.isNewerVersion("v0.3.0", "0.2.0"))
        assertTrue(GitHubUpdateChecker.isNewerVersion("v1.0.0", "0.9.9"))
        assertTrue(GitHubUpdateChecker.isNewerVersion("0.2.1", "0.2.0"))
        assertTrue(GitHubUpdateChecker.isNewerVersion("v0.2.10", "0.2.9"))

        assertFalse(GitHubUpdateChecker.isNewerVersion("v0.2.0", "0.2.0"))
        assertFalse(GitHubUpdateChecker.isNewerVersion("v0.1.9", "0.2.0"))
        assertFalse(GitHubUpdateChecker.isNewerVersion("v0.3.0-rc1", "0.2.0"))
        assertFalse(GitHubUpdateChecker.isNewerVersion("latest", "0.2.0"))
    }

    @Test
    fun `isAllowedReleaseUrl allows only HTTPS GitHub release URLs for HDHR Nibs`() {
        assertTrue(GitHubUpdateChecker.isAllowedReleaseUrl("https://github.com/HDHR/Nibs/releases"))
        assertTrue(GitHubUpdateChecker.isAllowedReleaseUrl("https://github.com/HDHR/Nibs/releases/tag/v0.3.0"))

        assertFalse(GitHubUpdateChecker.isAllowedReleaseUrl("http://github.com/HDHR/Nibs/releases/tag/v0.3.0"))
        assertFalse(GitHubUpdateChecker.isAllowedReleaseUrl("https://evil.example.com/HDHR/Nibs/releases/tag/v0.3.0"))
        assertFalse(GitHubUpdateChecker.isAllowedReleaseUrl("https://github.com/Other/Repo/releases/tag/v0.3.0"))
        assertFalse(GitHubUpdateChecker.isAllowedReleaseUrl("javascript:alert(1)"))
    }

    @Test
    fun `parseReleaseJson returns UpdateAvailable only for newer valid release`() {
        val newer = """{"tag_name":"v0.3.0","html_url":"https://github.com/HDHR/Nibs/releases/tag/v0.3.0"}"""
        val result = GitHubUpdateChecker.parseReleaseJson(newer, "0.2.0")
        assertEquals(
            UpdateCheckResult.UpdateAvailable(
                ReleaseInfo(
                    tagName = "v0.3.0",
                    versionName = "0.3.0",
                    htmlUrl = "https://github.com/HDHR/Nibs/releases/tag/v0.3.0",
                ),
            ),
            result,
        )

        val same = """{"tag_name":"v0.2.0","html_url":"https://github.com/HDHR/Nibs/releases/tag/v0.2.0"}"""
        assertEquals(UpdateCheckResult.UpToDate("0.2.0"), GitHubUpdateChecker.parseReleaseJson(same, "0.2.0"))

        val badHost = """{"tag_name":"v0.3.0","html_url":"https://evil.example.com/releases/tag/v0.3.0"}"""
        assertTrue(GitHubUpdateChecker.parseReleaseJson(badHost, "0.2.0") is UpdateCheckResult.Error)
    }
}
