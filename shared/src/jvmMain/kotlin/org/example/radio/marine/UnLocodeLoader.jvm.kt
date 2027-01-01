package org.example.radio.marine

import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val LOCODE_CSV_NAMES = listOf(
    "UNLOCODE CodeListPart1.csv",
    "UNLOCODE CodeListPart2.csv",
    "UNLOCODE CodeListPart3.csv",
)

private fun openLocodeStream(name: String): InputStream? {
    val resourcePath = "locode/$name"
    val classLoader = UnLocodeRepository::class.java.classLoader
    classLoader?.getResourceAsStream(resourcePath)?.let { return it }

    // Fallback to relative filesystem paths if running outside packaged resources
    var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
    repeat(4) {
        val current = dir ?: return@repeat
        val candidates = listOf(
            File(current, "shared/src/jvmMain/resources/locode/$name"),
            File(current, "locode/$name"),
            File(current, "csv/$name"),
        )
        candidates.firstOrNull { it.isFile && it.canRead() }?.let { return it.inputStream() }
        dir = current.parentFile
    }
    return null
}

internal actual suspend fun loadUnLocodeRepositoryOnIo(): UnLocodeRepository = withContext(Dispatchers.IO) {
    val repo = UnLocodeRepository()

    openLocodeStream("countries")?.bufferedReader(StandardCharsets.UTF_8)?.use { reader ->
        repo.loadCountries(reader.lineSequence())
    }

    val readers = LOCODE_CSV_NAMES.mapNotNull { name ->
        openLocodeStream(name)?.bufferedReader(StandardCharsets.UTF_8)
    }
    try {
        repo.loadFromLineSequences(readers.map { it.lineSequence() })
    } finally {
        readers.forEach { runCatching { it.close() } }
    }

    repo
}
