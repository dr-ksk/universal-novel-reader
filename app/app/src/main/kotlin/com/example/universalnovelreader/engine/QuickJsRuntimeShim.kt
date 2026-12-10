package com.example.universalnovelreader.engine

/**
 * QuickJS 実行環境に注入する標準ランタイムシム。
 *
 * 1. パターンA（第一級ネイティブAPI）:
 *    `Html.parse(html, baseUrl?)` -> ネイティブ Jsoup を直接呼び出す軽量ハンドル API
 *    (`doc.text(css?)`, `doc.html(css?)`, `doc.attr(css, name)`, `doc.select(css)`, `doc.selectFirst(css)`, `doc.remove(css)`, `doc.release()`)
 *
 * 2. 既存JS定義互換シム（裏側はすべてネイティブ Jsoup / OkHttp / Kotlin delay）:
 *    `window`, `DOMParser`, `document`, `URL`, `URLSearchParams`, `fetch`, `setTimeout`, `AppBridgeAsync`
 */
object QuickJsRuntimeShim {

    val PRELUDE_JS: String = """
        var window = globalThis;

        function __parseHandleCsv(csv) {
          if (!csv) return [];
          var parts = String(csv).split(",");
          var out = [];
          for (var i = 0; i < parts.length; i++) {
            var n = parseInt(parts[i], 10);
            if (!isNaN(n) && n > 0) out.push(n);
          }
          return out;
        }

        function __HtmlElement(handle, isDoc) {
          this.__h = handle;
          this.__isDoc = Boolean(isDoc);
        }

        __HtmlElement.prototype.text = function(css) {
          if (css !== undefined && css !== null && String(css).length > 0) {
            return __nativeHtml.selectText(this.__h, String(css));
          }
          return __nativeHtml.text(this.__h);
        };

        __HtmlElement.prototype.html = function(css) {
          if (css !== undefined && css !== null && String(css).length > 0) {
            return __nativeHtml.selectHtml(this.__h, String(css));
          }
          return __nativeHtml.innerHtml(this.__h);
        };

        __HtmlElement.prototype.outerHtml = function() {
          return __nativeHtml.outerHtml(this.__h);
        };

        __HtmlElement.prototype.attr = function(a, b) {
          if (b !== undefined) {
            return __nativeHtml.selectAttr(this.__h, String(a), String(b));
          }
          return __nativeHtml.attr(this.__h, String(a));
        };

        __HtmlElement.prototype.selectFirst = function(css) {
          var h = __nativeHtml.querySelector(this.__h, String(css));
          return h > 0 ? new __HtmlElement(h, false) : null;
        };

        __HtmlElement.prototype.select = function(css) {
          var ids = __parseHandleCsv(__nativeHtml.querySelectorAllCsv(this.__h, String(css)));
          var res = [];
          for (var i = 0; i < ids.length; i++) {
            res.push(new __HtmlElement(ids[i], false));
          }
          return res;
        };

        __HtmlElement.prototype.remove = function(css) {
          if (css !== undefined && css !== null && String(css).length > 0) {
            __nativeHtml.removeAll(this.__h, String(css));
          } else {
            __nativeHtml.remove(this.__h);
          }
          return this;
        };

        __HtmlElement.prototype.matches = function(css) {
          return Boolean(__nativeHtml.matches(this.__h, String(css)));
        };

        __HtmlElement.prototype.getAttribute = function(name) {
          return __nativeHtml.attr(this.__h, String(name));
        };

        __HtmlElement.prototype.querySelector = function(css) {
          return this.selectFirst(css);
        };

        __HtmlElement.prototype.querySelectorAll = function(css) {
          return this.select(css);
        };

        __HtmlElement.prototype.closest = function(css) {
          var h = __nativeHtml.closest(this.__h, String(css));
          return h > 0 ? new __HtmlElement(h, false) : null;
        };

        __HtmlElement.prototype.cloneNode = function() {
          var h = __nativeHtml.clone(this.__h);
          return h > 0 ? new __HtmlElement(h, this.__isDoc) : null;
        };

        __HtmlElement.prototype.clone = function() {
          return this.cloneNode(true);
        };

        __HtmlElement.prototype.parent = function() {
          var h = __nativeHtml.parent(this.__h);
          return h > 0 ? new __HtmlElement(h, false) : null;
        };

        __HtmlElement.prototype.release = function() {
          __nativeHtml.release(this.__h);
        };

        Object.defineProperties(__HtmlElement.prototype, {
          textContent: {
            get: function() { return __nativeHtml.text(this.__h); }
          },
          innerText: {
            get: function() { return __nativeHtml.text(this.__h); }
          },
          innerHTML: {
            get: function() { return __nativeHtml.innerHtml(this.__h); }
          },
          outerHTML: {
            get: function() { return __nativeHtml.outerHtml(this.__h); }
          },
          href: {
            get: function() {
              var raw = __nativeHtml.attr(this.__h, "href");
              return raw ? __nativeHtml.resolveUrl(raw, __baseUrl || "") : "";
            }
          },
          parentElement: {
            get: function() { return this.parent(); }
          },
          title: {
            get: function() { return __nativeHtml.title(this.__h); }
          },
          body: {
            get: function() {
              var h = __nativeHtml.body(this.__h);
              return h > 0 ? new __HtmlElement(h, false) : null;
            }
          },
          documentElement: {
            get: function() { return this; }
          }
        });

        var Html = {
          parse: function(html, baseUrl) {
            var h = __nativeHtml.parse(String(html || ""), String(baseUrl || __baseUrl || ""));
            return new __HtmlElement(h, true);
          },
          resolveUrl: function(raw, base) {
            return __nativeHtml.resolveUrl(String(raw || ""), String(base || __baseUrl || ""));
          }
        };

        function DOMParser() {}
        DOMParser.prototype.parseFromString = function(html) {
          return Html.parse(html, __baseUrl || "");
        };

        function URLSearchParams(search) {
          this._map = {};
          var s = String(search || "");
          if (s.charAt(0) === "?") s = s.slice(1);
          if (!s) return;
          var pairs = s.split("&");
          for (var i = 0; i < pairs.length; i++) {
            var part = pairs[i];
            if (!part) continue;
            var idx = part.indexOf("=");
            var k = idx >= 0 ? part.slice(0, idx) : part;
            var v = idx >= 0 ? part.slice(idx + 1) : "";
            try { k = decodeURIComponent(k.replace(/\+/g, " ")); } catch (e) {}
            try { v = decodeURIComponent(v.replace(/\+/g, " ")); } catch (e) {}
            if (!(k in this._map)) this._map[k] = v;
          }
        }
        URLSearchParams.prototype.get = function(key) {
          return Object.prototype.hasOwnProperty.call(this._map, key) ? this._map[key] : null;
        };
        URLSearchParams.prototype.has = function(key) {
          return Object.prototype.hasOwnProperty.call(this._map, key);
        };

        function URL(raw, base) {
          var parsed = JSON.parse(__nativeHtml.parseUrlJson(String(raw || ""), String(base || "")));
          this.href = parsed.href || "";
          this.origin = parsed.origin || "";
          this.protocol = parsed.protocol || "";
          this.host = parsed.host || "";
          this.hostname = parsed.hostname || "";
          this.port = parsed.port || "";
          this.pathname = parsed.pathname || "/";
          this.search = parsed.search || "";
          this.hash = parsed.hash || "";
          this.searchParams = new URLSearchParams(this.search);
        }
        URL.prototype.toString = function() { return this.href; };

        function setTimeout(fn, ms) {
          var delayMs = Number(ms) || 0;
          __nativeSleep(delayMs).then(function() {
            if (typeof fn === "function") fn();
          });
          return 0;
        }
        function clearTimeout() {}

        async function fetch(urlOrPath, opts) {
          var resolved = __nativeHtml.resolveUrl(String(urlOrPath || ""), String(__baseUrl || ""));
          var headersStr = "";
          if (opts && opts.headers) {
            headersStr = typeof opts.headers === "string" ? opts.headers : JSON.stringify(opts.headers);
          }
          var rawJson = await __nativeFetch(resolved, headersStr);
          var data = JSON.parse(rawJson || '{"status":0,"ok":false,"body":""}');
          var bodyText = data.body || "";
          return {
            ok: Boolean(data.ok),
            status: Number(data.status) || 0,
            text: async function() { return bodyText; },
            json: async function() { return JSON.parse(bodyText); }
          };
        }

        window.AppBridgeAsync = {
          httpGet: async function(url, headersObj) {
            var headersStr = headersObj ? (typeof headersObj === "string" ? headersObj : JSON.stringify(headersObj)) : "";
            return await __nativeHttpGet(String(url || ""), headersStr);
          },
          sleep: async function(ms) {
            await __nativeSleep(Number(ms) || 0);
          }
        };

        var document = null;
        function __initDocument(html, baseUrl) {
          __baseUrl = String(baseUrl || "");
          var h = __nativeHtml.parsePinned(String(html || ""), __baseUrl);
          document = new __HtmlElement(h, true);
        }
    """.trimIndent()
}
