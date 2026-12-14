package com.example.data.exchange

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Platform-neutral implementation of the ATLAS .atlaspack v1 archive contract.
 *
 * This class deliberately handles only the archive format. Database mapping and
 * filesystem installation are performed by the repository layer after validation.
 */
object AtlasPackageCodec {
  const val FORMAT = "atlas-library-package"
  const val VERSION = 1
  const val MANIFEST = "manifest.properties"
  const val MAX_ENTRIES = 10_000
  const val MAX_TOTAL_BYTES = 1_073_741_824L
  const val MAX_SINGLE_FILE_BYTES = 268_435_456L

  val tableColumns = linkedMapOf(
    "books.tsv" to 7,
    "notes.tsv" to 5,
    "progress.tsv" to 4,
    "bookmarks.tsv" to 5,
    "highlights.tsv" to 6,
    "collections.tsv" to 3,
    "collection-books.tsv" to 3,
  )

  data class PackageData(
    val tables: Map<String, List<List<String>>>,
    /** Safe archive-relative path -> bytes. Keys always begin with library/. */
    val libraryFiles: Map<String, ByteArray>,
  )

  fun encodeField(value: String): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(StandardCharsets.UTF_8))

  fun decodeField(value: String): String =
    try {
      String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8)
    } catch (error: IllegalArgumentException) {
      throw IllegalArgumentException("The package contains invalid Base64 data.", error)
    }

  fun encodeRows(rows: List<List<String>>, expectedColumns: Int): ByteArray {
    require(rows.all { it.size == expectedColumns }) { "A package row has an invalid number of fields." }
    val text = rows.joinToString("\n") { row -> row.joinToString("\t") { encodeField(it) } }
    return text.toByteArray(StandardCharsets.UTF_8)
  }

  fun decodeRows(bytes: ByteArray, expectedColumns: Int): List<List<String>> {
    val text = String(bytes, StandardCharsets.UTF_8)
    if (text.isEmpty()) return emptyList()
    return text.lineSequence().filter { it.isNotEmpty() }.map { line ->
      val fields = line.split('\t')
      require(fields.size == expectedColumns) { "A package data row is malformed." }
      fields.map(::decodeField)
    }.toList()
  }

  fun write(destination: Path, data: PackageData) {
    require(destination.fileName.toString().endsWith(".atlaspack", ignoreCase = true)) {
      "ATLAS packages must use the .atlaspack extension."
    }
    require(data.tables.keys == tableColumns.keys) { "All seven package tables must be supplied." }
    data.tables.forEach { (name, rows) -> require(rows.all { it.size == tableColumns.getValue(name) }) }
    data.libraryFiles.keys.forEach { path ->
      require(safeArchivePath(path).startsWith("library/")) { "Library files must be inside library/." }
    }
    Files.createDirectories(destination.toAbsolutePath().parent)
    ZipOutputStream(BufferedOutputStream(Files.newOutputStream(destination))).use { zip ->
      put(zip, MANIFEST, "format=$FORMAT\nversion=$VERSION\nencoding=base64url-tsv\n".toByteArray(StandardCharsets.UTF_8))
      tableColumns.forEach { (name, columns) ->
        put(zip, "data/$name", encodeRows(data.tables[name].orEmpty(), columns))
      }
      data.libraryFiles.toSortedMap().forEach { (name, bytes) -> put(zip, name, bytes) }
    }
  }

  /** Fully reads and validates the archive before returning any data to the caller. */
  fun read(source: Path): PackageData {
    require(Files.isRegularFile(source)) { "The ATLAS package file does not exist." }
    val tables = linkedMapOf<String, List<List<String>>>()
    val files = linkedMapOf<String, ByteArray>()
    ZipFile(source.toFile()).use { zip ->
      val entries = linkedMapOf<String, ZipEntry>()
      val enumeration = zip.entries()
      var count = 0
      var totalBytes = 0L
      while (enumeration.hasMoreElements()) {
        val entry = enumeration.nextElement()
        count++
        require(count <= MAX_ENTRIES) { "The package contains too many entries." }
        val name = entry.name
        require(name !in entries) { "The package contains duplicate paths." }
        if (entry.isDirectory) {
          require(name.endsWith("/")) { "A directory entry is malformed." }
          val directory = name.removeSuffix("/")
          require(directory == "data" || directory == "library" || directory.startsWith("library/")) {
            "The package contains an unexpected directory."
          }
        } else {
          require(name == MANIFEST || name in tableColumns.keys.map { "data/$it" } || name.startsWith("library/")) {
            "The package contains an unexpected file path."
          }
          if (name.startsWith("library/")) safeArchivePath(name)
          require(entry.size >= 0L && entry.size <= MAX_SINGLE_FILE_BYTES) { "A package file exceeds the allowed size." }
          totalBytes += entry.size
          require(totalBytes <= MAX_TOTAL_BYTES) { "The package is too large to import safely." }
        }
        entries[name] = entry
      }

      val manifestEntry = entries[MANIFEST] ?: error("The package manifest is missing.")
      val manifestBytes = zip.getInputStream(manifestEntry).use { it.readBounded(16 * 1024) }
      val manifest = String(manifestBytes, StandardCharsets.UTF_8)
        .lineSequence().filter { it.isNotBlank() && !it.trimStart().startsWith("#") }
        .mapNotNull { line ->
          val index = line.indexOf('=')
          if (index <= 0) null else line.substring(0, index).trim() to line.substring(index + 1).trim()
        }.toMap()
      require(manifest["format"] == FORMAT && manifest["version"] == VERSION.toString() &&
        manifest["encoding"] == "base64url-tsv") { "This ATLAS package version is not supported." }
      tableColumns.forEach { (name, columns) ->
        val entry = entries["data/$name"] ?: error("Package data is incomplete: $name")
        val bytes = zip.getInputStream(entry).use { it.readBounded(MAX_SINGLE_FILE_BYTES) }
        tables[name] = decodeRows(bytes, columns)
      }
      entries.filter { (name, entry) -> name.startsWith("library/") && !entry.isDirectory }.forEach { (name, entry) ->
        val safeName = safeArchivePath(name)
        files[safeName] = zip.getInputStream(entry).use { it.readBounded(MAX_SINGLE_FILE_BYTES) }
      }
    }
    validateReferences(tables, files)
    return PackageData(tables, files)
  }

  fun safeArchivePath(value: String): String {
    val normalized = value.replace('\\\\', '/')
    require(!normalized.startsWith("/") && !Regex("^[A-Za-z]:").containsMatchIn(normalized)) {
      "The package contains an absolute path."
    }
    val segments = normalized.split('/')
    require(segments.isNotEmpty() && segments.none { it.isBlank() || it == "." || it == ".." }) {
      "The package contains an unsafe relative path."
    }
    return segments.joinToString("/")
  }

  private fun validateReferences(tables: Map<String, List<List<String>>>, files: Map<String, ByteArray>) {
    val bookIds = tables.getValue("books.tsv").map { it[0] }.toSet()
    val collectionIds = tables.getValue("collections.tsv").map { it[0] }.toSet()
    tables.getValue("books.tsv").forEach { row ->
      val path = safeArchivePath(row[4])
      require(path.startsWith("library/") && path in files) { "A book file is missing from the package: $path" }
      val addedAt = row[5].toLongOrNull()
      require(addedAt != null && addedAt >= 0) { "A book timestamp is invalid." }
      if (row[6].isNotEmpty()) require(row[6].toLongOrNull()?.let { it >= 0 } == true)
    }
    tables.getValue("progress.tsv").forEach { row ->
      require(row[0] in bookIds) { "A progress record references an unknown book." }
      require(row[2].toDoubleOrNull()?.let { it in 0.0..1.0 } == true) { "A progress value is invalid." }
      require(row[3].toLongOrNull()?.let { it >= 0 } == true)
    }
    tables.getValue("bookmarks.tsv").forEach { row -> require(row[1] in bookIds) }
    tables.getValue("highlights.tsv").forEach { row -> require(row[1] in bookIds) }
    tables.getValue("collection-books.tsv").forEach { row ->
      require(row[0] in collectionIds && row[1] in bookIds)
    }
    listOf("notes.tsv", "collections.tsv", "bookmarks.tsv", "highlights.tsv").forEach { name ->
      tables.getValue(name).forEach { row ->
        val timestampFields = when (name) {
          "notes.tsv" -> listOf(3, 4)
          "collections.tsv" -> listOf(2)
          "bookmarks.tsv" -> listOf(4)
          else -> listOf(5)
        }
        timestampFields.forEach { index -> require(row[index].toLongOrNull()?.let { it >= 0 } == true) }
      }
    }
  }

  private fun put(zip: ZipOutputStream, name: String, bytes: ByteArray) {
    zip.putNextEntry(ZipEntry(name))
    zip.write(bytes)
    zip.closeEntry()
  }

  private fun java.io.InputStream.readBounded(limit: Long): ByteArray {
    val output = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var total = 0L
    while (true) {
      val read = read(buffer)
      if (read < 0) break
      total += read
      require(total <= limit) { "A package entry exceeds the allowed size." }
      output.write(buffer, 0, read)
    }
    return output.toByteArray()
  }
}
