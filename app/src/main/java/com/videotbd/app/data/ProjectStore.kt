package com.videotbd.app.data

import android.content.Context
import android.util.Log
import com.videotbd.core.MediaItem
import com.videotbd.core.Project
import com.videotbd.core.ProjectJson
import com.videotbd.core.newId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** What the home grid shows for a project. */
data class ProjectSummary(
    val id: String,
    val name: String,
    val durationUs: Long,
    val modifiedMs: Long,
    /** The first main-track clip's media and source time, for the thumbnail. */
    val coverMedia: MediaItem?,
    val coverSourceUs: Long,
    val aspect: Float,
)

/**
 * Projects as JSON files in files/projects/<id>.json. Writes are atomic (temp file + rename) and serialized.
 * Loaded projects are kept in memory, so opening one just created or saved is instant.
 */
class ProjectStore(context: Context) {
    private val dir = File(context.filesDir, "projects").apply { mkdirs() }
    private val mutex = Mutex()
    private val cache = HashMap<String, Project>()
    private val _summaries = MutableStateFlow<List<ProjectSummary>?>(null)
    val summaries: StateFlow<List<ProjectSummary>?> = _summaries

    private fun file(id: String) = File(dir, "$id.json")

    private fun summary(p: Project): ProjectSummary {
        val first = p.main.clips.firstOrNull()
        return ProjectSummary(p.id, p.name, p.durationUs, p.modifiedMs, p.mediaById(first?.mediaId), first?.sourceInUs ?: 0, p.canvas.aspect)
    }

    suspend fun refresh() = withContext(Dispatchers.IO) {
        val list = (dir.listFiles { f -> f.name.endsWith(".json") } ?: emptyArray()).mapNotNull { f ->
            val id = f.name.removeSuffix(".json")
            try {
                val p = mutex.withLock { cache[id] } ?: ProjectJson.decode(f.readText()).also { p -> mutex.withLock { cache[id] = p } }
                summary(p)
            } catch (e: Exception) {
                Log.w("ProjectStore", "Unreadable project ${f.name}", e)
                null
            }
        }.sortedByDescending { it.modifiedMs }
        _summaries.value = list
    }

    suspend fun load(id: String): Project? = withContext(Dispatchers.IO) {
        mutex.withLock { cache[id] } ?: try {
            ProjectJson.decode(file(id).readText()).also { p -> mutex.withLock { cache[id] = p } }
        } catch (e: Exception) {
            Log.w("ProjectStore", "Load $id failed", e)
            null
        }
    }

    /** Saves atomically; stamps the modified time. Returns the saved project. */
    suspend fun save(project: Project, touch: Boolean = true): Project = withContext(Dispatchers.IO) {
        mutex.withLock {
            val p = if (touch) project.copy(modifiedMs = System.currentTimeMillis()) else project
            val tmp = File(dir, "${p.id}.json.tmp")
            tmp.writeText(ProjectJson.encode(p))
            try {
                Files.move(tmp.toPath(), file(p.id).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Exception) {
                if (!tmp.renameTo(file(p.id))) {
                    file(p.id).delete()
                    tmp.renameTo(file(p.id))
                }
            }
            cache[p.id] = p
            _summaries.value?.let { list ->
                _summaries.value = (list.filter { it.id != p.id } + summary(p)).sortedByDescending { it.modifiedMs }
            }
            p
        }
    }

    suspend fun rename(id: String, name: String) {
        val p = load(id) ?: return
        save(p.copy(name = name))
    }

    suspend fun duplicate(id: String): String? {
        val p = load(id) ?: return null
        val copy = p.copy(id = newId(), name = p.name + " copy", createdMs = System.currentTimeMillis())
        save(copy)
        return copy.id
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            file(id).delete()
            cache.remove(id)
            _summaries.value = _summaries.value?.filter { it.id != id }
        }
    }
}
