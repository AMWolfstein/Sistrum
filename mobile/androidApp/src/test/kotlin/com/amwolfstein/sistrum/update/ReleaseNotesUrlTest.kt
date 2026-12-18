package com.amwolfstein.sistrum.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReleaseNotesUrlTest {
    @Test fun preservesGitHubUploadedImageAndExternalLinks() {
        val image = "https://github.com/user-attachments/assets/abc-123"
        assertEquals(image, releaseNotesUrl(image, "2.0.0", image = true))
        assertEquals("https://example.com/notes", releaseNotesUrl("https://example.com/notes", "2.0.0"))
    }

    @Test fun resolvesRepositoryImagesAndLinksAtTheReleaseTag() {
        assertEquals(
            "https://raw.githubusercontent.com/AMWolfstein/Sistrum/android-v2.0.0/docs/image.png",
            releaseNotesUrl("./docs/image.png", "2.0.0", image = true),
        )
        assertEquals(
            "https://github.com/AMWolfstein/Sistrum/blob/android-v2.0.0/README.md",
            releaseNotesUrl("README.md", "2.0.0"),
        )
    }

    @Test fun rejectsLocalFilesExecutableLinksAndMalformedUrls() {
        for (url in listOf(
            "file:///private/image.png",
            "content://private/image",
            "javascript:alert(1)",
            "data:image/png;base64,test",
            "https://",
            "https://user:password@example.com/image",
            "bad url",
            "http://raw.githubusercontent.com/AMWolfstein/Sistrum/main/image.png",
            "http://github.com/AMWolfstein/Sistrum/blob/main/image.png",
            "https://evil.example/image.png",
            "https://raw.githubusercontent.com/other/repo/image.png",
        )) {
            assertNull(url, releaseNotesUrl(url, "2.0.0", image = true))
        }
        for (url in listOf(
            "file:///private/image.png",
            "content://private/image",
            "javascript:alert(1)",
            "data:image/png;base64,test",
            "https://",
            "https://user:password@example.com/image",
            "bad url",
            "http://example.com/notes",
        )) {
            assertNull(url, releaseNotesUrl(url, "2.0.0"))
        }
    }
}
