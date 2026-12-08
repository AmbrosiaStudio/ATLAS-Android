package com.example

import com.example.data.local.DailyReadingStatEntity
import com.example.model.StreakCalculator
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class StreakCalculatorTest {
  private val formatter = SimpleDateFormat("yyyy-MM-dd", Locale.US)

  @Test
  fun `counts consecutive active days including today`() {
    val calendar = Calendar.getInstance().apply {
      set(2026, Calendar.DECEMBER, 8, 12, 0, 0)
      set(Calendar.MILLISECOND, 0)
    }
    val stats = (0..2).associate { offset ->
      val day = calendar.clone() as Calendar
      day.add(Calendar.DAY_OF_YEAR, -offset)
      val key = formatter.format(day.time)
      key to DailyReadingStatEntity(dateKey = key, readingSeconds = 120)
    }

    assertEquals(3, StreakCalculator.computeActiveStreak(stats, calendar.timeInMillis))
  }

  @Test
  fun `keeps yesterday streak when today has no activity yet`() {
    val calendar = Calendar.getInstance().apply {
      set(2026, Calendar.DECEMBER, 8, 12, 0, 0)
      set(Calendar.MILLISECOND, 0)
    }
    val yesterday = (calendar.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
    val dayBefore = (calendar.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -2) }
    val stats = listOf(yesterday, dayBefore).associate { day ->
      val key = formatter.format(day.time)
      key to DailyReadingStatEntity(dateKey = key, pagesRead = 1)
    }

    assertEquals(2, StreakCalculator.computeActiveStreak(stats, calendar.timeInMillis))
  }

  @Test
  fun `breaks streak at the first inactive day`() {
    val calendar = Calendar.getInstance().apply {
      set(2026, Calendar.DECEMBER, 8, 12, 0, 0)
      set(Calendar.MILLISECOND, 0)
    }
    val stats = (0..2).filter { it != 1 }.associate { offset ->
      val day = calendar.clone() as Calendar
      day.add(Calendar.DAY_OF_YEAR, -offset)
      val key = formatter.format(day.time)
      key to DailyReadingStatEntity(dateKey = key, readingSeconds = 90)
    }

    assertEquals(1, StreakCalculator.computeActiveStreak(stats, calendar.timeInMillis))
  }
}
