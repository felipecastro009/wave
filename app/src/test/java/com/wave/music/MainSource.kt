package com.wave.music

import java.io.File

/** Resolves production Kotlin sources without binding tests to one file per feature. */
internal object MainSource {
    private val root = File("src/main/java/com/wave/music")

    private val kotlinFiles: List<File> by lazy {
        root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .toList()
    }

    fun files(): List<File> = kotlinFiles

    fun read(relativePath: String): String {
        val exact = File(root, relativePath)
        if (exact.isFile) return exact.readText()

        val simpleName = relativePath.substringAfterLast('/')
        val matches = kotlinFiles.filter { it.name == simpleName }
        if (matches.isNotEmpty()) {
            return matches.joinToString("\n") { it.readText() }
        }

        // A feature may have been split into several files with new names.
        return all()
    }

    fun all(): String = kotlinFiles.joinToString("\n") { it.readText() }
}
