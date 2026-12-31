package com.karuhundeveloper.androidvps.core

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * PaperMC (Minecraft server) installer + settings editor.
 *
 * Installing a version automatically installs the matching Temurin JRE arm64 into
 * `/opt/java/<major>` and links `/usr/bin/java`. Settings live in the standard Paper/YAML
 * files under `/opt/papermc/`.
 */
class PaperManager(private val chroot: Chroot) {

    data class ReleaseBuild(val version: String, val build: Int, val jar: String)

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    companion object {
        const val DIR = "/opt/papermc"
        private val FALLBACK = listOf("1.21.4", "1.21.1", "1.20.6", "1.20.4", "1.19.4")

        /** Paper version -> required Java LTS major. */
        fun javaMajor(version: String): Int {
            val parts = version.removePrefix("1.").split('.').map { it.toIntOrNull() ?: 0 }
            val minor = parts.firstOrNull() ?: 21
            val patch = parts.getOrElse(1) { 0 }
            return when {
                minor > 20 || (minor == 20 && patch >= 5) -> 21
                minor >= 18 -> 17
                minor == 17 -> 16
                minor >= 16 -> 11
                else -> 8
            }
        }

        /** RAM profile presets from the settings sketch. */
        const val PRESET_HEMAT = "1G"
        const val PRESET_OPTIMAL = "2G"
        const val PRESET_VANILLA = "vanilla"
    }

    fun versions(): List<String> = runCatching {
        val body = get("https://api.papermc.io/v2/projects/paper")
        val arr = JSONObject(body).optJSONArray("versions") ?: return@runCatching FALLBACK
        buildList { for (i in 0 until arr.length()) add(arr.optString(i)) }.reversed()
    }.getOrDefault(FALLBACK).ifEmpty { FALLBACK }

    fun latestBuild(version: String): ReleaseBuild? = runCatching {
        val json = JSONObject(get("https://api.papermc.io/v2/projects/paper/versions/$version/builds"))
        val arr = json.optJSONArray("builds") ?: return@runCatching null
        val last = arr.optJSONObject(arr.length() - 1) ?: return@runCatching null
        val build = last.optInt("build", -1)
        val jar = last.optJSONObject("downloads")?.optJSONObject("application")?.optString("name").orEmpty()
        if (build < 0 || jar.isBlank()) null else ReleaseBuild(version, build, jar)
    }.getOrNull()

    /**
     * Downloads the matching JRE (if needed) and Paper jar inside the chroot. Runs through
     * [Chroot.spawn] by the caller if a long install is desired; this method is the script.
     */
    fun installScript(version: String): String {
        val major = javaMajor(version)
        return """
            set -e
            mkdir -p $DIR /opt/java
            JAVA=/usr/bin/java
            if [ ! -x "${'$'}JAVA" ] || [ "$(${'$'}JAVA -version 2>&1 | head -n1 | grep -oE '[0-9]+' | head -n1)" != "$major" ]; then
              echo "Downloading Temurin JRE $major (aarch64)…"
              curl -fsSL -o /tmp/jre.tar.gz "https://api.adoptium.net/v3/binary/latest/$major/ga/linux/aarch64/jre/hotspot/normal/eclipse"
              rm -rf /opt/java/$major
              mkdir -p /opt/java/$major
              tar -xzf /tmp/jre.tar.gz -C /opt/java/$major --strip-components=1
              rm -f /tmp/jre.tar.gz
              ln -sf /opt/java/$major/bin/java /usr/bin/java
              ln -sf /opt/java/$major/bin/javac /usr/bin/javac 2>/dev/null || true
            fi
            echo "Fetching Paper $version build metadata…"
            META=$(curl -fsSL "https://api.papermc.io/v2/projects/paper/versions/$version/builds")
            BUILD=$(printf '%s' "${'$'}META" | tail -c 4000 | grep -oE '"build":[0-9]+' | tail -n1 | cut -d: -f2)
            JAR=$(printf '%s' "${'$'}META" | tail -c 4000 | grep -oE '"name":"paper-[^"]+\.jar"' | tail -n1 | cut -d'"' -f4)
            [ -n "${'$'}BUILD" ] && [ -n "${'$'}JAR" ] || { echo "Could not resolve Paper build"; exit 1; }
            echo "Downloading ${'$'}JAR (build ${'$'}BUILD)…"
            curl -fsSL -o "$DIR/paper-$version.jar" \
              "https://api.papermc.io/v2/projects/paper/versions/$version/builds/${'$'}BUILD/downloads/${'$'}JAR"
            echo "$version" > $DIR/.paper_version
            echo "eula=true" > $DIR/eula.txt
            echo "Installed Paper $version with Java $major"
        """.trimIndent()
    }

