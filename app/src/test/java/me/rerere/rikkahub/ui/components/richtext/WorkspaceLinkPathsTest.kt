package me.rerere.rikkahub.ui.components.richtext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WorkspaceLinkPathsTest {
    @Test
    fun `bare rootfs absolute path parses as absolute`() {
        val parsed = WorkspaceLinkPaths.parse("/workspace/hub/a.png")
        assertEquals(WorkspaceLinkPaths.Kind.ABSOLUTE, parsed?.kind)
        assertEquals("/workspace/hub/a.png", parsed?.rootfsPath)
    }

    @Test
    fun `sandbox single double and triple slash forms normalize to rootfs path`() {
        val expected = "/workspace/continue-button-preview.html"
        listOf(
            "sandbox:/workspace/continue-button-preview.html",
            "sandbox:///workspace/continue-button-preview.html",
            "sandbox://workspace/continue-button-preview.html",
            "SANDBOX:/workspace/continue-button-preview.html",
        ).forEach { url ->
            val parsed = WorkspaceLinkPaths.parse(url)
            assertEquals(url, WorkspaceLinkPaths.Kind.SANDBOX, parsed?.kind)
            assertEquals(url, expected, parsed?.rootfsPath)
        }
    }

    @Test
    fun `file uri parses without losing rootfs prefix and handles localhost`() {
        assertEquals("/workspace/a.png", WorkspaceLinkPaths.parse("file:///workspace/a.png")?.rootfsPath)
        assertEquals("/workspace/a.png", WorkspaceLinkPaths.parse("file://localhost/workspace/a.png")?.rootfsPath)
        assertEquals("/workspace/a.png", WorkspaceLinkPaths.parse("file://workspace/a.png")?.rootfsPath)
        assertEquals(WorkspaceLinkPaths.Kind.FILE_URI, WorkspaceLinkPaths.parse("file:///workspace/a.png")?.kind)
    }

    @Test
    fun `non workspace schemes are never treated as workspace paths`() {
        listOf(
            "https://example.com/workspace/a.png",
            "http://example.com/a.png",
            "data:image/png;base64,AAAA",
            "content://media/external/images/media/1",
            "mailto:test@example.com",
            "javascript:alert(1)",
            "about:blank",
            "//example.com/a.png",
            "C:\\Users\\test\\a.png",
            "c:/Users/test/a.png",
        ).forEach { url ->
            assertNull(url, WorkspaceLinkPaths.parse(url))
        }
    }

    @Test
    fun `relative paths resolve against cwd and normalize dot segments`() {
        assertEquals(
            "/workspace/docs/a.html",
            WorkspaceLinkPaths.parse("./a.html", baseDir = "/workspace/docs/")?.rootfsPath,
        )
        assertEquals(
            "/workspace/a.png",
            WorkspaceLinkPaths.parse("../a.png", baseDir = "/workspace/docs")?.rootfsPath,
        )
        assertEquals(
            "/workspace/docs/sub/a.png",
            WorkspaceLinkPaths.parse("sub\\a.png", baseDir = "/workspace/docs")?.rootfsPath,
        )
        assertEquals(
            "/etc/passwd",
            WorkspaceLinkPaths.parse("../../etc/passwd", baseDir = "/workspace/docs")?.rootfsPath,
        )
    }

    @Test
    fun `query and fragment are stripped before percent decoding`() {
        assertEquals(
            "/workspace/a?b#c.png",
            WorkspaceLinkPaths.parse("/workspace/a%3Fb%23c.png?download=1#top")?.rootfsPath,
        )
    }

    @Test
    fun `percent encoded utf8 and spaces decode while literal plus is preserved`() {
        assertEquals(
            "/workspace/图片 1+2.png",
            WorkspaceLinkPaths.parse("/workspace/%E5%9B%BE%E7%89%87%201+2.png")?.rootfsPath,
        )
    }

    @Test
    fun `literal emoji survives alongside percent encoding`() {
        assertEquals(
            "/workspace/图-🚀.png",
            WorkspaceLinkPaths.parse("/workspace/%E5%9B%BE-🚀.png")?.rootfsPath,
        )
    }

    @Test
    fun `anchors empty strings and roots are ignored`() {
        assertNull(WorkspaceLinkPaths.parse("#section"))
        assertNull(WorkspaceLinkPaths.parse(""))
        assertNull(WorkspaceLinkPaths.parse("   "))
        assertEquals("/workspace", WorkspaceLinkPaths.parse("/workspace/")?.rootfsPath)
        assertNull(WorkspaceLinkPaths.parse("sandbox:/"))
        assertNull(WorkspaceLinkPaths.parse("/workspace/a%00b.png"))
    }

    @Test
    fun `angle bracket wrapped destinations are unwrapped`() {
        assertEquals(
            "/workspace/my file.html",
            WorkspaceLinkPaths.parse("<sandbox:/workspace/my%20file.html>")?.rootfsPath,
        )
    }

    @Test
    fun `remote ssh style base directory is honored for relative paths`() {
        assertEquals(
            "/home/user/project/out/shot.png",
            WorkspaceLinkPaths.parse("out/shot.png", baseDir = "/home/user/project")?.rootfsPath,
        )
    }
}
