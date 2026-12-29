package io.openharness.mobile.util

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import io.openharness.mobile.data.FolderListing
import io.openharness.mobile.data.WorkspaceEntry
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Reads at most [maxBytes] bytes; fails as soon as a stream grows past the limit. */
fun readAtMost(input: InputStream, maxBytes: Long): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    var total = 0L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        if (total > maxBytes) throw Workspace.PolicyError("Fichier trop volumineux (max ${maxBytes / 1024} Ko).")
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

/**
 * Read-only file access for team missions, confined to the folders explicitly
 * assigned to a team. On Android those folders are Storage Access Framework
 * tree URIs, so the platform itself enforces the boundary — the app can only
 * ever see inside the grants the user handed over.
 */
object Workspace {

    const val MAX_LIST_ENTRIES = 200
    const val MAX_FILE_BYTES = 64L * 1024

    class PolicyError(message: String) : Exception(message)

    private fun fail(message: String): Nothing = throw PolicyError(message)

    fun isPolicy(e: Throwable): Boolean = e is PolicyError

    fun list(context: Context, folders: List<String>): List<FolderListing> = folders.map { raw ->
        val tree = DocumentFile.fromTreeUri(context, Uri.parse(raw))
            ?: fail("Dossier illisible : ${display(raw)}")
        if (!tree.canRead()) fail("Accès refusé au dossier : ${display(raw)}")
        val entries = tree.listFiles()
            .sortedBy { it.name?.lowercase() ?: "" }
            .take(MAX_LIST_ENTRIES)
            .map { WorkspaceEntry(it.name ?: "(sans nom)", it.isDirectory, it.length()) }
        FolderListing(display(raw), entries)
    }

    fun read(context: Context, folders: List<String>, relative: String): String {
        val clean = relative.trim().trimStart('/', '\\')
        if (clean.isEmpty() || clean.contains("..")) fail("Chemin de fichier invalide.")
        for (raw in folders) {
            val tree = DocumentFile.fromTreeUri(context, Uri.parse(raw)) ?: continue
            val target = locate(tree, clean) ?: continue
            if (target.isDirectory) fail("La cible est un dossier, pas un fichier.")
            if (target.length() > MAX_FILE_BYTES) {
                fail("Fichier trop volumineux (${target.length() / 1024} Ko, max 64 Ko).")
            }
            val bytes = context.contentResolver.openInputStream(target.uri)?.use { readAtMost(it, MAX_FILE_BYTES) }
                ?: fail("Fichier illisible.")
            if (looksBinary(bytes)) fail("Fichier binaire non lisible en tant que texte.")
            return String(bytes, Charsets.UTF_8)
        }
        fail("Fichier introuvable dans les dossiers assignés.")
    }

    private fun locate(root: DocumentFile, path: String): DocumentFile? {
        var current: DocumentFile = root
        for (segment in path.split('/', '\\').filter { it.isNotEmpty() }) {
            val next = current.findFile(segment) ?: return null
            current = next
        }
        return current
    }

    private fun looksBinary(bytes: ByteArray): Boolean {
        val limit = minOf(bytes.size, 8000)
        for (i in 0 until limit) if (bytes[i] == 0.toByte()) return true
        return false
    }

    /** Human-readable trailing path of a tree URI, for display only. */
    fun display(raw: String): String {
        val decoded = Uri.decode(raw)
        val marker = ":"
        val tail = decoded.substringAfterLast(marker, decoded)
        return tail.trimEnd('/').substringAfterLast('/').ifEmpty { decoded }
    }

    /** Blank out fenced code blocks so code is never read as action markers. */
    fun maskFencedCode(content: String): String {
        var fenced = false
        return content.split("\n").joinToString("\n") { line ->
            if (Regex("^\\s*```").containsMatchIn(line)) {
                fenced = !fenced
                line
            } else if (fenced) "" else line
        }
    }

    private val fenceLine = Regex("^\\s*```")
    private val blankRuns = Regex("\\n{3,}")
    private val readLine = Regex("^[ \\t]*READ[ \\t]*[:：][ \\t]+(.+?)[ \\t]*$", RegexOption.IGNORE_CASE)

    /** Extract file requests the model expressed as "READ: <relative path>" lines (outside code fences). */
    fun parseReadRequests(content: String, limit: Int = 5): List<String> {
        if (!content.contains("READ", ignoreCase = true)) return emptyList()
        return maskFencedCode(content).split("\n").mapNotNull { line -> readLine.find(line)?.groupValues?.get(1)?.trim() }
            .filter { it.isNotEmpty() }.take(limit)
    }

    /** Remove READ request lines outside fenced code blocks from the visible answer. */
    fun stripReadRequests(content: String): String {
        if (!content.contains("READ", ignoreCase = true)) return content.trim()
        var fenced = false
        val kept = content.split("\n").map { line ->
            if (fenceLine.containsMatchIn(line)) { fenced = !fenced; line }
            else if (fenced) line
            else if (readLine.containsMatchIn(line)) "" else line
        }
        return kept.joinToString("\n").replace(blankRuns, "\n\n").trim()
    }
}
