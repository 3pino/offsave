package dev.offsave.enforcer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeenEventsTest {
  @Test fun secondCopyIsNotNew() {
    val seen = SeenEvents(null)
    assertTrue(seen.add("a"))
    assertFalse(seen.add("a"))
    assertTrue(seen.add("b"))
  }

  @Test fun survivesSaving() {
    val seen = SeenEvents(null)
    seen.add("a")
    seen.add("b")
    val again = SeenEvents(seen.save())
    assertFalse(again.add("a"))
    assertFalse(again.add("b"))
  }

  @Test fun keepsOnlyTheNewest() {
    val seen = SeenEvents(null, limit = 2)
    seen.add("a")
    seen.add("b")
    seen.add("c")
    assertEquals("c\nb", seen.save())
    assertTrue(SeenEvents(seen.save(), limit = 2).add("a"))
  }
}
