package com.eggman.backstage.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageScriptsTest {
    @Test fun valuesStayStringsInsideAScript() {
        val hostile = "a']\");alert(1);//\\\n\u2028</script>"
        val script = PageScripts.fill("#x$hostile", "s", hostile)
        assertTrue("the quote is escaped", script.contains("]\\\");alert"))
        assertFalse(script.contains('\u2028'))
        assertEquals("\"\\u2028\\n\\\"\"", PageScripts.quote("\u2028\n\""))
    }

    @Test fun numbersAndSelectorsAreToldApart() {
        assertTrue(PageScripts.click("12", "s").contains("find(12)"))
        assertTrue(PageScripts.click("[12]", "s").contains("find(12)"))
        assertTrue(PageScripts.click("[name=q]", "s").contains("find(\"[name=q]\")"))
        assertTrue(PageScripts.click("#a12", "s").contains("find(\"#a12\")"))
    }

    @Test fun snapshotsAreReadAsData() {
        val shot = PageScripts.parseSnapshot("""{"t":"Hello","n":9,"m":3,"i":[{"n":1,"k":"link","l":"In\u202Ebox\n now","t":"","h":"https://a.example/x"},
            {"n":2,"k":"button","l":"Go","t":"submit","s":true,"f":true,"m":"post","a":"https://a.example/send","p":true}]}""")!!
        assertEquals("Hello", shot.text)
        assertEquals(9, shot.total)
        assertEquals(3, shot.moreItems)
        assertEquals("Inbox now", shot.items[0].label)
        assertTrue(shot.items[1].submits && shot.items[1].formHasPassword)
        assertEquals("post", shot.items[1].method)
        for (bad in listOf(null, "null", "", "12", "\"x\"", "{")) assertNull(PageScripts.parseSnapshot(bad))
        assertNull(PageScripts.parseItem("{}"))
    }

    @Test fun scriptOutcomes() {
        assertTrue(PageScripts.parseState("""{"d":-1}""").gone)
        assertTrue(PageScripts.parseState(null).gone)
        assertFalse(PageScripts.parseState("""{"d":0,"r":"","n":0}""").done)
        val done = PageScripts.parseState("""{"d":1,"r":"[1,2]","n":40000}""")
        assertTrue(done.done && !done.failed)
        assertEquals("[1,2]" to 40000, done.text to done.total)
        assertTrue(PageScripts.parseState("""{"d":2,"r":"TypeError","n":9}""").failed)
    }

    @Test fun hiddenCharactersAreShown() {
        assertEquals("pay\\u202e1\n2\\u0007", PageScripts.visible("pay\u202e1\n2\u0007"))
    }

    @Test fun listLinesAreShortAndHideSecrets() {
        val items = listOf(
            PageItem(1, "link", "Home", href = "https://a.example/home?x=1"), PageItem(2, "link", "Other", href = "https://b.example/"),
            PageItem(3, "field", "Password", type = "password", value = "•"), PageItem(4, "field", "Card number", type = "tel", value = "4111 1111"),
            PageItem(5, "field", "Mail", type = "email", value = "me@a.example"), PageItem(6, "checkbox", "Agree", type = "checkbox", checked = true),
            PageItem(7, "button", "Send", type = "submit", submits = true),
        )
        assertEquals("""
            [1] link “Home” /home?x=1
            [2] link “Other” https://b.example/
            [3] password “Password” (filled)
            [4] tel “Card number” (filled)
            [5] email “Mail” = “me@a.example”
            [6] checkbox “Agree” (on)
            [7] button “Send” (sends the form)
        """.trimIndent(), BrowserSession.itemLines(PageSnapshot("", 0, items, 0), "https://a.example/start"))
        val many = (1..150).map { PageItem(it, "link", "x".repeat(80), href = "https://b.example/" + "y".repeat(200)) }
        val lines = BrowserSession.itemLines(PageSnapshot("", 0, many, 10), "https://a.example/")
        assertTrue(lines.length < 9_200)
        assertTrue(lines.lines().last().matches(Regex("\\(… \\d+ more: use a CSS selector for them\\)")))
        assertEquals(160, lines.lines().size - 1 + Regex("\\d+").find(lines.lines().last())!!.value.toInt())
    }

    @Test fun secretFieldsAreRecognised() {
        fun field(label: String = "", type: String = "text", name: String = "", id: String = "", hint: String = "", ac: String = "") =
            BrowserSession.secret(PageItem(1, "field", label, type, name = name, id = id, hint = hint, autocomplete = ac))
        for (secret in listOf(field(type = "password"), field(ac = "cc-number"), field(ac = "section-a one-time-code"), field(ac = "new-password"), field(name = "cardNumber"),
            field(id = "card-number"), field(label = "CVV"), field(hint = "Security code"), field(label = "Kartennummer"), field(label = "IBAN"), field(name = "otp"))) assertTrue(secret)
        for (plain in listOf(field("Search"), field("Postcard text"), field("E-mail", "email"), field(name = "zip"), field("Discard changes"))) assertFalse(plain)
    }
}
