package com.amwolfstein.sistrum.lyrics

/**
 * Small XML tree used by the TTML parser. Unlike a whitespace-dropping DOM, it keeps every text node
 * because TTML word spacing lives in whitespace-only text between spans.
 */
internal class LyricsXmlNode(
    val kind: Kind,
) {
    enum class Kind { Element, Text, CData }

    class Attribute(
        val name: String,
        val localName: String,
        val uri: String?,
        val value: String,
    )

    var name = ""
    var localName = ""
    var uri: String? = null
    var attributes: List<Attribute> = emptyList()
    val children = mutableListOf<LyricsXmlNode>()
    var text = ""

    /** DOM `textContent`: every descendant text and CDATA section. */
    val textContent: String
        get() = if (kind == Kind.Element) children.joinToString("") { it.textContent } else text

    val childElements: List<LyricsXmlNode> get() = children.filter { it.kind == Kind.Element }
}

/** Formats TTML for the source editor while leaving the selected lyric unchanged. */
fun formatLyricsSource(lyric: Lyric): String {
    val content = lyric.content
    val isTtml = lyric.format == LyricsFormat.TTML || (lyric.format == null && PrepareLyrics.hasTtmlRoot(content))
    if (!isTtml || content.encodeToByteArray().size > PrepareLyrics.MAX_LYRIC_BYTES) return content
    return try {
        LyricsXmlReader.indentTtml(content)
    } catch (_: LyricsXmlException) {
        content
    }
}

internal class LyricsXmlException(
    message: String,
) : Exception(message)

/**
 * Non-validating XML 1.0 reader. A document type declaration is checked and only its attribute
 * declarations take effect; entity declarations are rejected, so no entity is ever expanded beyond
 * the five predefined ones and character references.
 */
internal object LyricsXmlReader {
    private const val XmlNamespace = "http://www.w3.org/XML/1998/namespace"
    private const val MaxDepth = 256
    private const val MaxDeclarationLength = 4096
    private const val MaxDeclaredAttributes = 64
    private val publicIdentifier = Regex("[ \\na-zA-Z0-9'()+,./:=?;!*#@\$_%-]*")

    private class DeclaredAttribute(
        val cdata: Boolean,
        val default: String?,
    )

    fun parse(source: String): LyricsXmlNode = Reader(normalize(source)).document()

    fun indentTtml(source: String): String {
        val text = normalize(source)
        val indentation = TtmlIndentation(text)
        Reader(text, indentation).document()
        return indentation.finish()
    }

    private fun normalize(source: String): String = source.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')