    fun startCommand(ramMb: Int, gc: String): String {
        val flags = when (gc) {
            "aikar" -> "-XX:+UseG1GC -XX:+ParallelRefProcEnabled -XX:MaxGCPauseMillis=200 " +
                "-XX:+UnlockExperimentalVMOptions -XX:+DisableExplicitGC -XX:+AlwaysPreTouch " +
                "-XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 -XX:G1HeapRegionSize=8M"
            "zgc" -> "-XX:+UseZGC -XX:+ZGenerational"
            else -> ""
        }
        return "/usr/bin/java -Xms${ramMb}M -Xmx${ramMb}M $flags -jar $DIR/paper-\$(cat $DIR/.paper_version).jar nogui"
    }

    // ---- settings files ---------------------------------------------------------------

    fun readProperties(): Map<String, String> = readKeyValues("$DIR/server.properties")

    /** Updates key=value lines without disturbing comments or other keys. */
    fun setProperty(key: String, value: String): Boolean {
        val path = "$DIR/server.properties"
        val lines = chroot.execCapture("cat $path 2>/dev/null").second.lineSequence().toList()
        var found = false
        val out = buildList {
            for (line in lines) {
                val trimmed = line.trim()
                if (!trimmed.startsWith("#") && trimmed.contains('=') &&
                    trimmed.substringBefore('=').trim() == key
                ) {
                    add("$key=$value"); found = true
                } else add(line)
            }
            if (!found) add("$key=$value")
        }
        return writeGuest(path, out.joinToString("\n") + "\n")
    }

    /**
     * Sets a YAML path such as `spawn-limits.monsters` in one of the standard Paper config
     * files. Rewrites only the line under the matching parent key block.
     */
    fun setYaml(file: String, path: String, value: String): Boolean {
        val full = when (file) {
            "bukkit" -> "$DIR/bukkit.yml"
            "spigot" -> "$DIR/spigot.yml"
            else -> "$DIR/paper-world-defaults.yml"
        }
        val parts = path.split('.')
        if (parts.size < 2) return false
        val lines = chroot.execCapture("cat $full 2>/dev/null").second.lineSequence().toList()
        var parent: String? = null
        var inBlock = false
        var found = false
        val out = mutableListOf<String>()
        for (line in lines) {
            val indent = line.length - line.trimStart().length
            val trimmed = line.trim()
            if (indent == 0 && trimmed.endsWith(":")) {
                if (inBlock && !found) {
                    out.add("  ${parts.last()}: $value"); found = true
                }
                parent = trimmed.removeSuffix(":").trim()
                inBlock = parent == parts[0]
                out.add(line)
                continue
            }
            if (inBlock && indent >= 2 && trimmed.startsWith("${parts.last()}:")) {
                out.add("  ${parts.last()}: $value"); found = true
            } else out.add(line)
        }
        if (!found) {
            if (parent != parts[0]) { out.add("${parts[0]}:"); inBlock = true }
            out.add("  ${parts.last()}: $value")
        }
        return writeGuest(full, out.joinToString("\n") + "\n")
    }

    fun readKeyValues(path: String): Map<String, String> = buildMap {
        for (raw in chroot.execCapture("cat $path 2>/dev/null").second.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || !line.contains('=')) continue
            put(line.substringBefore('=').trim(), line.substringAfter('=').trim())
        }
    }

    private fun writeGuest(path: String, content: String): Boolean {
        val host = "${chroot.rootfs().trimEnd('/')}$path"
        return Root.writeText(host, content)
    }

    private fun get(url: String): String = http.newCall(
        Request.Builder().url(url).header("Accept", "application/json").build(),
    ).execute().use { response ->
        if (!response.isSuccessful) error("HTTP ${response.code}")
        response.body?.string().orEmpty()
    }
}
