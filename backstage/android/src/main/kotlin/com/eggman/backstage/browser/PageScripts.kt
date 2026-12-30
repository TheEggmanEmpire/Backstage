package com.eggman.backstage.browser

import org.json.JSONObject
import org.json.JSONTokener

/** One link, button or field of a page, under the number the model uses for it. */
data class PageItem(
    val number: Int,
    /** link, button, select, checkbox, radio, file, field */
    val kind: String,
    val label: String,
    val type: String = "",
    val href: String = "",
    val value: String = "",
    val checked: Boolean = false,
    val name: String = "",
    val id: String = "",
    val hint: String = "",
    val autocomplete: String = "",
    /** A click or Enter sends the form this belongs to. */
    val submits: Boolean = false,
    val inForm: Boolean = false,
    val method: String = "",
    val action: String = "",
    val formHasPassword: Boolean = false,
    /** Scheme, host and port of the document it is in. */
    val origin: String = "",
    /** Made by the page's script from the document and everything a question depends on; an action compares it again. */
    val seal: String = "",
)

/** The document that is open: its [origin], and a [seal] that no other document has. */
data class PageDocument(val origin: String, val seal: String)

data class PageSnapshot(val text: String, val total: Int, val items: List<PageItem>, val moreItems: Int)

data class PagePart(val matches: Int, val total: Int, val text: String)

data class ScriptState(val done: Boolean, val gone: Boolean, val failed: Boolean, val text: String, val total: Int)

/**
 * The JavaScript the browser tools run in a page, and the reading of what comes back. Everything a page returns is
 * untrusted: it is only parsed as data, and every value put into a script is a JSON string literal.
 */
object PageScripts {
    const val MAX_ITEMS = 150
    const val MAX_RESULT = 30_000

    fun quote(value: String): String = JSONObject.quote(value).replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")

    /** Names the open document: its origin and a mark that a newly loaded document does not have. */
    private val DOCUMENT = """
        function doc(){
          var K='__backstageDocument';
          if(!Object.prototype.hasOwnProperty.call(document,K))Object.defineProperty(document,K,{value:Date.now()+'-'+Math.random()});
          return location.origin+' '+document[K];
        }
    """.trimIndent()

    /** Helpers each script brings along; nothing of them stays in the page except the numbered elements and the document's mark. */
    private val HELPERS = DOCUMENT + "\n" + """
        var KEY='__backstageItems';
        function clean(s,n){s=String(s==null?'':s).replace(/\s+/g,' ').trim();return s.length>n?s.slice(0,n)+'…':s;}
        function low(s){return String(s==null?'':s).toLowerCase();}
        function kind(e){
          var t=e.tagName.toLowerCase(),y=low(e.type);
          if(t==='a'&&e.href)return 'link';
          if(t==='select')return 'select';
          if(t==='input'){
            if(y==='submit'||y==='button'||y==='image'||y==='reset')return 'button';
            if(y==='checkbox'||y==='radio'||y==='file')return y;
            return 'field';
          }
          if(t==='textarea'||e.isContentEditable)return 'field';
          return 'button';
        }
        function label(e){
          var a=e.getAttribute('aria-label'),t=e.tagName.toLowerCase(),l='';
          if(a&&a.trim())return clean(a,80);
          if(e.labels&&e.labels.length)l=Array.prototype.map.call(e.labels,function(x){return x.innerText;}).join(' ');
          if(!l.trim()&&t==='input'&&/^(submit|button|reset)${'$'}/.test(low(e.type)))l=e.value||(low(e.type)==='submit'?'Submit':'');
          if(!l.trim()&&t!=='input'&&t!=='select'&&t!=='textarea')l=e.innerText||e.textContent||'';
          if(!l.trim())l=e.getAttribute('placeholder')||e.getAttribute('title')||e.getAttribute('alt')||'';
          if(!l.trim()){var i=e.querySelector&&e.querySelector('img[alt],svg[aria-label]');if(i)l=i.getAttribute('alt')||i.getAttribute('aria-label')||'';}
          if(!l.trim())l=e.getAttribute('name')||e.id||'';
          return clean(l,80);
        }
        function describe(e,n){
          var k=kind(e),y=low(e.type),f=e.form||(e.closest?e.closest('form'):null);
          var s=!!f&&k==='button'&&(y==='submit'||y==='image');
          var m=f?low((s&&e.getAttribute('formmethod'))||f.getAttribute('method')||'get'):'';
          var c='';
          if(f){c=(s&&e.hasAttribute('formaction'))?e.formAction:(f.getAttribute('action')?new URL(f.getAttribute('action'),document.baseURI).href:location.href);}
          return {n:n,k:k,l:label(e),t:y,h:k==='link'?String(e.href):'',
            v:k==='field'||k==='select'?clean(k==='select'?(e.selectedOptions&&e.selectedOptions[0]?e.selectedOptions[0].text:''):(e.isContentEditable?e.innerText:(y==='password'?(e.value?'•':''):e.value)),100):'',
            c:!!e.checked,nm:clean(e.getAttribute('name'),80),id:clean(e.id,80),ph:clean(e.getAttribute('placeholder'),80),
            ac:low(e.getAttribute('autocomplete')),s:s,f:!!f,m:m,a:String(c),p:!!(f&&f.querySelector('input[type=password]'))};
        }
        function seal(e){
          var d=describe(e,0);
          return JSON.stringify([doc(),d.k,d.t,d.nm,d.id,d.s,d.f,d.m,d.a,d.p,d.h,d.l,d.ph,d.ac]);
        }
        /* The part of a seal that names the element and its form. A page may react to a press with another text or,
           as many do to count clicks, with another address of the link. */
        function aim(s){return JSON.stringify(JSON.parse(s).slice(0,10));}
        function find(t){
          if(typeof t==='number'){var l=window[KEY];var e=l&&l[t-1];return e&&e.isConnected?e:null;}
          return document.querySelector(t);
        }
    """.trimIndent()

