package com.wangzan101.mika.plus

import android.content.Context
import android.util.Log
import com.wangzan101.mika.core.learn.memory.MemoryKind
import com.wangzan101.mika.core.learn.memory.MemorySource
import com.wangzan101.mika.memory.MemoryRuntime
import java.io.File
import kotlin.concurrent.thread

/**
 * Перенос «что Mika должна знать обо мне» из других ассистентов: текстовые файлы (.txt, .md) в
 * Android/data/com.wangzan101.mika/files/import/ — одна строка = один факт (как список «Сохранённые воспоминания»
 * в ChatGPT или память Claude). При открытии Mika строки добавляются в память, файл переименовывается в *.imported.
 * Повторы и то, что фильтр памяти считает чувствительным (пароли, номера карт), не добавляются.
 */
object MemoryImport {
    private const val TAG = "MikaImport"

    fun runOnce(context: Context) {
        val dir = context.getExternalFilesDir("import") ?: return
        val files = dir.listFiles { f -> f.isFile && (f.name.endsWith(".txt") || f.name.endsWith(".md")) }.orEmpty()
        if (files.isEmpty()) return
        thread(name = "mika-memory-import") { files.forEach { runCatching { import(context, it) }.onFailure { e -> Log.w(TAG, "import ${it.name}", e) } } }
    }

    private fun import(context: Context, file: File) {
        val store = MemoryRuntime.of(context).store()
        val known = store.items.value.map { it.content.lowercase() }.toMutableSet()
        var added = 0
        var skipped = 0
        for (line in facts(file.readText())) {
            if (line.lowercase() in known) { skipped++; continue }
            val r = store.add(kind(line), line, keywords = emptyList(),
                source = MemorySource(type = "import", quote = null, atMs = System.currentTimeMillis()))
            if (r.isSuccess) { added++; known += line.lowercase() } else skipped++
        }
        file.renameTo(File(file.parentFile, file.name + ".imported"))
        Log.i(TAG, "${file.name}: added $added, skipped $skipped")
    }

    /** Строки-факты: без маркеров списка и заголовков, длиннее 200 знаков делятся по предложениям. */
    internal fun facts(text: String): List<String> = text.lines()
        .map { it.trim().removePrefix("-").removePrefix("*").removePrefix("•").trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .flatMap { line -> if (line.length <= 200) listOf(line) else line.split(Regex("""(?<=[.!?])\s+""")).filter { it.isNotBlank() }.map { it.take(200) } }

    private fun kind(line: String): MemoryKind =
        if (Regex("""(?i)\b(люблю|нравится|не нравится|предпочитаю|хочу чтобы|не люблю|prefer|like|dislike)\b""").containsMatchIn(line)) MemoryKind.preference
        else MemoryKind.fact
}
