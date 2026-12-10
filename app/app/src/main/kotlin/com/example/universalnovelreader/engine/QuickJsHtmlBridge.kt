package com.example.universalnovelreader.engine

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URL

/**
 * QuickJS スクリプトからネイティブの Jsoup HTML パーサーおよび URL 解決を高速に呼び出すためのハンドル管理ブリッジ。
 * Android フレームワークに依存せず純粋 JVM で動作するため、単体テストでも直接検証可能。
 */
class QuickJsHtmlBridge(
    private val maxLiveDocs: Int = DEFAULT_MAX_LIVE_DOCS
) {
    private val elements = HashMap<Int, Element>()
    private val docOwnedHandles = LinkedHashMap<Int, MutableList<Int>>()
    private val handleToDocId = HashMap<Int, Int>()
    private var nextHandleId: Int = 1
    private var pinnedDocId: Int = -1

    fun parse(html: String, baseUrl: String = "", pin: Boolean = false): Int {
        val doc = Jsoup.parse(html, baseUrl)
        doc.outputSettings().prettyPrint(false)
        val docId = allocateHandle(doc, ownerDocId = null)
        docOwnedHandles[docId] = mutableListOf(docId)
        handleToDocId[docId] = docId
        if (pin) {
            pinnedDocId = docId
        }
        evictOverflowDocs()
        return docId
    }

    fun title(handle: Int): String {
        val el = elements[handle] ?: return ""
        return (el as? Document)?.title() ?: el.ownerDocument()?.title() ?: ""
    }

    fun body(handle: Int): Int {
        val doc = elements[handle] as? Document ?: return -1
        val bodyEl = doc.body()
        return allocateHandle(bodyEl, ownerDocId = handleToDocId[handle])
    }

    fun outerHtml(handle: Int): String {
        return elements[handle]?.outerHtml() ?: ""
    }

    fun innerHtml(handle: Int): String {
        return elements[handle]?.html() ?: ""
    }

    fun text(handle: Int): String {
        val el = elements[handle] ?: return ""
        return extractElementText(el)
    }

    fun attr(handle: Int, name: String): String? {
        val el = elements[handle] ?: return null
        return if (el.hasAttr(name)) el.attr(name) else null
    }

    fun matches(handle: Int, css: String): Boolean {
        val el = elements[handle] ?: return false
        return runCatching { el.`is`(css) }.getOrDefault(false)
    }

    fun querySelector(handle: Int, css: String): Int {
        val el = elements[handle] ?: return -1
        val found = runCatching { el.selectFirst(css) }.getOrNull() ?: return -1
        return allocateHandle(found, ownerDocId = handleToDocId[handle])
    }

    fun querySelectorAllCsv(handle: Int, css: String): String {
        val el = elements[handle] ?: return ""
        val found = runCatching { el.select(css) }.getOrNull() ?: return ""
        if (found.isEmpty()) return ""
        val owner = handleToDocId[handle]
        val sb = StringBuilder(found.size * 4)
        for (i in 0 until found.size) {
            if (i > 0) sb.append(',')
            sb.append(allocateHandle(found[i], ownerDocId = owner))
        }
        return sb.toString()
    }

    fun selectText(handle: Int, css: String): String {
        val el = elements[handle] ?: return ""
        val target = runCatching { el.selectFirst(css) }.getOrNull() ?: return ""
        return extractElementText(target).trim()
    }

    fun selectHtml(handle: Int, css: String): String {
        val el = elements[handle] ?: return ""
        val target = runCatching { el.selectFirst(css) }.getOrNull() ?: return ""
        return target.html()
    }

    fun selectAttr(handle: Int, css: String, attrName: String): String? {
        val el = elements[handle] ?: return null
        val target = runCatching { el.selectFirst(css) }.getOrNull() ?: return null
        return if (target.hasAttr(attrName)) target.attr(attrName) else null
    }

    fun remove(handle: Int) {
        val el = elements[handle] ?: return
        runCatching { el.remove() }
    }

    fun removeAll(handle: Int, css: String) {
        val el = elements[handle] ?: return
        runCatching { el.select(css).remove() }
    }

    fun clone(handle: Int): Int {
        val el = elements[handle] ?: return -1
        return allocateHandle(el.clone(), ownerDocId = handleToDocId[handle])
    }

    fun parent(handle: Int): Int {
        val el = elements[handle] ?: return -1
        val p = el.parent() ?: return -1
        return allocateHandle(p, ownerDocId = handleToDocId[handle])
    }

    fun closest(handle: Int, css: String): Int {
        val el = elements[handle] ?: return -1
        val found = runCatching { el.closest(css) }.getOrNull() ?: return -1
        return allocateHandle(found, ownerDocId = handleToDocId[handle])
    }

    fun release(handle: Int) {
        val owned = docOwnedHandles.remove(handle)
        if (owned != null) {
            for (h in owned) {
                elements.remove(h)
                handleToDocId.remove(h)
            }
            if (pinnedDocId == handle) {
                pinnedDocId = -1
            }
        } else {
            elements.remove(handle)
            handleToDocId.remove(handle)
        }
    }

    fun clear() {
        elements.clear()
        docOwnedHandles.clear()
        handleToDocId.clear()
        pinnedDocId = -1
    }

    fun liveDocumentCount(): Int = docOwnedHandles.size

    private fun allocateHandle(el: Element, ownerDocId: Int?): Int {
        val id = nextHandleId++
        elements[id] = el
        if (ownerDocId != null) {
            handleToDocId[id] = ownerDocId
            docOwnedHandles[ownerDocId]?.add(id)
        }
        return id
    }

    private fun evictOverflowDocs() {
        if (docOwnedHandles.size <= maxLiveDocs) return
        val iter = docOwnedHandles.entries.iterator()
        while (docOwnedHandles.size > maxLiveDocs && iter.hasNext()) {
            val entry = iter.next()
            if (entry.key == pinnedDocId) continue
            for (h in entry.value) {
                elements.remove(h)
                handleToDocId.remove(h)
            }
            iter.remove()
        }
    }

    private fun extractElementText(el: Element): String {
        val tag = el.tagName()
        return if (tag.equals("script", ignoreCase = true) || tag.equals("style", ignoreCase = true)) {
            el.data()
        } else {
            el.text()
        }
    }

    companion object {
        const val DEFAULT_MAX_LIVE_DOCS = 24

        fun resolveUrl(raw: String, base: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return base
            return try {
                if (base.isNotBlank()) {
                    URL(URL(base), trimmed).toExternalForm()
                } else {
                    URL(trimmed).toExternalForm()
                }
            } catch (_: Exception) {
                try {
                    if (base.isNotBlank()) URI(base).resolve(trimmed).toString() else trimmed
                } catch (_: Exception) {
                    trimmed
                }
            }
        }

        fun parseUrlToJson(raw: String, base: String): String {
            val resolved = resolveUrl(raw, base)
            return try {
                val u = URL(resolved)
                val protocol = "${u.protocol}:"
                val port = if (u.port >= 0) u.port.toString() else ""
                val host = if (port.isNotEmpty()) "${u.host}:$port" else u.host
                val origin = "$protocol//$host"
                val pathname = u.path.ifEmpty { "/" }
                val search = if (!u.query.isNullOrEmpty()) "?${u.query}" else ""
                val hash = if (!u.ref.isNullOrEmpty()) "#${u.ref}" else ""
                buildJsonObject {
                    put("href", u.toExternalForm())
                    put("origin", origin)
                    put("protocol", protocol)
                    put("host", host)
                    put("hostname", u.host)
                    put("port", port)
                    put("pathname", pathname)
                    put("search", search)
                    put("hash", hash)
                }.toString()
            } catch (_: Exception) {
                buildJsonObject {
                    put("href", resolved)
                    put("origin", "")
                    put("protocol", "")
                    put("host", "")
                    put("hostname", "")
                    put("port", "")
                    put("pathname", resolved)
                    put("search", "")
                    put("hash", "")
                }.toString()
            }
        }
    }
}
