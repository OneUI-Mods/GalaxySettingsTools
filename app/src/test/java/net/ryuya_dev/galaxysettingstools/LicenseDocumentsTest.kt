package net.ryuya_dev.galaxysettingstools

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LicenseDocumentsTest {
    private val assets = File("src/main/assets")

    @Test
    fun catalogReferencesAllLicenseAssets() {
        val expected = mapOf(
            "app" to "ui-licenses/project.txt",
            "androidx" to "ui-licenses/apache.txt",
            "com.google.android.material:material" to "ui-licenses/apache.txt",
            "org.luckypray:dexkit" to "ui-licenses/dexkit.txt",
            "dev.rikka.ndk.thirdparty:cxx" to "ui-licenses/libcxx.txt",
            "com.google.flatbuffers:flatbuffers-java" to "ui-licenses/apache.txt",
            "org.jetbrains.kotlin:kotlin-stdlib" to "ui-licenses/kotlin.txt",
            "dev.ryuya.xposedkit:xposed-runtime-kit" to "ui-licenses/project.txt",
        )
        val entries = LicenseDocuments.catalog("app", "GalaxySettingsTools") { path -> path }
        assertEquals(expected.size, entries.size)
        assertEquals(expected, entries.associate { it.id to it.read() })

        val files = assets.resolve("ui-licenses").walkTopDown().filter { it.isFile }.toList()
        assertEquals(expected.values.toSet(), files.map { it.relativeTo(assets).invariantSeparatorsPath }.toSet())
        for (file in files) {
            assertTrue(file.path, file.readText().isNotBlank())
        }
    }

    @Test
    fun dexKitIncludesCompleteLgplV3AndGplV3() {
        val bytes = assets.resolve("ui-licenses/dexkit.txt").readBytes()
        val text = bytes.decodeToString()
        for (title in listOf("GNU LESSER GENERAL PUBLIC LICENSE", "GNU GENERAL PUBLIC LICENSE")) {
            assertTrue(title, text.substringAfter(title, "").trimStart().startsWith("Version 3, 29 June 2007"))
        }
        // 本文の途中の欠落も検出できるよう、参照元の DEXKIT-2.3.1.txt の SHA-256 と照合する。
        assertEquals(
            "41d5f455fd3514b0f0ff15412a8b3252821d59981cc797a23ff817958b16bde3",
            MessageDigest.getInstance("SHA-256").digest(bytes).toHexString(),
        )
    }
}
