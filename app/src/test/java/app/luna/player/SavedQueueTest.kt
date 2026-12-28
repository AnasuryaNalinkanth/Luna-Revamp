package app.luna.player

import org.junit.Assert.assertEquals
import org.junit.Test

class SavedQueueTest {
    @Test
    fun queueSurvivesSavingAndNewerFields() {
        val queue = SavedQueue(listOf(Song("a", "Title \"quoted\"", "Björk")), 0, 1234, 2, listOf(null))
        val saved = lunaJson.encodeToString(queue)
        assertEquals(queue, lunaJson.decodeFromString<SavedQueue>(saved))
        assertEquals(queue, lunaJson.decodeFromString<SavedQueue>(saved.replaceFirst("{", "{\"addedLater\":1,")))
    }
}
