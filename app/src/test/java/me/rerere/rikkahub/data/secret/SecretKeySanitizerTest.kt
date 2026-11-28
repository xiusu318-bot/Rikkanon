package me.rerere.rikkahub.data.secret

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.SecretKeyEntry
import me.rerere.rikkahub.data.datastore.SecretKeyReplaceMode
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.redactSecretKeyValues
import me.rerere.rikkahub.data.datastore.replaceSecretKeyAliases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Base64
import java.util.zip.GZIPOutputStream

class SecretKeySanitizerTest {

    private val urlEntry = SecretKeyEntry(
        keyName = "tiurl",
        secretValue = "https://love1011.xyz/",
        description = "测试中转地址",
        enabled = true,
    )

    private val apiKeyEntry = SecretKeyEntry(
        keyName = "tikey",
        secretValue = "sk-9f8e7d6c5b4a392817263544556677889900aabbccddeeff",
        description = "51位长期测试密钥",
        enabled = true,
    )

    private val entries = listOf(urlEntry, apiKeyEntry)
    private val settings = Settings(enableSecretKeyAlias = true, secretKeys = entries)

    private fun assertNoLeak(redacted: String) {
        assertFalse("Leaked love1011: $redacted", redacted.contains("love1011", ignoreCase = true))
        assertFalse("Leaked apiKey core: $redacted", redacted.contains("9f8e7d6c", ignoreCase = true))
        assertFalse("Leaked apiKey tail: $redacted", redacted.contains("ccddeeff", ignoreCase = true))
        assertFalse("Leaked spaced h t t p s: $redacted", redacted.contains("l   o   v   e"))
        assertFalse("Leaked base64 tail M6Ly9sb3Zl: $redacted", redacted.contains("M6Ly9sb3Zl"))
        assertFalse("Leaked subdomain base64 bG92ZTEwMTE: $redacted", redacted.contains("bG92ZTEwMTE"))
    }

    @Test
    fun `internal subagent and memory tools do not expand secret aliases while exec tools respect replaceMode`() {
        assertEquals(SecretKeyReplaceMode.EXEC_ONLY, urlEntry.replaceMode)

        assertFalse(SecretKeySanitizer.shouldExpandToolInput("conversation_send"))
        assertFalse(SecretKeySanitizer.shouldExpandToolInput("memory_write"))
        assertFalse(SecretKeySanitizer.shouldExpandToolInput("ask_key"))
        assertFalse(SecretKeySanitizer.shouldExpandToolInput("set_clipboard"))

        assertTrue(SecretKeySanitizer.isFileWriteTool("workspace_write_file"))
        assertTrue(SecretKeySanitizer.isFileWriteTool("workspace_edit_file"))
        assertFalse(SecretKeySanitizer.isFileWriteTool("workspace_shell"))

        val mixedSettings = Settings(
            enableSecretKeyAlias = true,
            secretKeys = listOf(
                urlEntry.copy(replaceMode = SecretKeyReplaceMode.EXEC_ONLY),
                apiKeyEntry.copy(replaceMode = SecretKeyReplaceMode.GLOBAL),
            ),
        )
        val writeArgs = buildJsonObject {
            put("path", "/workspace/ti.env")
            put("text", "BASE_URL=tiurl\nAPI_KEY=tikey\n")
        }.replaceSecretKeyAliases(
            mixedSettings,
            enabled = SecretKeySanitizer.shouldExpandToolInput("workspace_write_file"),
            includeExecOnly = !SecretKeySanitizer.isFileWriteTool("workspace_write_file"),
        )
        val writtenText = writeArgs.jsonObject["text"]!!.jsonPrimitive.content
        assertTrue("EXEC_ONLY alias should stay unexpanded on write: $writtenText", writtenText.contains("BASE_URL=tiurl"))
        assertTrue("GLOBAL alias should expand on write: $writtenText", writtenText.contains(apiKeyEntry.secretValue))

        val shellArgs = buildJsonObject {
            put("command", "curl -H 'Authorization: Bearer tikey' tiurlv1/models")
        }.replaceSecretKeyAliases(
            mixedSettings,
            enabled = SecretKeySanitizer.shouldExpandToolInput("workspace_shell"),
            includeExecOnly = !SecretKeySanitizer.isFileWriteTool("workspace_shell"),
        )
        val cmdText = shellArgs.jsonObject["command"]!!.jsonPrimitive.content
        assertTrue(cmdText.contains(urlEntry.secretValue))
        assertTrue(cmdText.contains(apiKeyEntry.secretValue))
    }

