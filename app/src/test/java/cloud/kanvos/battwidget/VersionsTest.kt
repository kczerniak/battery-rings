package cloud.kanvos.battwidget

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionsTest {
    @Test
    fun newer() {
        assertTrue(isNewerVersion("0.5.0", "0.4.0"))
        assertTrue(isNewerVersion("v0.4.1", "0.4.0"))
        assertTrue(isNewerVersion("0.10.0", "0.9.3"))
        assertTrue(isNewerVersion("1.0", "0.99.99"))
        assertTrue(isNewerVersion("0.4.0.1", "0.4.0"))
    }

    @Test
    fun notNewer() {
        assertFalse(isNewerVersion("0.4.0", "0.4.0"))
        assertFalse(isNewerVersion("v0.4.0", "0.4.0"))
        assertFalse(isNewerVersion("0.4.0", "0.4.0.0"))
        assertFalse(isNewerVersion("0.3.9", "0.4.0"))
        assertFalse(isNewerVersion("0.9.3", "0.10.0"))
        assertFalse(isNewerVersion("0.5.0-beta", "0.5.0"))
    }
}