    private fun wrap(body: String) = "(function(){\n$HELPERS\n$body\n})()"

    /** [target] as the scripts take it: the number of a listed item, or a CSS selector. */
    private fun literal(target: String): String =
        target.trim().removePrefix("[").removeSuffix("]").toIntOrNull()?.toString() ?: quote(target)

    fun snapshot(maxText: Int): String = wrap(
        """
        var all=document.querySelectorAll('a[href],button,input:not([type=hidden]),select,textarea,summary,[role=button],[role=link],[role=tab],[role=menuitem],[onclick],[contenteditable=""],[contenteditable=true]');
        var kept=[],items=[],more=0;
        for(var i=0;i<all.length;i++){
          var e=all[i];
          if(!e.getClientRects().length||getComputedStyle(e).visibility==='hidden'||e.disabled)continue;
          if(kept.length>=$MAX_ITEMS){more++;continue;}
          kept.push(e);items.push(describe(e,kept.length));
        }
        Object.defineProperty(window,KEY,{value:kept,configurable:true,writable:true});
        var t=document.body?(document.body.innerText||document.body.textContent||''):'';
        t=t.replace(/[ \t\u00a0]+/g,' ').replace(/ ?\n ?/g,'\n').replace(/\n{3,}/g,'\n\n').trim();
        return {t:t.slice(0,$maxText),n:t.length,i:items,m:more};
        """.trimIndent(),
    )

    /**
     * Empties the fields of a copied element. The copy belongs to a document that loads and runs nothing. Every text
     * field and hidden input is emptied, not only those that look secret: the list of items shows the harmless values.
     */
    private val BARE = """
        var inert=document.implementation.createHTMLDocument('');
        function bare(r){
          var S='input,textarea,template',q=Array.prototype.slice.call(r.querySelectorAll(S));
          if(r.matches&&r.matches(S))q.push(r);
          q.forEach(function(x){
            var t=x.tagName.toLowerCase();
            if(t==='template')bare(x.content);
            else if(t==='textarea'){if(x.textContent)x.textContent='(hidden)';}
            else if(!/^(button|submit|reset|image|checkbox|radio|file)${'$'}/.test(low(x.type))&&x.getAttribute('value'))x.setAttribute('value','(hidden)');
          });
          return r;
        }
    """.trimIndent()

    fun read(selector: String?, html: Boolean, offset: Int, limit: Int): String = wrap(
        """
        var l=${if (selector == null) (if (html) "[document.documentElement]" else "[document.body]") else "document.querySelectorAll(${quote(selector)})"};
        if(!l.length||!l[0])return {c:0,n:0,t:''};
        ${if (html) BARE else ""}
        var t=Array.prototype.slice.call(l,0,200).map(function(e){return ${if (html) "bare(inert.importNode(e,true)).outerHTML" else "e.innerText||e.textContent||''"};}).join('\n');
        ${if (html) "" else "t=t.replace(/[ \\t\\u00a0]+/g,' ').replace(/ ?\\n ?/g,'\\n').replace(/\\n{3,}/g,'\\n\\n').trim();"}
        return {c:l.length,n:t.length,t:t.slice($offset,${offset + limit})};
        """.trimIndent(),
    )

