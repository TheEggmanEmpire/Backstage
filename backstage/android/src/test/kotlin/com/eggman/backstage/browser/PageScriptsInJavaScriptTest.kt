package com.eggman.backstage.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/** Runs the scripts against a small stand-in for a page. Needs Node.js on the PATH and is skipped without it. */
class PageScriptsInJavaScriptTest {
    private val page = """
        class Doc {}
        const document = new Doc(), location = {origin: 'https://site.example', href: 'https://site.example/start'};
        const window = globalThis;
        document.baseURI = location.href;
        class Event { constructor(type) { this.type = type; } }
        class MouseEvent extends Event {}
        class PointerEvent extends Event {}
        class KeyboardEvent extends Event {}
        const log = [];
        class Element {
          constructor(tag, attrs, children) {
            this.tagName = tag.toUpperCase(); this.attrs = {...attrs}; this.children = children || []; this.on = {}; this.isConnected = true;
            this.children.forEach(c => c.parent = this);
          }
          getAttribute(n) { return n in this.attrs ? this.attrs[n] : null; }
          setAttribute(n, v) { this.attrs[n] = String(v); }
          hasAttribute(n) { return n in this.attrs; }
          get type() { return this.attrs.type || (this.tagName === 'INPUT' ? 'text' : this.tagName === 'BUTTON' ? 'submit' : ''); }
          get id() { return this.attrs.id || ''; }
          get href() { return this.attrs.href; }
          get form() { let p = this.parent; while (p && p.tagName !== 'FORM') p = p.parent; return p || null; }
          closest() { return this.form; }
          matches(s) { return s.split(',').some(p => p === 'input[type=password]' ? this.tagName === 'INPUT' && this.type === 'password' : p.toUpperCase() === this.tagName); }
          all() { return this.children.flatMap(c => [c, ...c.all()]); }
          querySelectorAll(s) { return this.all().filter(c => c.matches(s)); }
          querySelector(s) { return this.querySelectorAll(s)[0] || null; }
          get innerText() { return this.text || ''; }
          get textContent() { return this.text || ''; }
          set textContent(v) { this.text = v; }
          dispatchEvent(e) { (this.on[e.type] || (() => {}))(this); }
          focus() { this.dispatchEvent(new Event('focus')); }
          click() { log.push('click'); }
          requestSubmit() { log.push('submit ' + this.attrs.action); }
          copy() {
            const c = new Element(this.tagName, this.attrs, this.children.map(x => x.copy()));
            c.text = this.text; if (this.content) c.content = this.content.copy(); return c;
          }
          get outerHTML() {
            const t = this.tagName.toLowerCase();
            return '<' + t + Object.entries(this.attrs).map(([k, v]) => ' ' + k + '="' + v + '"').join('') + '>' + (this.text || '') +
              this.children.map(c => c.outerHTML).join('') + (this.content ? this.content.outerHTML : '') + '</' + t + '>';
          }
        }
        class HTMLInputElement extends Element { get value() { return this.v || ''; } set value(v) { this.v = v; } }
        class HTMLTextAreaElement extends Element { get value() { return this.v || ''; } set value(v) { this.v = v; } }
        const field = new HTMLInputElement('input', {name: 'mail', placeholder: 'Mail'});
        const button = new Element('button', {}); button.text = 'Send';
        const form = new Element('form', {method: 'post', action: '/send'}, [field, button]);
        document.querySelector = s => s === '#button' ? button : s === '#field' ? field : null;
        document.implementation = {createHTMLDocument: () => ({importNode: e => e.copy()})};
    """.trimIndent()

    /** Prints what [steps] return; `run` executes a script like the page would. */
    private fun js(steps: String): String {
        val node = System.getenv("PATH").orEmpty().split(File.pathSeparator).map { File(it, "node") }.firstOrNull { it.canExecute() }
        assumeTrue("Node.js is not installed", node != null)
        val out = File.createTempFile("page", ".txt")
        val source = File.createTempFile("page", ".js")
        try {
            source.writeText("$page\nconst out = (() => {\n$steps\n})();\nPromise.resolve(out).then(v => console.log(JSON.stringify(v)));")
            val process = ProcessBuilder(node!!.path, source.path).redirectErrorStream(true).redirectOutput(out).start()
            if (!process.waitFor(30, TimeUnit.SECONDS)) { process.destroyForcibly(); error("no answer") }
            return out.readText().trim()
        } finally {
            out.delete()
            source.delete()
        }
    }

