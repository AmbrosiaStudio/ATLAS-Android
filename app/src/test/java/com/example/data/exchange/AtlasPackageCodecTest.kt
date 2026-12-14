package com.example.data.exchange

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AtlasPackageCodecTest {
  @Test
  fun fieldsRoundTripUnicodeAndDelimiters() {
    val value = "سلام\tATLAS\nreader 😀"
    assertEquals(value, AtlasPackageCodec.decodeField(AtlasPackageCodec.encodeField(value)))
  }

  @Test
  fun rowsRoundTripEmptyAndUnicodeValues() {
    val rows = listOf(listOf("book-1", "عنوان فارسی", "", "EPUB", "library/a.epub", "1700000000000", ""))
    val encoded = AtlasPackageCodec.encodeRows(rows, 7)
    assertEquals(rows, AtlasPackageCodec.decodeRows(encoded, 7))
  }

  @Test
  fun packageRoundTripsAllRequiredTablesAndLibraryFiles() {
    val directory = File.createTempDir(prefix = "atlas-package-test")
    try {
      val destination = File(directory, "backup.atlaspack")
      val tables = AtlasPackageCodec.tableColumns.mapValues { emptyList<List<String>>() }.toMutableMap()
      tables["books.tsv"] = listOf(
        listOf("book-1", "Title", "Author", "EPUB", "library/book.epub", "1700000000000", "")
      )
      val original = AtlasPackageCodec.PackageData(tables, mapOf("library/book.epub" to byteArrayOf(1, 2, 3)))
      AtlasPackageCodec.write(destination, original)
      val restored = AtlasPackageCodec.read(destination)
      assertEquals(original.tables, restored.tables)
      assertTrue(restored.libraryFiles.getValue("library/book.epub").contentEquals(byteArrayOf(1, 2, 3)))
    } finally {
      directory.deleteRecursively()
    }
  }

  @Test
  fun unsafePathsAreRejected() {
    val unsafePaths = listOf("../escape", "library/../../escape", "/absolute", "C:\\escape")
    unsafePaths.forEach { path ->
      var rejected = false
      try {
        AtlasPackageCodec.safeArchivePath(path)
      } catch (_: IllegalArgumentException) {
        rejected = true
      }
      assertTrue("Expected unsafe path to be rejected: $path", rejected)
    }
  }

  @Test
  fun malformedRowFieldCountIsRejected() {
    var rejected = false
    try {
      AtlasPackageCodec.decodeRows("a\\tb".toByteArray(), 3)
    } catch (_: IllegalArgumentException) {
      rejected = true
    }
    assertTrue(rejected)
  }
}
