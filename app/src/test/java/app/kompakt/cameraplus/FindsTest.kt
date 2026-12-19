package app.kompakt.cameraplus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FindsTest {
    private fun of(kind: Find.Kind, text: String) = Finds.all(text).filter { it.kind == kind }.map { it.text }

    @Test fun phones() {
        assertEquals(listOf("(303) 555-0142"), of(Find.Kind.Phone, "Call us at (303) 555-0142 today"))
        assertEquals(listOf("303.555.0142"), of(Find.Kind.Phone, "Cell: 303.555.0142"))
        assertEquals(listOf("+1 303 555 0142"), of(Find.Kind.Phone, "Mobile +1 303 555 0142"))
        // A date and a short number aren't phone numbers.
        assertTrue(of(Find.Kind.Phone, "Open 10/30/2026, room 4521").isEmpty())
    }

    @Test fun addresses() {
        assertEquals(listOf("1600 Pennsylvania Ave NW, Washington, DC 20500").map { it.substringBefore(" NW") },
            of(Find.Kind.Address, "Visit 1600 Pennsylvania Ave NW, Washington, DC 20500").map { it.substringBefore(" NW") })
        assertEquals(listOf("221 Broadway, Denver, CO 37201"), of(Find.Kind.Address, "Store\n221 Broadway\nDenver, CO 37201"))
        assertEquals(listOf("500 W Main St, Suite 200, Franklin, CO 37064"),
            of(Find.Kind.Address, "500 W Main St, Suite 200, Franklin, CO 37064"))
    }

    @Test fun linksAndEmails() {
        assertEquals(listOf("hello@mudita.com"), of(Find.Kind.Email, "Write to hello@mudita.com."))
        assertTrue(of(Find.Kind.Link, "Write to hello@mudita.com.").isEmpty())
        assertEquals(listOf("mudita.com/kompakt"), of(Find.Kind.Link, "See mudita.com/kompakt for more"))
        assertEquals(listOf("https://example.org/a?b=1"), of(Find.Kind.Link, "Go to https://example.org/a?b=1."))
    }
}
