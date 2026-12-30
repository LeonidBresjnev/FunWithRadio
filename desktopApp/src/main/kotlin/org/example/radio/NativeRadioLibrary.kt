package org.example.radio

import java.io.IOException
import java.net.JarURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.use

internal object NativeRadioLibrary {
    private var loaded = false

    @Synchronized
    fun load() {
        if (loaded) return

        val nativeDirectory = Files.createTempDirectory("radio-native-")
        nativeDirectory.toFile().deleteOnExit()
        val nativeResource = NativeRadioLibrary::class.java.getResource("/native/radio_native.dll")
            ?: throw IOException("native/radio_native.dll was not packaged")
        extractNativeLibraries(nativeResource, nativeDirectory)

        val rtlSdrLibrary = nativeDirectory.resolve("librtlsdr.dll")
        if (Files.isRegularFile(rtlSdrLibrary)) {
            Files.list(nativeDirectory).use { libraries ->
                libraries
                    .filter { it.fileName.toString().endsWith(".dll", ignoreCase = true) }
                    .filter { it.fileName.toString() != "librtlsdr.dll" && it.fileName.toString() != "radio_native.dll" }
                    .sorted()
                    .forEach { System.load(it.toAbsolutePath().toString()) }
            }
            rtlSdrLibrary.toFile().deleteOnExit()
            System.load(rtlSdrLibrary.toAbsolutePath().toString())
        }

        val nativeLibrary = nativeDirectory.resolve("radio_native.dll")
        nativeLibrary.toFile().deleteOnExit()
        System.load(nativeLibrary.toAbsolutePath().toString())
        loaded = true
    }

    private fun extractNativeLibraries(nativeResource: URL, nativeDirectory: Path) {
        when (nativeResource.protocol) {
            "file" -> {
                val resourceDirectory = Paths.get(nativeResource.toURI()).parent
                Files.list(resourceDirectory).use { resources ->
                    resources
                        .filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".dll", ignoreCase = true) }
                        .forEach { resource -> Files.copy(resource, nativeDirectory.resolve(resource.fileName)) }
                }
            }

            "jar" -> {
                val connection = nativeResource.openConnection() as JarURLConnection
                connection.useCaches = false
                connection.jarFile.use { jar ->
                    val entries = jar.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        val filename = entry.name.removePrefix("native/")
                        if (entry.isDirectory || !entry.name.startsWith("native/") || '/' in filename ||
                            !filename.endsWith(".dll", ignoreCase = true)
                        ) {
                            continue
                        }

                        jar.getInputStream(entry).use { input ->
                            Files.copy(input, nativeDirectory.resolve(filename))
                        }
                    }
                }
            }

            else -> throw IOException("Unsupported native resource location: ${nativeResource.protocol}")
        }

        Files.list(nativeDirectory).use { libraries ->
            libraries.forEach { it.toFile().deleteOnExit() }
        }
    }
}