package ai.openclaw.companion.server

import ai.openclaw.companion.server.EditKeys.Key
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EditKeysTest {
    @Test
    fun namesAndAliasesResolve() {
        assertEquals(Key.BACKSPACE, EditKeys.resolve("backspace"))
        assertEquals(Key.BACKSPACE, EditKeys.resolve("DEL"))
        assertEquals(Key.DELETE, EditKeys.resolve("forward-delete"))
        assertEquals(Key.SELECT_ALL, EditKeys.resolve("Ctrl+A"))
        assertEquals(Key.SELECT_ALL, EditKeys.resolve("select all"))
        assertEquals(Key.LEFT, EditKeys.resolve("arrow_left"))
        assertEquals(Key.MOVE_END, EditKeys.resolve("end"))
    }

    @Test
    fun navigationKeysAreNotEditingKeys() {
        assertNull(EditKeys.resolve("home"))
        assertNull(EditKeys.resolve("back"))
        assertNull(EditKeys.resolve("enter"))
    }
}
