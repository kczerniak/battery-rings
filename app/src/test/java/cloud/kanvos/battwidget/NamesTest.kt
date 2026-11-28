package cloud.kanvos.battwidget

import org.junit.Assert.assertEquals
import org.junit.Test

class NamesTest {
    @Test fun galaxyDefaultNames() {
        assertEquals("Galaxy Buds2", Names.buds("Galaxy Buds2 (A1B2)", true))
        assertEquals("Galaxy Buds2", Names.buds("Galaxy Buds 2", true))
        assertEquals("Galaxy Buds2 Pro", Names.buds("Galaxy Buds2 Pro (7C3D)", true))
        assertEquals("Galaxy Buds3 Pro", Names.buds("Galaxy Buds3 Pro", true))
        assertEquals("Galaxy Buds+", Names.buds("Galaxy Buds+ (1234)", true))
        assertEquals("Galaxy Buds Live", Names.buds("Galaxy Buds Live (ABCD)", true))
        assertEquals("Galaxy Buds FE", Names.buds("Galaxy Buds FE (ABCD)", true))
    }

    @Test fun renamedBySamsungUi() {
        assertEquals("Galaxy Buds FE", Names.buds("Urządzenie Buds FE użytkownika Jan", true))
        assertEquals("Galaxy Buds2 Pro", Names.buds("Jan's Buds2 Pro", true))
    }

    @Test fun customNameWithoutModelFallsBackToGeneric() {
        assertEquals("Galaxy Buds", Names.buds("Moje słuchawki", true))
    }

    @Test fun otherBrandsKeepTheirName() {
        assertEquals("Pixel Buds Pro", Names.buds("Pixel Buds Pro", false))
        assertEquals("Słuchawki", Names.buds(null, false))
    }
}