    fun describe(target: String): String = wrap("var e=find(${literal(target)});if(!e)return null;var d=describe(e,0);d.o=location.origin;d.z=seal(e);return d;")

    /** The open document, for [parseDocument]. */
    fun document(): String = "(function(){\n$DOCUMENT\nreturn {o:location.origin,z:doc()};\n})()"

    fun exists(selector: String): String = "(function(){return !!document.querySelector(${quote(selector)});})()"

    /**
     * Clicks [target] if it still has the [seal] it was described with. Returns "ok", "gone" or "moved". Looking and
     * clicking are one script, so the page cannot change anything in between; its own reaction to the pointer is checked again.
     */
    fun click(target: String, seal: String): String = wrap(
        """
        var e=find(${literal(target)}),S=${quote(seal)};if(!e)return 'gone';
        if(seal(e)!==S)return 'moved';
        if(e.scrollIntoView)e.scrollIntoView({block:'center'});
        ['pointerdown','mousedown','pointerup','mouseup'].forEach(function(n){
          e.dispatchEvent(new (n[0]==='p'?PointerEvent:MouseEvent)(n,{bubbles:true,cancelable:true,view:window}));
        });
        if(e.focus)e.focus();
        if(aim(seal(e))!==aim(S))return 'moved';
        e.click();return 'ok';
        """.trimIndent(),
    )

    /** Sets [target] if it still has the [seal] it was described with. Returns "ok", or why the value was not taken. */
    fun fill(target: String, seal: String, value: String): String = wrap(
        """
        var e=find(${literal(target)}),S=${quote(seal)},v=${quote(value)};if(!e)return 'gone';
        if(seal(e)!==S)return 'moved';
        if(e.disabled||e.readOnly)return 'locked';
        var k=kind(e);
        if(e.focus)e.focus();
        if(aim(seal(e))!==aim(S))return 'moved';
        if(k==='select'){
          var o=Array.prototype.filter.call(e.options,function(x){return x.value===v||clean(x.text,200)===clean(v,200);})[0];
          if(!o)return 'options: '+Array.prototype.slice.call(e.options,0,60).map(function(x){return clean(x.text,60);}).join(' | ');
          e.value=o.value;
        }else if(k==='field'&&e.isContentEditable&&!('value' in e)){e.textContent=v;}
        else if(k==='field'){
          var p=e.tagName.toLowerCase()==='textarea'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;
          Object.getOwnPropertyDescriptor(p,'value').set.call(e,v);
        }else return 'kind';
        e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));
        if(k==='field'&&'value' in e&&e.value.replace(/\r\n/g,'\n')!==v)return 'changed';
        return 'ok';
        """.trimIndent(),
    )

    /**
     * Sends the form of a field, or presses Enter in a field without a form. The page has reacted to [value] by then, so
     * this first checks that the form is the one the [seal] names and that the field still holds the value. Returns
     * "ok", "gone", "moved" or "changed".
     */
    fun submit(target: String, seal: String, value: String): String = wrap(
        """
        var e=find(${literal(target)}),S=${quote(seal)},v=${quote(value)};if(!e)return 'gone';
        if(aim(seal(e))!==aim(S))return 'moved';
        var k=kind(e),o=k==='select'&&e.selectedOptions&&e.selectedOptions[0];
        if(k==='field'&&'value' in e&&e.value.replace(/\r\n/g,'\n')!==v)return 'changed';
        if(k==='select'&&!(o&&(o.value===v||clean(o.text,200)===clean(v,200))))return 'changed';
        var f=e.form||e.closest('form');
        if(f&&f.requestSubmit){f.requestSubmit();return 'ok';}
        ['keydown','keypress','keyup'].forEach(function(n){e.dispatchEvent(new KeyboardEvent(n,{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true,cancelable:true}));});
        return 'ok';
        """.trimIndent(),
    )

    // ---- scripts of the model ----------------------------------------------------------------------

