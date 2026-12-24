package com.videotbd.core

import kotlinx.serialization.json.Json

/**
 * Project files: indented JSON, defaults left out (as the desktop ProjectFile.cpp), unknown fields ignored
 * so older builds open newer files where they can. A newer format version is refused.
 */
object ProjectJson {
    val json = Json {
        prettyPrint = true
        encodeDefaults = false
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    class FormatException(message: String) : Exception(message)

    fun encode(p: Project): String = json.encodeToString(Project.serializer(), p)

    fun decode(text: String): Project {
        val p = json.decodeFromString(Project.serializer(), text)
        if (p.format != Project.FORMAT) throw FormatException("Not a VidGO project")
        if (p.version > Project.VERSION) throw FormatException("Made by a newer version of VidGO")
        return TimelineEdit.migrate(p)
    }
}
