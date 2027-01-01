package org.example.radio.marine

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class UnLocodeRepository {

    // Maps valid 5-character UN/LOCODEs, e.g. "LVLPX" -> "Liepaja"
    var portMap: Map<String, String> = emptyMap()
        private set

    private var countries: Map<String, String> = emptyMap()

    fun loadCountries(lines: Sequence<String>) {
        countries = buildMap {
            lines.forEach { line ->
                val row = line.removePrefix("\uFEFF")
                if (row.length >= 2) {
                    val name = row.drop(2).trim()
                    if (name.isNotEmpty()) put(row.take(2).uppercase(), name)
                }
            }
        }
    }

    fun loadFromLineSequences(sources: List<Sequence<String>>): List<Int> {
        val tempMap = HashMap<String, String>(25000)

        val counts = sources.map { lines ->
            var locationCount = 0
            lines.forEach lineLoop@{ line ->
                if (line.isBlank()) return@lineLoop

                val cols = parseCsvLine(line)
                if (cols.size < 7) return@lineLoop

                val change = cols[0].trim()
                val country = cols[1].trim()
                val location = cols[2].trim()
                val name = cols[3].trim()
                val nameAscii = cols[4].trim()
                val function = cols[6].trim()

                // 1. Filter out cross-reference ('='), deleted ('X'), and incomplete rows
                if (change == "=" || change == "X" || country.isEmpty() || location.isEmpty()) {
                    return@lineLoop
                }

                // 2. Keep only seaports ('1') and airports/heliports ('4')
                if (!function.contains('1') && !function.contains('4')) {
                    return@lineLoop
                }

                // 3. Build 5-character key and store in map
                val code = "$country$location".replace(Regex("\\s+"), "").uppercase()
                val displayName = name.ifEmpty { nameAscii }

                if (displayName.isNotEmpty()) {
                    tempMap[code] = displayName
                    locationCount++
                }
            }
            locationCount
        }
        portMap = tempMap
        return counts
    }

    /**
     * Looks up a raw AIS destination code (automatically normalizing spaces and hyphens,
     * e.g. "LVLPX", "LV LPX", or "LV-LPX" -> "Latvia - Liepaja").
     * Avoids misinterpreting plain multi-letter city names (e.g. "COPENHAGEN" or "ROTTERDAM")
     * or already-resolved strings ("Latvia - Liepaja").
     */
    fun lookupDestination(rawAisDestination: String): String? {
        val trimmed = rawAisDestination.trim()
        if (trimmed.length < 5 || trimmed.contains(" - ")) return null

        // If it's a single plain word of 6+ letters with no separator (e.g. "ROTTERDAM", "COPENHAGEN"),
        // treat it as free-text rather than slicing its first 5 characters as a UN/LOCODE.
        val upper = trimmed.uppercase()
        if (upper.length > 5 && upper.all { it in 'A'..'Z' }) {
            return null
        }

        // Remove spaces and hyphens, e.g. "LV LPX" or "LV-LPX" -> "LVLPX"
        val cleaned = upper
            .replace(" ", "")
            .replace("-", "")
            .trim()

        if (cleaned.length < 5) return null
        val code = cleaned.take(5)
        val harbour = portMap[code] ?: return null
        val prefix = code.take(2)
        return "${countries[prefix] ?: prefix} - $harbour"
    }

    private fun parseCsvLine(line: String): List<String> {
        val result = ArrayList<String>(12)
        val current = StringBuilder()
        var inQuotes = false

        for (char in line) {
            when (char) {
                '"' -> inQuotes = !inQuotes
                ',' if !inQuotes -> {
                    result.add(current.toString())
                    current.clear()
                }
                else -> current.append(char)
            }
        }
        result.add(current.toString())
        return result
    }
}

internal expect suspend fun loadUnLocodeRepositoryOnIo(): UnLocodeRepository

object AisDestinationResolver {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutableLoadedVersion = mutableIntStateOf(0)
    val loadedVersion: State<Int> get() = mutableLoadedVersion

    private val loadDeferred: CompletableDeferred<UnLocodeRepository> by lazy {
        val deferred = CompletableDeferred<UnLocodeRepository>()
        scope.launch {
            try {
                val repo = loadUnLocodeRepositoryOnIo()
                repository = repo
                mutableLoadedVersion.intValue++
                deferred.complete(repo)
            } catch (ex: Throwable) {
                deferred.completeExceptionally(ex)
            }
        }
        deferred
    }

    @kotlin.concurrent.Volatile
    private var repository: UnLocodeRepository? = null

    fun preloadInBackground() {
        loadDeferred
    }

    suspend fun ensureLoaded(): UnLocodeRepository {
        return loadDeferred.await()
    }

    /**
     * Returns the resolved UN/LOCODE destination (e.g. "Latvia - Liepaja") if found,
     * otherwise returns the raw decoded AIS destination string unchanged.
     */
    fun resolveDestination(rawDestination: String?): String? {
        if (rawDestination.isNullOrBlank()) return null
        val repo = repository
        if (repo == null) {
            preloadInBackground()
            return rawDestination
        }
        return repo.lookupDestination(rawDestination) ?: rawDestination
    }
}
