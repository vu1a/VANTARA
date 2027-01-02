package com.vantara.plugins.translation

import android.content.Context
import android.content.res.AssetManager
import java.io.File

// أدوات مشتركة لمقاييس JVM. خط الأساس القديم (route/analyze/render) يُعاد من الالتزام b12dd45b.
/** العين الثانية من موارد المستودع، كما يضعها التطبيق من موارده. */
internal fun lineEye(repo: File) { LineEye.model = { File(repo, "android/app/src/main/assets/translation/ppocrv6-tiny-det.onnx").readBytes() } }
internal fun benchContext(repo: File, models: File, out: File): Context {
    val home = File(out, "home").apply { mkdirs() }
    val link = File(home, "translation-models").apply { mkdirs() }
    for (f in models.listFiles()!!) File(link, f.name).let { if (!it.exists()) java.nio.file.Files.createLink(it.toPath(), f.toPath()) }
    return Context(home, File(home, "cache").apply { mkdirs() }, AssetManager(File(repo, "android/app/src/main/assets")))
}
internal fun arabicFor(source: String): String {
    val words = listOf("لا", "أعرف", "ما", "الذي", "حدث", "هنا", "لكن", "علينا", "الرحيل", "الآن", "قبل", "الفجر")
    val n = maxOf(1, source.split(" ").size * 4 / 5)
    return (0 until n).joinToString(" ") { words[it % words.size] }
}
internal fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
internal fun perfJson(p: Perf) = "{\"stages\":{" + p.nanos.entries.joinToString(",") { "${q(it.key)}:${it.value / 100000 / 10.0}" } + "},\"counts\":{" + p.counts.entries.joinToString(",") { "${q(it.key)}:${it.value}" } + "}}"
