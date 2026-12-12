package com.example

import com.example.model.ReadingThemeMode
import com.example.ui.theme.toPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingThemePaletteTest {
  @Test
  fun exposesSixDistinctReadablePalettes() {
    val palettes = ReadingThemeMode.entries.map { it.toPalette() }

    assertEquals(6, palettes.size)
    assertEquals(6, palettes.map { it.backgroundHex }.toSet().size)
    palettes.forEach { palette ->
      assertNotEquals(palette.background, palette.text)
      assertTrue(palette.secondaryText != palette.background)
    }
  }

  @Test
  fun preservesStableLegacyThemeIdentifiers() {
    assertEquals(ReadingThemeMode.DARK, ReadingThemeMode.valueOf("DARK"))
    assertEquals(ReadingThemeMode.NIGHT_BW, ReadingThemeMode.valueOf("NIGHT_BW"))
  }
}
