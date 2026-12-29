package com.orchbee.mobile.ui

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.graphics.Color
import com.orchbee.mobile.protocol.SearchMatchV1
import org.junit.Assert.*
import org.junit.Test

class PreviewTest {
    @Test fun diffHeadersAndContentHaveDistinctStyles() {
        val lines = listOf("--- a/file", "+++ b/file", "@@ -1 +1 @@", "--- old", "+++ new", " unchanged",
            "diff --git a/next b/next", "+++ b/next")
        assertEquals(listOf(DiffLine.PLAIN, DiffLine.PLAIN, DiffLine.HUNK, DiffLine.DELETE, DiffLine.ADD,
            DiffLine.PLAIN, DiffLine.PLAIN, DiffLine.PLAIN), diffLines(lines))
    }

    @Test fun searchMatchesUseOneBasedColumnsAndClippedContext() {
        val style = SpanStyle(color = Color.Red)
        val match = matchPreview(SearchMatchV1(3, 502, 505, "a".repeat(120) + "hit rest"), style)
        val span = match.spanStyles.single()
        assertEquals("hit", match.text.substring(span.start, span.end))
        assertEquals(0, matchPreview(SearchMatchV1(1, 1, 4, "hit"), style).spanStyles.single().start)
        assertEquals("a", matchPreview(SearchMatchV1(1, 3, Int.MAX_VALUE, "a"), style).text)
    }
}