    /**
     * Starts [script] as the body of an async function and keeps its outcome under [key] until [poll] fetches it.
     * [expression]: the script is one expression, whose value is the result. A script that does not parse in the chosen
     * form runs nothing at all and leaves the answer null, so the other form can be tried. In another document than the
     * one with [seal] nothing runs and the answer is "moved".
     */
    fun start(key: String, script: String, expression: Boolean, seal: String): String = """
        (function(){
          if((function(){${DOCUMENT.replace("\n", " ")} return doc();})()!==${quote(seal)})return 'moved';
          var s={d:0,r:'',n:0};
          Object.defineProperty(window,${quote(key)},{value:s,configurable:true});
          function show(v){
            if(v===undefined)return 'undefined';
            try{
              if(v instanceof Node)v=v.outerHTML||v.textContent;
              else if(v instanceof NodeList||v instanceof HTMLCollection)v=Array.prototype.map.call(v,function(x){return x.outerHTML||x.textContent;});
              else if(v instanceof Map||v instanceof Set)v=Array.from(v);
              var t=JSON.stringify(v);return t===undefined?String(v):t;
            }catch(e){return String(v);}
          }
          function end(d,t){if(!s.d){s.n=t.length;s.r=t.slice(0,$MAX_RESULT);s.d=d;}}
          (async function(){${if (expression) "return (" else ""}
    """.trimIndent() + "\n$script\n" + """
          ${if (expression) ");" else ""}})().then(function(v){end(1,show(v));},function(e){end(2,String(e&&e.stack||e));});
          return true;
        })()
    """.trimIndent()

    fun poll(key: String): String =
        "(function(){var s=window[${quote(key)}];if(!s)return {d:-1};if(s.d)delete window[${quote(key)}];return {d:s.d,r:s.r,n:s.n};})()"

    // ---- reading the answers -----------------------------------------------------------------------

    private fun obj(json: String?): JSONObject? =
        runCatching { JSONTokener(json ?: return null).nextValue() as? JSONObject }.getOrNull()

    /** The plain value of a script's JSON answer: a String, Boolean, Number or null. */
    fun value(json: String?): Any? = runCatching { JSONTokener(json ?: return null).nextValue().takeIf { it != JSONObject.NULL } }.getOrNull()

    private fun item(o: JSONObject): PageItem = PageItem(
        number = o.optInt("n"), kind = o.optString("k"), label = plain(o.optString("l")), type = o.optString("t"), href = o.optString("h"),
        value = plain(o.optString("v")), checked = o.optBoolean("c"), name = plain(o.optString("nm")), id = plain(o.optString("id")),
        hint = plain(o.optString("ph")), autocomplete = o.optString("ac"), submits = o.optBoolean("s"), inForm = o.optBoolean("f"),
        method = o.optString("m"), action = o.optString("a"), formHasPassword = o.optBoolean("p"),
        origin = o.optString("o"), seal = o.optString("z"),
    )

    fun parseDocument(json: String?): PageDocument? = obj(json)?.takeIf { it.has("z") }?.let { PageDocument(it.optString("o"), it.optString("z")) }

    fun parseItem(json: String?): PageItem? = obj(json)?.takeIf { it.has("k") }?.let(::item)

    fun parseSnapshot(json: String?): PageSnapshot? {
        val o = obj(json) ?: return null
        val list = o.optJSONArray("i")
        val items = if (list == null) emptyList() else (0 until minOf(list.length(), MAX_ITEMS)).mapNotNull { list.optJSONObject(it) }.map(::item)
        return PageSnapshot(o.optString("t"), o.optInt("n"), items, o.optInt("m"))
    }

    fun parsePart(json: String?): PagePart? = obj(json)?.let { PagePart(it.optInt("c"), it.optInt("n"), it.optString("t")) }

    fun parseState(json: String?): ScriptState {
        val o = obj(json) ?: return ScriptState(done = false, gone = true, failed = false, text = "", total = 0)
        val d = o.optInt("d", -1)
        return ScriptState(d > 0, d < 0, d == 2, o.optString("r").take(MAX_RESULT), o.optInt("n"))
    }

    /** Text of a page inside a question or a list line: no line breaks and nothing that reorders or hides characters. */
    fun plain(text: String): String = text.filterNot { hidden(it) || it.isISOControl() && it != ' ' && it != '\n' && it != '\t' }
        .replace(Regex("\\s+"), " ").trim()

    /** [text] with its line breaks, and with everything hidden in it made visible. */
    fun visible(text: String): String = buildString {
        text.forEach { if (hidden(it) || it.isISOControl() && it != '\n' && it != '\t') append("\\u%04x".format(it.code)) else append(it) }
    }

    /** Characters that make a shown text read differently from what it is. */
    fun hidden(c: Char): Boolean = c in '\u200b'..'\u200f' || c in '\u202a'..'\u202e' || c in '\u2060'..'\u2069' || c == '\ufeff' || c == '\u061c'
}
