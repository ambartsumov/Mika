package com.wangzan101.mika.plus

import android.content.res.AssetManager
import android.util.Log
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.plugin.PluginInstaller
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/**
 * Mika Plus: плагин «Славик Plus» (навыки сводки, ответов в его стиле, режимов, «скинь на ноут») лежит в
 * assets/plus/plugin и ставится тем же установщиком, что и плагины из файла. Ставим, когда его нет или в сборке
 * версия новее; выключенный человеком плагин при обновлении остаётся выключенным (так устроен PluginRegistry.install).
 */
object PlusPlugin {
    private const val TAG = "MikaPlus"
    private const val ASSET_DIR = "plus/plugin"
    const val ID = "slavik.plus"

    fun ensureInstalled(app: MikaApp) {
        thread(name = "mika-plus-plugin", isDaemon = true) {
            runCatching {
                val bundled = bundledVersion(app.assets) ?: return@thread
                val installed = app.plugins.plugins.value.firstOrNull { it.id == ID }?.version
                if (installed == bundled) return@thread
                val zip = File(app.cacheDir, "slavik-plus-plugin.zip")
                ZipOutputStream(zip.outputStream()).use { out -> addDir(app.assets, ASSET_DIR, "", out) }
                PluginInstaller(app.filesDir).installZip(zip).onSuccess { app.plugins.install(it) }.getOrThrow()
                zip.delete()
                Log.i(TAG, "plugin $ID $installed → $bundled")
            }.onFailure { Log.w(TAG, "plugin install failed", it) }
        }
    }

    private fun bundledVersion(assets: AssetManager): String? = runCatching {
        val text = assets.open("$ASSET_DIR/manifest.json").bufferedReader().use { it.readText() }
        Regex(""""version"\s*:\s*"([^"]+)"""").find(text)?.groupValues?.get(1)
    }.getOrNull()

    /** Каталог assets целиком в zip; у файла list() пустой — так отличаем файлы от каталогов. */
    private fun addDir(assets: AssetManager, assetPath: String, zipPath: String, out: ZipOutputStream) {
        for (name in assets.list(assetPath).orEmpty()) {
            val child = "$assetPath/$name"
            val entry = if (zipPath.isEmpty()) name else "$zipPath/$name"
            if (assets.list(child).isNullOrEmpty()) {
                out.putNextEntry(ZipEntry(entry))
                assets.open(child).use { it.copyTo(out) }
                out.closeEntry()
            } else {
                addDir(assets, child, entry, out)
            }
        }
    }
}