    private class Reader(
        private val text: String,
        private val indentation: TtmlIndentation? = null,
    ) {
        private var index = 0
        private val stack = mutableListOf<LyricsXmlNode>()
        private val scopes = mutableListOf(mapOf("xml" to XmlNamespace))
        private var root: LyricsXmlNode? = null
        private var sawDoctype = false
        private val declared = mutableMapOf<String, MutableMap<String, DeclaredAttribute>>()

        fun document(): LyricsXmlNode {
            if (text.any { !isXmlChar(it.code) }) fail("character not allowed in XML")
            while (index < text.length) {
                val start = index
                val depth = stack.size
                when {
                    text.startsWith("<?", index) -> processingInstruction()
                    text.startsWith("<!--", index) -> comment()
                    text.startsWith("<![CDATA[", index) -> cdata()
                    text.startsWith("<!DOCTYPE", index) -> doctype()
                    text.startsWith("<!", index) -> fail("unsupported declaration")
                    text.startsWith("</", index) -> endTag()
                    text[index] == '<' -> startTag()
                    else -> characters()
                }
                if (indentation != null && text[start] == '<') {
                    val opened = if (stack.size > depth) stack.last() else null
                    indentation.appendMarkup(start, index, minOf(depth, stack.size), opened, closed = stack.size < depth)
                }
            }
            if (stack.isNotEmpty()) fail("unclosed element <${stack.last().name}>")
            return root ?: fail("no root element")
        }

        private fun fail(reason: String): Nothing = throw LyricsXmlException(reason)

        private fun skipPast(marker: String) {
            val end = text.indexOf(marker, index)
            if (end < 0) fail("unterminated markup")
            index = end + marker.length
        }

        /** The `xml` target is reserved for the declaration that may only open the document. */
        private fun processingInstruction() {
            val start = index
            index += 2
            val target = name()
            if (target.equals("xml", ignoreCase = true) && (start != 0 || target != "xml")) {
                fail("misplaced XML declaration")
            }
            if (!text.startsWith("?>", index) && !skipSpace()) fail("malformed processing instruction")
            skipPast("?>")
        }

        private fun comment() {
            val end = text.indexOf("-->", index + 4)
            if (end < 0) fail("unterminated comment")
            val body = text.substring(index + 4, end)
            if ("--" in body || body.endsWith('-')) fail("'--' inside a comment")
            index = end + 3
        }

        /**
         * A document type declaration is valid TTML. It must appear once, before the root. External
         * identifiers are never fetched, which keeps external entities disabled.
         */
        private fun doctype() {
            if (sawDoctype) fail("repeated DOCTYPE")
            if (root != null) fail("DOCTYPE after the root element")
            sawDoctype = true
            index += "<!DOCTYPE".length
            if (!skipSpace()) fail("DOCTYPE needs a name")
            name()
            val spaced = skipSpace()
            if (text.startsWith("SYSTEM", index) || text.startsWith("PUBLIC", index)) {
                if (!spaced) fail("missing space before the external identifier")
                externalIdentifier()
                skipSpace()
            }
            if (text.getOrNull(index) == '[') {
                index++
                internalSubset()
                skipSpace()
            }
            if (text.getOrNull(index) != '>') fail("unexpected token in DOCTYPE")
            index++
        }

        private fun externalIdentifier() {
            val public = text.startsWith("PUBLIC", index)
            index += 6
            if (!skipSpace()) fail("external identifier needs a literal")
            val first = quoted()
            if (public) {
                if (!publicIdentifier.matches(first)) fail("invalid PUBLIC identifier")
                if (!skipSpace()) fail("PUBLIC needs a system identifier")
                quoted()
            }
        }

        private fun quoted(): String {
            val quote = text.getOrNull(index)
            if (quote != '"' && quote != '\'') fail("DOCTYPE needs a quoted identifier")
            val end = text.indexOf(quote, index + 1)
            if (end < 0) fail("unterminated DOCTYPE identifier")
            val value = text.substring(index + 1, end)
            index = end + 1
            return value
        }

        /** Comments, processing instructions and non-entity declarations; nothing here is expanded. */
        private fun internalSubset() {
            while (true) {
                skipSpace()
                when {
                    text.getOrNull(index) == ']' -> {
                        index++
                        return
                    }

                    text.startsWith("<!--", index) -> {
                        comment()
                    }

                    text.startsWith("<?", index) -> {
                        processingInstruction()
                    }

                    else -> {
                        val declaration = declaration()
                        when {
                            declaration.startsWith("<!ATTLIST") -> declareAttributes(declaration)
                            !DtdDeclarations.isValid(declaration) -> fail("unsupported DOCTYPE declaration")
                        }
                    }
                }
            }
        }

        /** The first declaration of an attribute binds, as XML 1.0 requires. */
        private fun declareAttributes(declaration: String) {
            val list = DtdDeclarations.attributeList(declaration) ?: fail("unsupported DOCTYPE declaration")
            val attributes = declared.getOrPut(list.element) { mutableMapOf() }
            for (definition in list.definitions) {
                val cdata = definition.type == "CDATA"
                val default =
                    definition.literal
                        ?.let { decode(it, attribute = true) }
                        ?.let { if (cdata) it else collapse(it) }
                attributes.getOrPut(definition.name) { DeclaredAttribute(cdata, default) }
            }
            if (declared.values.sumOf { it.size } > MaxDeclaredAttributes) fail("too many declared attributes")
        }

        private fun collapse(value: String): String = value.split(' ').filter { it.isNotEmpty() }.joinToString(" ")

        /** The markup up to its closing `>`, ignoring any `>` inside a literal. */
        private fun declaration(): String {
            val start = index
            var quote: Char? = null
            while (index < text.length) {
                // Bounds the backtracking of the declaration patterns.
                if (index - start >= MaxDeclarationLength) fail("DOCTYPE declaration too long")
                val c = text[index++]
                when {
                    quote != null -> if (c == quote) quote = null
                    c == '"' || c == '\'' -> quote = c
                    c == '>' -> return text.substring(start, index)
                }
            }
            fail("unterminated DOCTYPE")
        }

        private fun cdata() {
            if (stack.isEmpty()) fail("CDATA outside the root element")
            val start = index + 9
            val end = text.indexOf("]]>", start)
            if (end < 0) fail("unterminated CDATA section")
            append(text.substring(start, end), LyricsXmlNode.Kind.CData)
            index = end + 3
        }

        private fun characters() {
            val end = text.indexOf('<', index).let { if (it < 0) text.length else it }
            val raw = text.substring(index, end)
            index = end
            if ("]]>" in raw) fail("']]>' in text")
            if (stack.isEmpty()) {
                if (!raw.all { it == ' ' || it == '\t' || it == '\n' }) fail("text outside the root element")
                return
            }
            append(decode(raw, attribute = false), LyricsXmlNode.Kind.Text)
        }

        /** Adjacent character data forms one text node. */
        private fun append(
            value: String,
            kind: LyricsXmlNode.Kind,
        ) {
            val parent = stack.lastOrNull() ?: return
            val last = parent.children.lastOrNull()
            if (last != null && last.kind == kind) {
                last.text += value
            } else {
                parent.children += LyricsXmlNode(kind).also { it.text = value }
            }
        }

        private fun startTag() {
            if (stack.isEmpty() && root != null) fail("multiple root elements")
            if (stack.size >= MaxDepth) fail("elements nested too deeply")
            index++
            val elementName = name()
            val rawAttributes = mutableListOf<Pair<String, String>>()
            while (true) {
                val hadSpace = skipSpace()
                if (index >= text.length) fail("unterminated start tag")
                if (text.startsWith("/>", index) || text[index] == '>') break
                if (!hadSpace) fail("missing space before attribute")
                val attributeName = name()
                skipSpace()
                if (index >= text.length || text[index] != '=') fail("missing attribute value")
                index++
                skipSpace()
                val quote = text.getOrNull(index)
                if (quote != '"' && quote != '\'') fail("unquoted attribute value")
                val end = text.indexOf(quote, index + 1)
                if (end < 0) fail("unterminated attribute value")
                val raw = text.substring(index + 1, end)
                if ('<' in raw) fail("'<' in attribute value")
                if (rawAttributes.any { it.first == attributeName }) fail("duplicate attribute $attributeName")
                rawAttributes += attributeName to decode(raw, attribute = true)
                index = end + 1
            }
            val selfClosing = text.startsWith("/>", index)
            index += if (selfClosing) 2 else 1
            declared[elementName]?.forEach { (attributeName, declaration) ->
                val at = rawAttributes.indexOfFirst { it.first == attributeName }
                if (at < 0) {
                    declaration.default?.let { rawAttributes += attributeName to it }
                } else if (!declaration.cdata) {
                    rawAttributes[at] = attributeName to collapse(rawAttributes[at].second)
                }
            }

            val scope = scopes.last().toMutableMap()
            val plain = mutableListOf<Pair<String, String>>()
            for ((attributeName, value) in rawAttributes.sortedBy { it.first }) {
                when {
                    attributeName == "xmlns" -> scope[""] = value
                    attributeName.startsWith("xmlns:") -> scope[attributeName.substring(6)] = value
                    else -> plain += attributeName to value
                }
            }
            val (prefix, local) = split(elementName)
            val element =
                LyricsXmlNode(LyricsXmlNode.Kind.Element).apply {
                    name = elementName
                    localName = local
                    uri = scope[prefix ?: ""]
                    attributes =
                        plain.map { (attributeName, value) ->
                            val (attributePrefix, attributeLocal) = split(attributeName)
                            LyricsXmlNode.Attribute(attributeName, attributeLocal, attributePrefix?.let { scope[it] }, value)
                        }
                }
            val parent = stack.lastOrNull()
            if (parent != null) parent.children += element else root = element
            if (!selfClosing) {
                stack += element
                scopes += scope
            }
        }

        private fun endTag() {
            index += 2
            val elementName = name()
            skipSpace()
            if (text.getOrNull(index) != '>') fail("malformed end tag")
            index++
            val open = stack.removeLastOrNull() ?: fail("unexpected end tag </$elementName>")
            if (open.name != elementName) fail("mismatched end tag </$elementName>")
            scopes.removeAt(scopes.lastIndex)
        }

        private fun name(): String {
            val start = index
            while (index < text.length && isNameChar(text[index], index == start)) index++
            if (index == start) fail("missing name")
            return text.substring(start, index)
        }

        private fun skipSpace(): Boolean {
            val start = index
            while (index < text.length && (text[index] == ' ' || text[index] == '\t' || text[index] == '\n')) index++
            return index > start
        }

        private fun isNameChar(
            c: Char,
            first: Boolean,
        ): Boolean =
            when {
                c.isLetter() || c == '_' || c == ':' -> true
                first -> c.code >= 0x80 && !c.isWhitespace()
                else -> c.isDigit() || c == '-' || c == '.' || c == '·' || (c.code >= 0x80 && !c.isWhitespace())
            }

        private fun decode(
            raw: String,
            attribute: Boolean,
        ): String {
            if ('&' !in raw && !(attribute && ('\t' in raw || '\n' in raw))) return raw
            val out = StringBuilder(raw.length)
            var cursor = 0
            while (cursor < raw.length) {
                val c = raw[cursor]
                if (c == '&') {
                    val end = raw.indexOf(';', cursor)
                    if (end < 0) fail("unterminated entity reference")
                    out.append(entity(raw.substring(cursor + 1, end)))
                    cursor = end + 1
                } else {
                    // Attribute-value normalization turns literal tabs and newlines into spaces.
                    out.append(if (attribute && (c == '\t' || c == '\n')) ' ' else c)
                    cursor++
                }
            }
            return out.toString()
        }

        private fun entity(name: String): String =
            when (name) {
                "lt" -> {
                    "<"
                }

                "gt" -> {
                    ">"
                }

                "amp" -> {
                    "&"
                }

                "quot" -> {
                    "\""
                }

                "apos" -> {
                    "'"
                }

                else -> {
                    val code =
                        when {
                            name.startsWith("#x") -> {
                                name
                                    .substring(2)
                                    .takeIf { digits -> digits.all { it in "0123456789abcdefABCDEF" } }
                                    ?.toIntOrNull(16)
                            }

                            name.startsWith("#") -> {
                                name
                                    .substring(1)
                                    .takeIf { digits -> digits.all { it in '0'..'9' } }
                                    ?.toIntOrNull()
                            }

                            else -> {
                                fail("undefined entity &$name;")
                            }
                        }
                    if (code == null || code in 0xD800..0xDFFF || !isXmlChar(code)) fail("invalid character reference")
                    codePointString(code)
                }
            }

        /** XML 1.0 `Char`, seen one UTF-16 unit at a time for raw text, so surrogates pass. */
        private fun isXmlChar(code: Int): Boolean =
            code == 0x9 || code == 0xA || code == 0xD || (code in 0x20..0x10FFFF && code != 0xFFFE && code != 0xFFFF)

        private fun codePointString(code: Int): String =
            if (code < 0x10000) {
                code.toChar().toString()
            } else {
                val value = code - 0x10000
                charArrayOf((0xD800 + (value shr 10)).toChar(), (0xDC00 + (value and 0x3FF)).toChar()).concatToString()
            }

        private fun split(name: String): Pair<String?, String> {
            val colon = name.indexOf(':')
            return if (colon < 0) null to name else name.substring(0, colon) to name.substring(colon + 1)
        }
    }

