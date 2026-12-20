package com.music.spotui.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Jetpack Compose's `painterResource` only accepts raster assets (PNG/JPG/WEBP) and `<vector>` XMLs.
 * Passing `<bitmap>` wrapper XMLs (used by Android adaptive launcher icons) crashes at runtime —
 * which previously crashed the startup update prompt as soon as a newer GitHub release existed.
 */
class ComposeDrawableSafetyTest {
    private val xmlHeaderOrComment = Regex("""<\?.*?\?>|<!--.*?-->""", setOf(RegexOption.DOT_MATCHES_ALL))
    private val rootTag = Regex("""<([A-Za-z0-9_.-]+)\b""")
    private val painterRes = Regex("""painterResource\(\s*(?:[A-Za-z0-9_.]+\.)?R\.(?:drawable|mipmap)\.([A-Za-z0-9_]+)\s*\)""")
    private val resRef = Regex("""R\.(?:drawable|mipmap)\.([A-Za-z0-9_]+)""")

    @Test
    fun composeNeverUsesNonVectorXmlDrawables() {
        val javaRoot = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val resRoot = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }

        val nonVectorXml = mutableMapOf<String, String>()
        resRoot.listFiles().orEmpty()
            .filter { it.isDirectory && (it.name.startsWith("drawable") || it.name.startsWith("mipmap")) }
            .forEach { dir ->
                dir.listFiles().orEmpty()
                    .filter { it.isFile && it.extension == "xml" }
                    .forEach { xml ->
                        val cleaned = xmlHeaderOrComment.replace(xml.readText(), "")
                        val root = rootTag.find(cleaned)?.groupValues?.get(1) ?: return@forEach
                        if (root != "vector") nonVectorXml[xml.nameWithoutExtension] = root
                    }
            }

        val violations = mutableListOf<String>()
        javaRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val text = file.readText()
                painterRes.findAll(text).forEach { match ->
                    val name = match.groupValues[1]
                    val tag = nonVectorXml[name] ?: return@forEach
                    val line = text.take(match.range.first).count { it == '\n' } + 1
                    violations += "${file.path}:$line painterResource($name) points to <$tag> XML"
                }
                // Catch indirect helpers like SupporterSheet.iconMark(accent) passed to painterResource.
                resRef.findAll(text).forEach { match ->
                    val name = match.groupValues[1]
                    if (nonVectorXml[name] == "bitmap") {
                        val line = text.take(match.range.first).count { it == '\n' } + 1
                        violations += "${file.path}:$line references <bitmap> wrapper XML $name"
                    }
                }
            }

        assertTrue(
            "Non-vector XML drawables cannot be loaded by Compose painterResource:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }
}
