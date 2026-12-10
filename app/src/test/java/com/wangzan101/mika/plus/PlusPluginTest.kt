package com.wangzan101.mika.plus

import com.wangzan101.mika.plugin.PluginInstaller
import com.wangzan101.mika.plugin.PluginManifest
import com.wangzan101.mika.plugin.PluginRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Встроенный плагин «Славик Plus» (assets/plus/plugin) проходит проверки установщика Mika и его навыки читаются. */
class PlusPluginTest {
    @get:Rule val tmp = TemporaryFolder()

    private val plugin: File by lazy {
        var dir = File(System.getProperty("user.dir")).canonicalFile
        while (dir.parentFile != null && !File(dir, "app/src/main/assets/plus/plugin").isDirectory) dir = dir.parentFile!!
        File(dir, "app/src/main/assets/plus/plugin").also { check(it.isDirectory) }
    }

    @Test fun manifestIsValidForForkVersions() {
        val m = PluginManifest.parse(File(plugin, "manifest.json").readText())
        assertEquals(PlusPlugin.ID, m.id)
        assertTrue(m.validate("0.1.58-plus.1").toString(), m.validate("0.1.58-plus.1").isEmpty())
        for (s in m.skills) assertTrue(s.name, File(plugin, "${s.path}/SKILL.md").isFile)
    }

    @Test fun installsAndEverySkillIsReadable() {
        val zip = File(tmp.root, "p.zip")
        ZipOutputStream(zip.outputStream()).use { z ->
            plugin.walkTopDown().filter { it.isFile }.forEach { f ->
                z.putNextEntry(ZipEntry(f.relativeTo(plugin).invariantSeparatorsPath)); z.write(f.readBytes()); z.closeEntry()
            }
        }
        val files = tmp.newFolder("files")
        val record = PluginInstaller(files, appVersion = "0.1.58-plus.1").installZip(zip).getOrThrow()
        assertEquals(listOf("svodka", "otvet-za-menya", "rezhimy", "na-nout").sorted(), record.skillNames.sorted())
        val registry = PluginRegistry(files, CoroutineScope(Dispatchers.Unconfined), appVersion = "0.1.58-plus.1")
        val entries = registry.skillsProvider.entries()
        assertEquals(4, entries.size)
        for (e in entries) assertTrue(e.name, registry.skillsProvider.read(e, "SKILL.md").orEmpty().length > 200)
    }
}