    private class AttributeDefinition(
        val name: String,
        val type: String,
        val literal: String?,
    )

    private class AttributeList(
        val element: String,
        val definitions: List<AttributeDefinition>,
    )

    /** ELEMENT, ATTLIST and NOTATION syntax. ENTITY and parameter references never match. */
    private object DtdDeclarations {
        private const val S = "[ \\t\\n]+"
        private const val O = "[ \\t\\n]*"
        private const val Name = "[\\p{L}_:][\\p{L}\\p{N}_:.·-]*"
        private const val Token = "[\\p{L}\\p{N}_:.·-]+"
        private const val Literal = "(?:\"[^\"<]*\"|'[^'<]*')"
        private const val AttributeType =
            "(?:CDATA|IDREFS|IDREF|ID|ENTITIES|ENTITY|NMTOKENS|NMTOKEN|" +
                "NOTATION$S\\($O$Name(?:$O\\|$O$Name)*$O\\)|\\($O$Token(?:$O\\|$O$Token)*$O\\))"
        private const val PublicLiteral =
            "(?:\"[ \\na-zA-Z0-9'()+,./:=?;!*#@\$_%-]*\"|'[ \\na-zA-Z0-9()+,./:=?;!*#@\$_%-]*')"
        private val attributeListStart = Regex("<!ATTLIST$S($Name)")
        private val attributeDefinition =
            Regex("$S($Name)$S($AttributeType)$S(?:#REQUIRED|#IMPLIED|(?:#FIXED$S)?($Literal))")
        private val declarationEnd = Regex("$O>")
        private val notation =
            Regex("<!NOTATION$S$Name$S(?:SYSTEM$S$Literal|PUBLIC$S$PublicLiteral(?:$S$Literal)?)$O>")
        private val element = Regex("<!ELEMENT$S$Name$S(.+?)$O>")
        private val mixed = Regex("\\($O#PCDATA(?:$O\\)\\*?|(?:$O\\|$O$Name)+$O\\)\\*)")
        private val delimiterSpace = Regex("$O([(),|])$O")
        private val particle = Regex("$Name[?*+]?")
        private val group = Regex("\\((?:x(?:,x)*|x(?:\\|x)+)\\)[?*+]?")