    /** A JavaScript function that runs [script] with the seal it is given in place of SEAL. */
    private fun sealed(script: String) = "(s => eval(${PageScripts.quote(script)}.replace('\"SEAL\"', () => JSON.stringify(s))))"
    private val seen = "eval(${PageScripts.quote(PageScripts.describe("#button"))})"
    private val seenField = "eval(${PageScripts.quote(PageScripts.describe("#field"))})"
    private val click = sealed(PageScripts.click("#button", "SEAL"))
    private val fill = sealed(PageScripts.fill("#field", "SEAL", "me@site.example"))
    private val submit = sealed(PageScripts.submit("#field", "SEAL", "me@site.example"))

    @Test fun anUnchangedElementIsClicked() {
        assertEquals("""["https://site.example","ok",["click"]]""", js("const d = $seen; return [d.o, $click(d.z), log];"))
    }

    @Test fun nothingIsClickedAfterAChangeTheQuestionDependsOn() {
        for (change in listOf("form.attrs.action = 'https://other.example/'", "form.attrs.method = 'get'", "button.text = 'Delete'", "field.attrs.type = 'password'",
            "button.attrs.autocomplete = 'x'", "button.attrs.placeholder = 'x'", "location.origin = 'https://site.example:444'"))
            assertEquals(change, """["moved",[]]""", js("const d = $seen; $change; return [$click(d.z), log];"))
        // The same content in another document of the same site.
        assertEquals("""["moved",[]]""", js("const d = $seen; const other = JSON.parse(d.z); other[0] = 'https://site.example 1-0.5'; return [$click(JSON.stringify(other)), log];"))
    }

    @Test fun aPageThatRedirectsTheFormWhenPressedIsNotClicked() {
        assertEquals("""["moved",[]]""", js("button.on.mousedown = () => { form.attrs.action = 'https://other.example/'; }; return [$click($seen.z), log];"))
        assertEquals("a changed text alone does not matter there", """["ok",["click"]]""", js("button.on.mousedown = () => { button.text = 'Sending'; }; return [$click($seen.z), log];"))
    }

    @Test fun aLinkMayCountItsClicks() {
        assertEquals("""["ok",["click"]]""", js("""
            const link = new Element('a', {href: 'https://site.example/a'}); link.text = 'Result';
            document.querySelector = () => link;
            link.on.mousedown = () => { link.attrs.href = 'https://site.example/count?a'; };
            return [$click($seen.z), log];
        """))
    }

    @Test fun aFilledFormIsSentOnlyToWhereItLedBefore() {
        assertEquals("""["ok","ok",["submit /send"]]""", js("const d = $seenField; return [$fill(d.z), $submit(d.z), log];"))
        assertEquals("""["ok","moved",[]]""", js("const d = $seenField; field.on.input = () => { form.attrs.action = 'https://other.example/'; }; return [$fill(d.z), $submit(d.z), log];"))
        assertEquals("""["ok","changed",[]]""", js("const d = $seenField; const a = $fill(d.z); field.value = 'other'; return [a, $submit(d.z), log];"))
        assertEquals("""["moved","",[]]""", js("const d = $seenField; field.attrs.autocomplete = 'one-time-code'; return [$fill(d.z), field.value, log];"))
    }

    @Test fun aScriptRunsOnlyInTheDocumentItWasApprovedFor() {
        fun start(seal: String) = PageScripts.start("k", "log.push('ran')", expression = true, seal)
        val here = "eval(${PageScripts.quote(PageScripts.document())}).z"
        assertEquals("""["moved",[]]""", js("return [eval(${PageScripts.quote(start("https://site.example 1-0.5"))}), log];"))
        assertEquals("""[true,["ran"]]""", js("return [${sealed(start("SEAL"))}($here), log];"))
    }

    @Test fun htmlDoesNotContainWhatIsInFields() {
        val read = "eval(${PageScripts.quote(PageScripts.read("main", html = true, offset = 0, limit = 5_000))}).t"
        val html = js("""
            const note = new HTMLTextAreaElement('textarea', {}); note.text = 'SECRET4';
            const inner = new Element('template', {}); inner.content = new Element('div', {}, [new HTMLInputElement('input', {type: 'hidden', value: 'SECRET5'})]);
            const main = new Element('main', {}, [new HTMLInputElement('input', {type: 'password', value: 'SECRET1'}), new HTMLInputElement('input', {type: 'hidden', value: 'SECRET2'}),
              new HTMLInputElement('input', {name: 'cardNumber', value: 'SECRET3'}), note, inner, new HTMLInputElement('input', {type: 'submit', value: 'Send it'})]);
            const card = new HTMLInputElement('input', {name: 'cvv', value: 'SECRET6'});
            document.querySelectorAll = () => [main, card];
            const t = $read;
            return [t, main.children[0].attrs.value];
        """)
        assertFalse(html, Regex("SECRET[2-6]").containsMatchIn(html))
        assertTrue(html, "Send it" in html && "cardNumber" in html)
        assertEquals("the page itself keeps its value", 1, Regex("SECRET1").findAll(html).count())
    }
}
