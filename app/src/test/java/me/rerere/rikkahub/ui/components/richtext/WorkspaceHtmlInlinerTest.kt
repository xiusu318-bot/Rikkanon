package me.rerere.rikkahub.ui.components.richtext

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class WorkspaceHtmlInlinerTest {
    private val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3)

    @Test
    fun `relative workspace images inline to data uri and srcset is removed`() = runTest {
        val html = """
            <html><body>
            <img id="a" src="./pic.png" srcset="pic.png 2x">
            <img id="b" src="https://example.com/net.png">
            <img id="c" src="data:image/png;base64,AAAA">
            </body></html>
        """.trimIndent()
        val files = mapOf("/workspace/site/pic.png" to pngBytes)

        val out = inlineWorkspaceHtmlAssets(html, "/workspace/site") { path, _ -> files[path] }

        val expectedData = "data:image/png;base64,${Base64.getEncoder().encodeToString(pngBytes)}"
        assertTrue(out, out.contains("src=\"$expectedData\""))
        assertFalse(out, out.contains("srcset="))
        assertTrue(out, out.contains("src=\"https://example.com/net.png\""))
        assertTrue(out, out.contains("src=\"data:image/png;base64,AAAA\""))
    }

    @Test
    fun `sandbox uri inside html img also resolves`() = runTest {
        val html = """<img src="sandbox:/workspace/pic.png">"""
        val out = inlineWorkspaceHtmlAssets(html, "/workspace") { path, _ ->
            if (path == "/workspace/pic.png") pngBytes else null
        }
        assertTrue(out.contains("data:image/png;base64,"))
    }

    @Test
    fun `local css and classic js inline without entity escaping`() = runTest {
        val js = "if (a < b && c > d) { console.log(\"x & y\"); }"
        val html = """
            <html><head>
            <meta charset="gbk">
            <link rel="stylesheet" href="style.css">
            </head><body>
            <script src="app.js"></script>
            <script type="module" src="mod.mjs"></script>
            </body></html>
        """.trimIndent()
        val files = mapOf(
            "/workspace/style.css" to ".card > a { color: red; }".toByteArray(StandardCharsets.UTF_8),
            "/workspace/app.js" to js.toByteArray(StandardCharsets.UTF_8),
            "/workspace/mod.mjs" to "export const x = 1;".toByteArray(StandardCharsets.UTF_8),
        )

        val out = inlineWorkspaceHtmlAssets(html, "/workspace") { path, _ -> files[path] }

        assertFalse(out, out.contains("<link"))
        assertTrue(out, out.contains("<style>.card > a { color: red; }</style>"))
        assertTrue(out, out.contains("<script>$js</script>"))
        assertFalse(out, out.contains("&lt;"))
        assertTrue(out, out.contains("<script type=\"module\" src=\"mod.mjs\"></script>"))
        assertTrue(out, out.contains("charset=\"utf-8\""))
        assertFalse(out, out.contains("gbk"))
    }

    @Test
    fun `site root asset path falls back to html directory`() = runTest {
        val html = """<img src="/img/logo.png">"""
        val out = inlineWorkspaceHtmlAssets(html, "/workspace/site") { path, _ ->
            if (path == "/workspace/site/img/logo.png") pngBytes else null
        }
        assertTrue(out.contains("data:image/png;base64,"))
    }

    @Test
    fun `missing local assets stay untouched without failing preview`() = runTest {
        val html = """<body><img src="missing.png"><script src="missing.js"></script></body>"""
        val out = inlineWorkspaceHtmlAssets(html, "/workspace") { _, _ -> null }
        assertTrue(out, out.contains("src=\"missing.png\""))
        assertTrue(out, out.contains("src=\"missing.js\""))
    }

    @Test
    fun `asset reader never receives limit above per file cap`() = runTest {
        val html = """<img src="big.png">"""
        var seenMax = 0L
        inlineWorkspaceHtmlAssets(html, "/workspace") { _, maxBytes ->
            seenMax = maxBytes
            null
        }
        assertEquals(12L * 1024 * 1024, seenMax)
    }
}
