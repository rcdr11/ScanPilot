package de.rea.scanpilot.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File

/**
 * Hält die Dokumentliste im Speicher und schreibt sie als JSON-Index auf die Platte.
 * Die Bilddateien liegen je Dokument in files/docs/<docId>/.
 */
class DocumentStore(context: Context) {
    private val root = File(context.filesDir, "docs").apply { mkdirs() }
    private val indexFile = File(context.filesDir, "index.json")
    private val foldersFile = File(context.filesDir, "folders.json")
    private val mutex = Mutex()
    private val _documents = MutableStateFlow(load())
    val documents: StateFlow<List<ScanDocument>> = _documents.asStateFlow()

    private val _folders = MutableStateFlow(loadFolders())
    /** Ordnernamen, alphabetisch; auch leere Ordner bleiben erhalten. */
    val folders: StateFlow<List<String>> = _folders.asStateFlow()

    suspend fun addFolder(name: String) = mutex.withLock {
        val clean = name.trim()
        if (clean.isEmpty() || clean in _folders.value) return@withLock
        _folders.value = (_folders.value + clean).sortedBy { it.lowercase() }
        withContext(Dispatchers.IO) { persistFolders() }
    }

    /** Ordner umbenennen (newName) oder löschen (newName = null); Dokumente wandern mit bzw. aus dem Ordner. */
    suspend fun renameFolder(name: String, newName: String?) {
        val target = newName?.trim()?.ifEmpty { null }
        mutex.withLock {
            _folders.value = (_folders.value - name + listOfNotNull(target)).distinct().sortedBy { it.lowercase() }
            withContext(Dispatchers.IO) { persistFolders() }
        }
        mutate { list -> list.map { if (it.folder == name) it.copy(folder = target) else it } }
    }

    private fun persistFolders() = foldersFile.writeText(JSONArray(_folders.value).toString())

    private fun loadFolders(): List<String> = runCatching {
        val arr = JSONArray(foldersFile.readText())
        (0 until arr.length()).map { arr.getString(it) }
    }.getOrDefault(emptyList())

    fun get(id: String): ScanDocument? = _documents.value.find { it.id == id }

    fun observe(id: String): Flow<ScanDocument?> =
        documents.map { list -> list.find { it.id == id } }.distinctUntilChanged()

    fun docDir(docId: String) = File(root, docId).apply { mkdirs() }
    fun originalFile(docId: String, pageId: String) = File(docDir(docId), "${pageId}_orig.jpg")
    fun processedFile(docId: String, pageId: String) = File(docDir(docId), "${pageId}_proc.jpg")
    fun overlayFile(docId: String, pageId: String) = File(docDir(docId), "${pageId}_overlay.png")
    fun finalFile(docId: String, pageId: String) = File(docDir(docId), "$pageId.jpg")
    fun ocrFile(docId: String, pageId: String) = File(docDir(docId), "${pageId}_ocr.json")
    /** Unverändertes Ausgangsbild vor dem ersten nachträglichen Zuschnitt. */
    fun sourceFile(docId: String, pageId: String) = File(docDir(docId), "${pageId}_src.jpg")

    /** Entwurf des mit KI neu erstellten Dokuments. */
    fun rebuildFile(docId: String) = File(docDir(docId), "rebuild.json")

    fun pageFiles(docId: String, pageId: String) = listOf(
        originalFile(docId, pageId), processedFile(docId, pageId), overlayFile(docId, pageId),
        finalFile(docId, pageId), ocrFile(docId, pageId), sourceFile(docId, pageId),
    )

    suspend fun add(doc: ScanDocument) = mutate { it + doc }

    suspend fun updateDoc(id: String, transform: (ScanDocument) -> ScanDocument) = mutate { list ->
        list.map { if (it.id == id) transform(it).copy(updatedAt = System.currentTimeMillis()) else it }
    }

    suspend fun updatePage(docId: String, pageId: String, transform: (Page) -> Page) = updateDoc(docId) { doc ->
        doc.copy(pages = doc.pages.map { if (it.id == pageId) transform(it) else it })
    }

    suspend fun mutateDocs(ids: Set<String>, transform: (ScanDocument) -> ScanDocument) = mutate { list ->
        list.map { if (it.id in ids) transform(it) else it }
    }

    suspend fun remove(ids: Set<String>) {
        mutate { list -> list.filterNot { it.id in ids } }
        withContext(Dispatchers.IO) { ids.forEach { File(root, it).deleteRecursively() } }
    }

    private suspend fun mutate(transform: (List<ScanDocument>) -> List<ScanDocument>) = mutex.withLock {
        val next = transform(_documents.value)
        _documents.value = next
        withContext(Dispatchers.IO) { persist(next) }
    }

    private fun persist(list: List<ScanDocument>) {
        val json = JSONArray().apply { list.forEach { put(it.toJson()) } }.toString()
        val tmp = File(indexFile.parentFile, "index.json.tmp")
        tmp.writeText(json)
        if (!tmp.renameTo(indexFile)) {
            indexFile.writeText(json)
            tmp.delete()
        }
    }

    private fun load(): List<ScanDocument> {
        if (!indexFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(indexFile.readText())
            (0 until arr.length()).map { ScanDocument.fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }
}