        /** Null when the declaration is malformed. A literal keeps its raw value without quotes. */
        fun attributeList(declaration: String): AttributeList? {
            val start = attributeListStart.matchAt(declaration, 0) ?: return null
            var at = start.range.last + 1
            val definitions = mutableListOf<AttributeDefinition>()
            while (!declarationEnd.matches(declaration.substring(at))) {
                val match = attributeDefinition.matchAt(declaration, at) ?: return null
                val (name, type, literal) = match.destructured
                definitions += AttributeDefinition(name, type, literal.takeIf { it.isNotEmpty() }?.drop(1)?.dropLast(1))
                at = match.range.last + 1
            }
            return AttributeList(start.groupValues[1], definitions)
        }

        fun isValid(declaration: String): Boolean {
            if (notation.matches(declaration)) return true
            val content = element.matchEntire(declaration.replace('\n', ' '))?.groupValues?.get(1) ?: return false
            if (content == "EMPTY" || content == "ANY" || mixed.matches(content)) return true
            if (!content.startsWith('(')) return false
            var model = content.replace(delimiterSpace, "$1").replace(particle, "x")
            while (true) {
                val reduced = model.replace(group, "x")
                if (reduced == model) return model == "x"
                model = reduced
            }
        }
    }

    private val blockElements =
        setOf(
            "tt",
            "head",
            "body",
            "div",
            "styling",
            "layout",
            "metadata",
            "iTunesMetadata",
            "translations",
            "translation",
            "transliterations",
            "transliteration",
        )