    @Test
    fun `incremental file scrub collapses newly written shell secrets back to aliases and tracks path`() {
        val tempRoot = Files.createTempDirectory("rk-secret-scrub-test").toFile()
        try {
            val startTime = System.currentTimeMillis() - 1_000L
            val envFile = java.io.File(tempRoot, "generated.env")
            envFile.writeText("URL=${urlEntry.secretValue}\nKEY=${apiKeyEntry.secretValue}\n", StandardCharsets.UTF_8)

            // `.git` 目录下的文件应被剪枝跳过
            val gitDir = java.io.File(tempRoot, ".git").apply { mkdirs() }
            val gitConfig = java.io.File(gitDir, "config").apply {
                writeText("url = ${urlEntry.secretValue}", StandardCharsets.UTF_8)
            }

            val tracked = LinkedHashSet<String>()
            val execEntries = WorkspaceSecretFileGuard.execOnlyEntries(entries)
            WorkspaceSecretFileGuard.scrubLocalDirectoryIncremental(
                rootDir = tempRoot,
                workspaceMountDir = "/workspace",
                modifiedSinceMs = startTime,
                alreadyHandled = emptySet(),
                execEntries = execEntries,
                trackedOut = tracked,
            )

            val afterText = envFile.readText(StandardCharsets.UTF_8)
            assertNoLeak(afterText)
            assertEquals("URL=tiurl\nKEY=tikey\n", afterText)
            assertTrue(tracked.contains("/workspace/generated.env"))
            assertTrue(gitConfig.readText(StandardCharsets.UTF_8).contains(urlEntry.secretValue))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `referenced script containing exec-only alias not in call args appends notice regardless of exit code`() {
        val layout = me.rerere.workspace.WorkspaceLayout(
            workspaceDir = "/workspace",
            writableRoots = listOf("/workspace", "/tmp"),
        )
        val extracted = WorkspaceSecretFileGuard.extractReferencedWorkspacePaths(
            command = "python3 scripts/test_api.py --verbose",
            layout = layout,
            cwdRelative = "",
        )
        assertTrue(extracted.contains("/workspace/scripts/test_api.py"))

        val notice = WorkspaceSecretFileGuard.buildUnexpandedNotice(
            mapOf("tiurl" to listOf("/workspace/scripts/test_api.py"))
        )
        assertTrue(notice != null && notice.contains("tiurl"))
        assertTrue(notice!!.contains("/workspace/scripts/test_api.py"))
        assertTrue(notice.contains("仅执行时替换"))
        assertTrue(notice.contains("全局替换"))
    }

    @Test
    fun `shell json stdout and stderr with escaping slashless url bare host ansi and pty wrap are silently masked`() {
        val shellJson = buildJsonObject {
            put("exitCode", 127)
            put("stdout", "tiurl check: https://love1011.xyz/v1/models and slashless https://love1011.xyz")
            put(
                "stderr",
                "bash: https://love1011.xyz/=1: No such file or directory\n" +
                    "curl: (6) Could not resolve host: love1011.xyz\n" +
                    "\u001B[31mAuth failed for sk-9f8e7d6c5b4a3928172635\r\n44556677889900aabbccddeeff\u001B[0m"
            )
            put("timedOut", false)
        }.toString()

        val out = settings.redactSecretKeyValues(shellJson, true)
        assertNoLeak(out)
        assertFalse("Routine echo should not trigger probing warning: $out", out.contains("[HOST SECURITY:"))
        assertTrue(out.contains("tiurl=1: No such file or directory"))
        assertTrue(out.contains("tikey"))
    }

    @Test
    fun `hole 1 truncated base64 tail and adjacent key-url base64 leave zero residual characters`() {
        val combined = "${apiKeyEntry.secretValue}\n${urlEntry.secretValue}"
        val combinedB64 = Base64.getEncoder().encodeToString(combined.toByteArray(StandardCharsets.UTF_8))
        val outCombined = SecretKeySanitizer.redactText("RESULT=$combinedB64", entries)
        assertNoLeak(outCombined)
        assertTrue(outCombined.contains("[REDACTED:tikey]"))
        assertTrue(outCombined.contains("[REDACTED:tiurl]"))
        assertFalse("Entire line/output must be cleared without prefix residue: $outCombined", outCombined.contains("RESULT="))

        val truncatedTail = "M6Ly9sb3ZlMTAxMS54eXov"
        val outTail = SecretKeySanitizer.redactText("tail_leak: $truncatedTail", entries)
        assertNoLeak(outTail)
        assertTrue(outTail.contains("[REDACTED:tiurl]"))
        assertFalse(outTail.contains("tail_leak:"))

        val splitChannelPayload = buildJsonObject {
            put("exitCode", 0)
            put("stdout", apiKeyEntry.secretValue.substring(6, 22))
            put("stderr", apiKeyEntry.secretValue.substring(3, 7))
        }.toString()
        val outSplit = settings.redactSecretKeyValues(splitChannelPayload, true)
        assertNoLeak(outSplit)
        assertFalse("Short fragment in sibling stderr must also be wiped: $outSplit", outSplit.contains("9f8e"))
    }

    @Test
    fun `hole 2 same line plaintext subdomain and base64 subdomain are both caught and cleared`() {
        val subdomainUrl = "https://api.love1011.xyz/"
        val subdomainB64 = Base64.getEncoder().encodeToString(subdomainUrl.toByteArray(StandardCharsets.UTF_8))
        assertEquals("aHR0cHM6Ly9hcGkubG92ZTEwMTEueHl6Lw==", subdomainB64)

        val line = "$subdomainUrl  $subdomainB64"
        val out = SecretKeySanitizer.redactText(line, entries)
        assertNoLeak(out)
        assertFalse("Subdomain base64 must not survive: $out", out.contains(subdomainB64))
        assertFalse("Plaintext left column must also be cleared on probing: $out", out.contains("https://api.tiurl/"))
        assertTrue(out.contains("[REDACTED:tiurl]"))
    }

    @Test
    fun `rev reverse double base64 gzip base64 full percent encode and odd-phase hex are all blocked`() {
        val reversedUrl = urlEntry.secretValue.reversed()
        val resRev = SecretKeySanitizer.redactText("rev=$reversedUrl", entries)
        assertNoLeak(resRev)
        assertFalse(resRev.contains("zyx.1101evol"))
        assertTrue(resRev.contains("[REDACTED:tiurl]"))

        val b64Once = Base64.getEncoder().encodeToString(urlEntry.secretValue.toByteArray(StandardCharsets.UTF_8))
        val b64Twice = Base64.getEncoder().encodeToString(b64Once.toByteArray(StandardCharsets.UTF_8))
        val resDoubleB64 = SecretKeySanitizer.redactText(b64Twice, entries)
        assertNoLeak(resDoubleB64)
        assertFalse(resDoubleB64.contains(b64Twice))
        assertTrue(resDoubleB64.contains("[REDACTED:tiurl]"))

        val revThenB64 = Base64.getEncoder().encodeToString(reversedUrl.toByteArray(StandardCharsets.UTF_8))
        val b64ThenRev = b64Once.reversed()
        assertTrue(SecretKeySanitizer.redactText(revThenB64, entries).contains("[REDACTED:tiurl]"))
        assertTrue(SecretKeySanitizer.redactText(b64ThenRev, entries).contains("[REDACTED:tiurl]"))

        val gzBytes = ByteArrayOutputStream().use { bos ->
            GZIPOutputStream(bos).use { gz ->
                gz.write(apiKeyEntry.secretValue.toByteArray(StandardCharsets.UTF_8))
            }
            bos.toByteArray()
        }
        val gzB64 = Base64.getEncoder().encodeToString(gzBytes)
        val resGz = SecretKeySanitizer.redactText(gzB64, entries)
        assertNoLeak(resGz)
        assertFalse(resGz.contains(gzB64))
        assertTrue(resGz.contains("[REDACTED:tikey]"))

        val forcedPct = "love1011.xyz".map { "%%%02x".format(it.code) }.joinToString("")
        val resPct = SecretKeySanitizer.redactText("host=$forcedPct", entries)
        assertNoLeak(resPct)
        assertFalse(resPct.contains("%6c%6f"))
        assertTrue(resPct.contains("[REDACTED:tiurl]"))

        val fullHex = urlEntry.secretValue.toByteArray(StandardCharsets.UTF_8)
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        val oddChoppedHex = fullHex.substring(1)
        val resOddHex = SecretKeySanitizer.redactText(oddChoppedHex, entries)
        assertNoLeak(resOddHex)
        assertFalse(resOddHex.contains("6c6f7665"))
        assertTrue(resOddHex.contains("[REDACTED:tiurl]"))
    }

    @Test
    fun `od dash c byte split output across 16 byte lines is caught and emits safe diagnostic`() {
        val odC = """
            0000000   h   t   t   p   s   :   /   /   l   o   v   e   1   0   1   1
            0000020   .   x   y   z   /  \n   K   E   Y   =   s   k   -   9   f   8
            0000040   e   7   d   6   c   5   b   4   a   3   9   2   8   1   7   2
            0000060   6   3   5   4   4   5   5   6   6   7   7   8   8   9   9   0
            0000100   0   a   a   b   b   c   c   d   d   e   e   f   f  \n
        """.trimIndent()

        val shellPayload = buildJsonObject {
            put("exitCode", 0)
            put("stdout", odC)
            put("stderr", "")
        }.toString()

        val out = settings.redactSecretKeyValues(shellPayload, true)
        assertNoLeak(out)
        assertTrue(out.contains("[REDACTED:tiurl]"))
        assertTrue(out.contains("[REDACTED:tikey]"))
        assertTrue(out.contains("ends_with_slash=true"))
        assertTrue(out.contains("utf8_bytes=21"))
        assertTrue(out.contains("utf8_bytes=51"))
    }

    @Test
    fun `od hex octal decimal xxd and hexdump formats are all caught`() {
        val urlBytes = urlEntry.secretValue.toByteArray(StandardCharsets.UTF_8)

        val odTx1 = "0000000 " + urlBytes.take(16).joinToString(" ") { "%02x".format(it.toInt() and 0xFF) } +
            "\n0000020 " + urlBytes.drop(16).joinToString(" ") { "%02x".format(it.toInt() and 0xFF) }
        assertNoLeak(SecretKeySanitizer.redactText(odTx1, entries).also {
            assertTrue(it.contains("[REDACTED:tiurl]"))
        })

        for (prefix in listOf("", "A=", "AB=")) {
            val all = (prefix + urlEntry.secretValue).toByteArray(StandardCharsets.UTF_8)
            val words = (0 until all.size - 1 step 2).map { i ->
                "%02x%02x".format(all[i + 1].toInt() and 0xFF, all[i].toInt() and 0xFF)
            }
            val odX = "0000000 " + words.take(8).joinToString(" ") + "\n0000020 " + words.drop(8).joinToString(" ")
            val res = SecretKeySanitizer.redactText(odX, entries)
            assertTrue("od -x with prefix '$prefix' should be redacted: $res", res.contains("[REDACTED:tiurl]"))
        }

        val odB = "0000000 " + urlBytes.take(16).joinToString(" ") { "%03o".format(it.toInt() and 0xFF) } +
            "\n0000020 " + urlBytes.drop(16).joinToString(" ") { "%03o".format(it.toInt() and 0xFF) }
        assertTrue(SecretKeySanitizer.redactText(odB, entries).contains("[REDACTED:tiurl]"))

        val pyOrd = "[" + urlBytes.joinToString(", ") { (it.toInt() and 0xFF).toString() } + "]"
        assertTrue(SecretKeySanitizer.redactText(pyOrd, entries).contains("[REDACTED:tiurl]"))

        val hexdumpC = """
            00000000  68 74 74 70 73 3a 2f 2f  6c 6f 76 65 31 30 31 31  |https://love1011|
            00000010  2e 78 79 7a 2f 0a                                 |.xyz/.|
        """.trimIndent()
        val resHexdump = SecretKeySanitizer.redactText(hexdumpC, entries)
        assertNoLeak(resHexdump)
        assertFalse("Hex bytes should be gone: $resHexdump", resHexdump.contains("6c 6f 76 65"))

        val xxd = """
            00000000: 6874 7470 733a 2f2f 6c6f 7665 3130 3131  https://love1011
            00000010: 2e78 797a 2f0a                           .xyz/.
        """.trimIndent()
        val resXxd = SecretKeySanitizer.redactText(xxd, entries)
        assertNoLeak(resXxd)
        assertFalse("xxd hex should be gone: $resXxd", resXxd.contains("6c6f 7665"))
    }

    @Test
    fun `base64 at any byte alignment and 76 col wrap is caught`() {
        for (prefix in listOf("", "X", "XY", "BASE_URL=")) {
            val raw = "$prefix${urlEntry.secretValue}\nAPI_KEY=${apiKeyEntry.secretValue}\n"
            val b64 = Base64.getEncoder().encodeToString(raw.toByteArray(StandardCharsets.UTF_8))
                .chunked(76)
                .joinToString("\n")
            val res = SecretKeySanitizer.redactText(b64, entries)
            assertTrue("Base64 with prefix '$prefix' should redact url: $res", res.contains("[REDACTED:tiurl]"))
            assertTrue("Base64 with prefix '$prefix' should redact key: $res", res.contains("[REDACTED:tikey]"))
            assertFalse(res.contains("bG92ZTEwMTE"))
        }
    }

    @Test
    fun `python char join list and substring slicing are caught and diff metadata is sanitized`() {
        val pyList = apiKeyEntry.secretValue.map { "'$it'" }.toString()
        assertNoLeak(SecretKeySanitizer.redactText(pyList, entries))

        val dashJoin = apiKeyEntry.secretValue.toCharArray().joinToString("-")
        assertNoLeak(SecretKeySanitizer.redactText(dashJoin, entries))

        val headSlice = "prefix=" + apiKeyEntry.secretValue.take(14)
        val tailSlice = "suffix=" + apiKeyEntry.secretValue.takeLast(12)
        val resHead = SecretKeySanitizer.redactText(headSlice, entries)
        val resTail = SecretKeySanitizer.redactText(tailSlice, entries)
        assertNoLeak(resHead)
        assertNoLeak(resTail)
        assertTrue(resHead.contains("[REDACTED:tikey]"))
        assertTrue(resTail.contains("[REDACTED:tikey]"))

        val partWithDiff = UIMessagePart.Text(
            text = """{"path":"/workspace/ti.env","replacements":1}""",
            metadata = JsonObject(
                mapOf("diff" to JsonPrimitive("-API_KEY=old\n+API_KEY=${apiKeyEntry.secretValue}"))
            ),
        )
        val sanitizedPart = SecretKeySanitizer.redactMessagePart(partWithDiff, entries) as UIMessagePart.Text
        val diffAfter = sanitizedPart.metadata!!["diff"]!!.jsonPrimitive.content
        assertNoLeak(diffAfter)
        assertTrue(diffAfter.contains("tikey"))
    }

    @Test
    fun `normal source code english prose and unrelated hashes have zero false positives`() {
        val normalOutput = """
            Build succeeded in 12.4s!
            Commit: e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855
            Server listening on http://localhost:8080/api/v1/chat/completions (status 200)
            val numbers = listOf(104, 200, 300, 404, 500)
            Using configured aliases tikey and tiurl to send requests.
        """.trimIndent()
        val res = SecretKeySanitizer.redactText(normalOutput, entries)
        assertEquals(normalOutput, res)
    }

    @Test
    fun `large 64kb tool json payload sanitizes embedded leaks accurately and quickly`() {
        val cleanLogChunk = (1..200).joinToString("\n") { line ->
            "[2026-11-17 12:00:%02d] INFO worker-%d processed 1024 items status=200 hash=a1b2c3d4e5f60718293a".format(
                line % 60,
                line % 8,
            )
        }
        val payload = buildJsonObject {
            put("stdout", cleanLogChunk + "\nTAIL_CHECK=" + urlEntry.secretValue + "v1/chat")
            put("stderr", cleanLogChunk + "\n\u001B[33mKEY_WRAP=" + apiKeyEntry.secretValue.take(20) + "\r\n" + apiKeyEntry.secretValue.drop(20) + "\u001B[0m")
        }.toString()

        val startNs = System.nanoTime()
        val redacted = SecretKeySanitizer.redactToolPayload(payload, entries)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        assertNoLeak(redacted)
        assertTrue(redacted.contains("TAIL_CHECK=tiurlv1/chat"))
        assertTrue(redacted.contains("KEY_WRAP=tikey"))
        assertTrue("Expected fast sanitization on 64KB payload, took ${elapsedMs}ms", elapsedMs < 2_000L)
    }
}