    private class TtmlIndentation(
        private val source: String,
    ) {
        private val output = StringBuilder(source.length)
        private var cursor = 0
        private var inlineDepth: Int? = null

        fun appendMarkup(
            start: Int,
            end: Int,
            depth: Int,
            opened: LyricsXmlNode?,
            closed: Boolean,
        ) {
            if (inlineDepth != null) {
                if (closed && depth == inlineDepth) {
                    output.append(source, cursor, end)
                    cursor = end
                    inlineDepth = null
                }
            } else {
                if ((cursor until start).all { source[it] in " \t\n" }) {
                    if (output.isNotEmpty()) output.append('\n')
                    repeat(depth) { output.append("  ") }
                } else {
                    output.append(source, cursor, start)
                }
                output.append(source, start, end)
                cursor = end

                // Keep mixed content and the spacing between timed spans intact.
                if (opened != null && (
                        opened.localName !in blockElements ||
                            opened.attributes.any { it.uri == XmlNamespace && it.localName == "space" && it.value == "preserve" }
                    )
                ) {
                    inlineDepth = depth
                }
            }
            if (output.length > PrepareLyrics.MAX_LYRIC_BYTES) throw LyricsXmlException("formatted lyrics too large")
        }

        fun finish(): String {
            if (output.length + source.length - cursor > PrepareLyrics.MAX_LYRIC_BYTES) {
                throw LyricsXmlException("formatted lyrics too large")
            }
            return output.append(source, cursor, source.length).toString()
        }
    }
}
