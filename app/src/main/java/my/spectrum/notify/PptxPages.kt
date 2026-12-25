package my.spectrum.notify

import android.graphics.Color
import android.graphics.RectF
import android.text.Layout
import org.xmlpull.v1.XmlPullParser
import java.util.zip.ZipFile

/** A small XML tree: enough to walk slides, layouts and masters, which refer back and forth. */
class X(val name: String, val attrs: Map<String, String>) {
    val kids = ArrayList<X>()
    var text = ""

    /** "a:off" and "off" both match "off": prefixes are conventional, not fixed. */
    fun kid(n: String): X? = kids.firstOrNull { it.name == n }
    fun all(n: String): List<X> = kids.filter { it.name == n }
    fun path(vararg ns: String): X? { var x: X? = this; for (n in ns) x = x?.kid(n); return x }
    /** Every descendant called [n], in document order. */
    fun deep(n: String): List<X> = ArrayList<X>().also { collect(n, it) }
    private fun collect(n: String, out: MutableList<X>) { for (k in kids) { if (k.name == n) out.add(k); k.collect(n, out) } }
    fun a(local: String): String? = attrs[local] ?: if (':' in local) null else
        attrs.entries.firstOrNull { it.key.length > local.length && it.key[it.key.length - local.length - 1] == ':' && it.key.endsWith(local) }?.value
    /** A relationship id (r:id, r:embed), never a plain "id". */
    fun rel(local: String = "id"): String? = attrs.entries.firstOrNull { ':' in it.key && it.key.substringAfter(':') == local }?.value
    fun int(local: String): Int? = a(local)?.toIntOrNull()
    fun long(local: String): Long? = a(local)?.toLongOrNull()

    companion object {
        /** A parser straight off the zip entry: the part is never held whole as bytes and a String. */
        fun parser(input: java.io.InputStream): XmlPullParser = android.util.Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            setInput(java.io.InputStreamReader(input, Charsets.UTF_8))
        }

        fun parse(input: java.io.InputStream): X {
            val p = parser(input)
            var root = X("", emptyMap())
            while (p.next() != XmlPullParser.END_DOCUMENT) if (p.eventType == XmlPullParser.START_TAG) root = build(p)
            return root
        }

        /** The element the parser is at, with everything in it; leaves the parser on its end tag. */
        fun build(p: XmlPullParser): X {
            fun element(): X {
                val n = p.attributeCount
                val attrs: Map<String, String> = if (n == 0) emptyMap() else HashMap<String, String>(n * 2).also { m ->
                    for (i in 0 until n) m[p.getAttributeName(i).let { a -> if (a.startsWith("r:") || a.startsWith("xmlns")) a else a.substringAfter(':') }] = p.getAttributeValue(i)
                }
                return X(p.name.substringAfter(':'), attrs)
            }
            val root = element()
            val stack = arrayListOf(root)
            while (stack.isNotEmpty()) when (p.next()) {
                XmlPullParser.START_TAG -> element().let { stack.last().kids.add(it); stack.add(it) }
                XmlPullParser.TEXT -> stack.last().let { it.text = if (it.text.isEmpty()) p.text else it.text + p.text }
                XmlPullParser.END_TAG -> stack.removeAt(stack.size - 1)
                XmlPullParser.END_DOCUMENT -> throw java.io.IOException("cut off")
            }
            return root
        }
    }
}

/**
 * PowerPoint 2007+ slides drawn as slides (R10 page view): text boxes, pictures, shapes, tables and backgrounds where
 * they sit, in the theme's colours, with what the layout and master supply (placeholder positions, text sizes,
 * bullets, logos and backgrounds). Close to PowerPoint for lecture slides; charts, SmartArt and effects are left out.
 */
object PptxPages {
    private const val EMU = 12700f   // per point

    private class Part(val path: String, val x: X, val rels: Map<String, String>)

    private class Theme(val colors: Map<String, Int>, val major: String, val minor: String)

    private class Ctx(val z: ZipFile, val theme: Theme, val clrMap: Map<String, String>, val defaults: X?, val pictures: HashMap<String, ByteArray?>)

    fun read(z: ZipFile): List<Draw.Page> {
        val pres = part(z, "ppt/presentation.xml") ?: return emptyList()
        val sz = pres.x.kid("sldSz")
        val w = (sz?.long("cx") ?: 9144000L) / EMU; val h = (sz?.long("cy") ?: 6858000L) / EMU
        val order = pres.x.kid("sldIdLst")?.all("sldId").orEmpty().mapNotNull { it.rel()?.let { r -> pres.rels[r] } }
        val defaults = pres.x.kid("defaultTextStyle")
        val cache = HashMap<String, Part?>()
        fun get(path: String) = cache.getOrPut(path) { part(z, path) }
        val pictures = HashMap<String, ByteArray?>()   // one copy of a logo or a background used on every slide
        return order.mapNotNull { path ->
            val slide = get(path) ?: return@mapNotNull null
            val layout = slide.rels.values.firstOrNull { "slideLayout" in it }?.let { get(it) }
            val master = layout?.rels?.values?.firstOrNull { "slideMaster" in it }?.let { get(it) }
            val theme = master?.rels?.values?.firstOrNull { "theme" in it }?.let { get(it) }?.let { theme(it.x) } ?: Theme(emptyMap(), "", "")
            val clrMap = master?.x?.kid("clrMap")?.attrs.orEmpty() + (slide.x.path("clrMapOvr", "overrideClrMapping")?.attrs.orEmpty())
            val c = Ctx(z, theme, clrMap, defaults, pictures)
            try { page(c, w, h, slide, layout, master) } catch (e: Exception) { Draw.Page(w, h, emptyList()) }
        }
    }

    private fun part(z: ZipFile, path: String): Part? {
        val e = z.getEntry(path) ?: return null
        val x = z.getInputStream(e).use { X.parse(it) }
        val dir = path.substringBeforeLast('/')
        val relsPath = "$dir/_rels/${path.substringAfterLast('/')}.rels"
        val rels = HashMap<String, String>()
        z.getEntry(relsPath)?.let { re ->
            for (r in z.getInputStream(re).use { X.parse(it) }.all("Relationship")) {
                if (r.a("TargetMode") == "External") continue
                rels[r.a("Id") ?: continue] = OfficeReader.resolve(dir, r.a("Target") ?: continue)
            }
        }
        return Part(path, x, rels)
    }

    private fun theme(x: X): Theme {
        val colors = HashMap<String, Int>()
        x.path("themeElements", "clrScheme")?.kids?.forEach { k ->
            val v = k.kid("srgbClr")?.a("val") ?: k.kid("sysClr")?.a("lastClr")
            v?.let { hex -> parseHex(hex)?.let { colors[k.name] = it } }
        }
        val fonts = x.path("themeElements", "fontScheme")
        return Theme(colors, fonts?.path("majorFont", "latin")?.a("typeface").orEmpty(), fonts?.path("minorFont", "latin")?.a("typeface").orEmpty())
    }

    private fun parseHex(h: String): Int? = h.takeIf { it.length == 6 }?.toLongOrNull(16)?.let { (0xFF000000 or it).toInt() }

    // ------------------------------------------------------------ colours

    private val PRESET = mapOf("black" to Color.BLACK, "white" to Color.WHITE, "red" to Color.RED, "blue" to Color.BLUE, "green" to 0xFF008000.toInt(),
        "yellow" to Color.YELLOW, "gray" to Color.GRAY, "grey" to Color.GRAY, "darkBlue" to 0xFF00008B.toInt(), "darkRed" to 0xFF8B0000.toInt())

    /** The colour inside [holder] (solidFill, a gradient's first stop, or a style reference), or null for none. */
    private fun color(c: Ctx, holder: X?, ph: Int? = null): Int? {
        holder ?: return null
        val x = holder.kids.firstOrNull { it.name in setOf("srgbClr", "schemeClr", "sysClr", "prstClr", "scrgbClr", "hslClr") } ?: return null
        var col = when (x.name) {
            "srgbClr" -> parseHex(x.a("val").orEmpty())
            "sysClr" -> parseHex(x.a("lastClr").orEmpty()) ?: if (x.a("val") == "window") Color.WHITE else Color.BLACK
            "prstClr" -> PRESET[x.a("val")]
            "schemeClr" -> x.a("val")?.let { v -> if (v == "phClr") ph else c.theme.colors[c.clrMap[v] ?: v] ?: c.theme.colors[v] }
            else -> null
        } ?: return null
        for (m in x.kids) {
            val v = (m.int("val") ?: continue) / 100000f
            col = when (m.name) {
                "lumMod" -> hsl(col) { it[2] = (it[2] * v).coerceIn(0f, 1f) }
                "lumOff" -> hsl(col) { it[2] = (it[2] + v).coerceIn(0f, 1f) }
                "tint" -> mix(col, Color.WHITE, 1f - v)
                "shade" -> mix(col, Color.BLACK, 1f - v)
                "alpha" -> (col and 0x00FFFFFF) or ((v * 255).toInt().coerceIn(0, 255) shl 24)
                else -> col
            }
        }
        return col
    }

    private fun hsl(c: Int, f: (FloatArray) -> Unit): Int {
        val h = FloatArray(3); androidx.core.graphics.ColorUtils.colorToHSL(c, h); f(h)
        return (androidx.core.graphics.ColorUtils.HSLToColor(h) and 0x00FFFFFF) or (c and 0xFF000000.toInt())
    }

    private fun mix(a: Int, b: Int, t: Float): Int = androidx.core.graphics.ColorUtils.blendARGB(a, b, t)

    /** A fill from spPr / bgPr: solid, gradient (its first colour), none (transparent) or unknown (null). */
    private fun fill(c: Ctx, sp: X?): Int? = when {
        sp == null -> null
        sp.kid("noFill") != null -> Color.TRANSPARENT
        sp.kid("solidFill") != null -> color(c, sp.kid("solidFill"))
        sp.kid("gradFill") != null -> color(c, sp.path("gradFill", "gsLst")?.kids?.firstOrNull())
        else -> null
    }

    // ------------------------------------------------------------ placeholders

    private class Ph(val type: String, val idx: String?)

    private fun ph(sp: X): Ph? = sp.kids.firstOrNull { it.name.startsWith("nv") }?.path("nvPr", "ph")?.let { Ph(it.a("type") ?: "body", it.a("idx")) }

    private fun kind(t: String) = when (t) { "ctrTitle", "title" -> "title"; "dt", "ftr", "sldNum", "hdr" -> t; else -> "body" }

    /** The layout's or master's shape for placeholder [p]: same index first, then same kind. */
    private fun find(part: Part?, p: Ph): X? {
        val shapes = part?.x?.path("cSld", "spTree")?.kids.orEmpty().filter { it.name == "sp" || it.name == "pic" }
        if (p.idx != null) shapes.firstOrNull { ph(it)?.idx == p.idx }?.let { return it }
        return shapes.firstOrNull { s -> ph(s)?.let { kind(it.type) == kind(p.type) } == true }
    }

    // ------------------------------------------------------------ a slide

    private fun page(c: Ctx, w: Float, h: Float, slide: Part, layout: Part?, master: Part?): Draw.Page {
        // background: the slide's, else the layout's, else the master's
        var bg: Int = Color.WHITE; var bgImg: ByteArray? = null
        for (p in listOfNotNull(slide, layout, master)) {
            val b = p.x.path("cSld", "bg") ?: continue
            val pr = b.kid("bgPr")
            val blip = pr?.path("blipFill", "blip")?.rel("embed")
            if (blip != null) { bgImg = bytes(c, p.rels[blip]); break }
            val col = fill(c, pr) ?: color(c, b.kid("bgRef"))
            if (col != null && col != Color.TRANSPARENT) { bg = col; break }
        }
        val items = ArrayList<Draw.Item>()
        val showMaster = slide.x.a("showMasterSp") != "0" && layout?.x?.a("showMasterSp") != "0"
        if (showMaster && master != null) tree(c, master, master.x.path("cSld", "spTree"), null, null, items, template = true)
        if (slide.x.a("showMasterSp") != "0" && layout != null) tree(c, layout, layout.x.path("cSld", "spTree"), null, master, items, template = true)
        tree(c, slide, slide.x.path("cSld", "spTree"), layout, master, items, template = false)
        return Draw.Page(w, h, items, bg, bgImg)
    }

    private fun bytes(c: Ctx, path: String?): ByteArray? = path?.let { p ->
        c.pictures.getOrPut(p) { c.z.getEntry(p)?.let { e -> c.z.getInputStream(e).use { it.readBytes() } } }
    }

    /** A group's child coordinates mapped into the slide's. */
    private class Xf(val ox: Float = 0f, val oy: Float = 0f, val sx: Float = 1f, val sy: Float = 1f, val cx: Float = 0f, val cy: Float = 0f) {
        fun map(r: RectF) = RectF(ox + (r.left - cx) * sx, oy + (r.top - cy) * sy, ox + (r.right - cx) * sx, oy + (r.bottom - cy) * sy)
    }

    private fun box(x: X?): RectF? {
        val off = x?.kid("off") ?: return null; val ext = x.kid("ext") ?: return null
        val l = (off.long("x") ?: 0) / EMU; val t = (off.long("y") ?: 0) / EMU
        return RectF(l, t, l + (ext.long("cx") ?: 0) / EMU, t + (ext.long("cy") ?: 0) / EMU)
    }

    private fun tree(c: Ctx, part: Part, tree: X?, layout: Part?, master: Part?, out: MutableList<Draw.Item>, template: Boolean, xf: Xf = Xf()) {
        for (k in tree?.kids.orEmpty()) try {
            when (k.name) {
                "sp", "cxnSp" -> shape(c, part, k, layout, master, out, template, xf)
                "pic" -> {
                    if (template && ph(k) != null) continue
                    val r = box(k.path("spPr", "xfrm")) ?: ph(k)?.let { p -> box(find(layout, p)?.path("spPr", "xfrm")) ?: box(find(master, p)?.path("spPr", "xfrm")) } ?: continue
                    val b = bytes(c, k.path("blipFill", "blip")?.rel("embed")?.let { part.rels[it] }) ?: continue
                    out.add(Draw.Picture(xf.map(r), b, (k.path("spPr", "xfrm")?.int("rot") ?: 0) / 60000f))
                }
                "grpSp" -> {
                    val g = k.path("grpSpPr", "xfrm")
                    val r = box(g); val ch = g?.kid("chOff"); val ce = g?.kid("chExt")
                    val inner = if (r != null && ch != null && ce != null && (ce.long("cx") ?: 0) > 0 && (ce.long("cy") ?: 0) > 0) {
                        val m = xf.map(r)
                        Xf(m.left, m.top, m.width() / ((ce.long("cx") ?: 1) / EMU), m.height() / ((ce.long("cy") ?: 1) / EMU), (ch.long("x") ?: 0) / EMU, (ch.long("y") ?: 0) / EMU)
                    } else xf
                    tree(c, part, k, layout, master, out, template, inner)
                }
                "graphicFrame" -> table(c, k, xf)?.let { out.add(it) }
                "AlternateContent" -> tree(c, part, k.kid("Fallback") ?: k.kid("Choice"), layout, master, out, template, xf)
            }
        } catch (_: Exception) { /* one odd shape never loses the slide */ }
    }

    private fun shape(c: Ctx, part: Part, sp: X, layout: Part?, master: Part?, out: MutableList<Draw.Item>, template: Boolean, xf: Xf) {
        val p = ph(sp)
        // a layout's or master's placeholders are prompts ("Click to edit…"), not content
        if (template && p != null) return
        // a placeholder left empty on the slide shows nothing (PowerPoint shows its prompt only while editing)
        if (p != null && sp.kid("txBody")?.deep("t")?.none { it.text.isNotEmpty() } != false && sp.path("spPr", "blipFill") == null && p.type !in setOf("pic")) return
        val lay = p?.let { find(layout, it) }
        val mas = p?.let { find(master, it) }
        val xfrm = sp.path("spPr", "xfrm")
        val r = box(xfrm) ?: box(lay?.path("spPr", "xfrm")) ?: box(mas?.path("spPr", "xfrm")) ?: return
        val rot = (xfrm?.int("rot") ?: 0) / 60000f
        val geom = sp.path("spPr", "prstGeom")?.a("prst") ?: lay?.path("spPr", "prstGeom")?.a("prst")
        val style = sp.kid("style")
        val lineX = sp.path("spPr", "ln")
        val lineCol = when {
            lineX?.kid("noFill") != null -> null
            lineX?.kid("solidFill") != null -> color(c, lineX.kid("solidFill"))
            style?.kid("lnRef")?.int("idx")?.let { it > 0 } == true -> color(c, style.kid("lnRef"))
            else -> null
        }
        val lineW = (lineX?.long("w") ?: 12700L) / EMU
        if (sp.name == "cxnSp" || geom == "line" || geom?.startsWith("straightConnector") == true) {
            if (lineCol != null) out.add(Draw.Line(xf.map(r), lineCol, lineW, xfrm?.a("flipH") == "1", xfrm?.a("flipV") == "1"))
            return
        }
        val fillCol = fill(c, sp.kid("spPr")) ?: if (style?.kid("fillRef")?.int("idx")?.let { it > 0 } == true) color(c, style.kid("fillRef")) else null
        val body = sp.kid("txBody")
        val bodyPr = body?.kid("bodyPr"); val layBodyPr = lay?.path("txBody", "bodyPr"); val masBodyPr = mas?.path("txBody", "bodyPr")
        fun bp(a: String) = bodyPr?.a(a) ?: layBodyPr?.a(a) ?: masBodyPr?.a(a)
        val anchor = when (bp("anchor")) { "ctr" -> 'c'; "b" -> 'b'; else -> if (p != null && kind(p.type) == "title" && bodyPr?.a("anchor") == null && layBodyPr == null && masBodyPr == null) 'c' else 't' }
        val ins = RectF((bp("lIns")?.toFloatOrNull() ?: 91440f) / EMU, (bp("tIns")?.toFloatOrNull() ?: 45720f) / EMU,
            (bp("rIns")?.toFloatOrNull() ?: 91440f) / EMU, (bp("bIns")?.toFloatOrNull() ?: 45720f) / EMU)
        val fontScale = (bodyPr?.kid("normAutofit")?.int("fontScale") ?: 100000) / 100000f
        // the text style chain for each level: this shape, the layout's and master's placeholder, the master's text styles
        val masterStyle = master?.x?.path("txStyles", when { p == null -> "otherStyle"; kind(p.type) == "title" -> "titleStyle"; kind(p.type) == "body" -> "bodyStyle"; else -> "otherStyle" })
        val chain = listOfNotNull(body?.kid("lstStyle"), lay?.path("txBody", "lstStyle"), mas?.path("txBody", "lstStyle"),
            if (p != null) masterStyle else null, if (p == null) c.defaults else null)
        val styleColor = style?.kid("fontRef")?.let { color(c, it) }
        val paras = body?.all("p").orEmpty().map { para(c, it, chain, p, styleColor) }
        val trimmed = paras.dropLastWhile { it.text.isBlank() && it.bullet.isEmpty() }
        out.add(Draw.TextBox(xf.map(r), trimmed, fillCol?.takeIf { it != Color.TRANSPARENT }, lineCol, lineW, anchor, ins,
            geom == "ellipse", fontScale, rot, bodyPr?.a("wrap") != "none"))
    }

    /** A level property from the paragraph itself, then the chain of styles (lvl1pPr … lvl9pPr). */
    private fun lvl(chain: List<X>, level: Int): List<X> = chain.mapNotNull { it.kid("lvl${level + 1}pPr") }

    private fun para(c: Ctx, p: X, chain: List<X>, ph: Ph?, styleColor: Int?): Draw.Para {
        val pPr = p.kid("pPr")
        val level = pPr?.int("lvl") ?: 0
        val levels = listOfNotNull(pPr) + lvl(chain, level)
        fun pa(a: String) = levels.firstNotNullOfOrNull { it.a(a) }
        fun defR(a: String) = levels.firstNotNullOfOrNull { it.kid("defRPr")?.a(a) }
        // the shape's own styles first, then its theme style (white text on a filled shape), then the deck's defaults
        val own = levels.filter { it !== c.defaults?.kid("lvl${level + 1}pPr") }
        val defColor = own.firstNotNullOfOrNull { it.kid("defRPr")?.kid("solidFill") }?.let { color(c, it) } ?: styleColor
            ?: levels.firstNotNullOfOrNull { it.kid("defRPr")?.kid("solidFill") }?.let { color(c, it) }
            ?: c.theme.colors[c.clrMap["tx1"] ?: "dk1"] ?: Color.BLACK
        val defFont = levels.firstNotNullOfOrNull { it.path("defRPr", "latin")?.a("typeface") }
        val isTitle = ph != null && kind(ph.type) == "title"
        fun font(f: String?) = when (f) { null, "+mn-lt" -> c.theme.minor; "+mj-lt" -> c.theme.major; else -> f }.let { if (isTitle && f == null) c.theme.major else it }
        val defSize = (defR("sz")?.toFloatOrNull() ?: (if (isTitle) 4400f else 1800f)) / 100f
        val runs = ArrayList<Draw.Run>()
        for (k in p.kids) when (k.name) {
            "r", "fld" -> {
                val rPr = k.kid("rPr")
                val t = k.kid("t")?.text?.toString().orEmpty()
                runs.add(Draw.Run(t, (rPr?.a("sz")?.toFloatOrNull()?.div(100f)) ?: defSize,
                    (rPr?.a("b") ?: defR("b")) == "1", (rPr?.a("i") ?: defR("i")) == "1", (rPr?.a("u") ?: defR("u"))?.let { it != "none" } == true,
                    (rPr?.a("strike") ?: "noStrike") != "noStrike", rPr?.kid("solidFill")?.let { color(c, it) } ?: defColor,
                    font(rPr?.path("latin")?.a("typeface") ?: defFont)))
            }
            "br" -> runs.add(Draw.Run("\n", runs.lastOrNull()?.sizePt ?: defSize))
        }
        if (runs.isEmpty()) runs.add(Draw.Run("", p.path("endParaRPr")?.a("sz")?.toFloatOrNull()?.div(100f) ?: defSize, color = defColor))
        val align = when (pa("algn")) { "ctr" -> Layout.Alignment.ALIGN_CENTER; "r" -> Layout.Alignment.ALIGN_OPPOSITE; else -> Layout.Alignment.ALIGN_NORMAL }
        // bullets: the paragraph's own, else the style chain's (body placeholders have them by default)
        val bullet = when {
            levels.any { it.kid("buNone") != null } && levels.indexOfFirst { it.kid("buNone") != null } <= levels.indexOfFirst { it.kid("buChar") != null || it.kid("buAutoNum") != null }.let { if (it < 0) Int.MAX_VALUE else it } -> ""
            runs.all { it.text.isBlank() } -> ""
            else -> levels.firstNotNullOfOrNull { it.kid("buChar")?.a("char") }?.let { if (it in setOf("§", "Ø", "ü", "n", "q", "l", "Ÿ")) "•" else it }
                ?: if (levels.any { it.kid("buAutoNum") != null }) "•" else ""
        }
        val marL = (pa("marL")?.toFloatOrNull() ?: 0f) / EMU
        val indent = (pa("indent")?.toFloatOrNull() ?: 0f) / EMU
        val spcBef = levels.firstNotNullOfOrNull { it.path("spcBef", "spcPts")?.a("val")?.toFloatOrNull() }?.div(100f) ?: 0f
        val lnSpc = levels.firstNotNullOfOrNull { it.path("lnSpc", "spcPct")?.a("val")?.toFloatOrNull() }?.div(100000f) ?: 1f
        return Draw.Para(runs, align, marL, indent, bullet, spcBef, 0f, lnSpc.coerceIn(0.7f, 2.5f))
    }

    private fun table(c: Ctx, frame: X, xf: Xf): Draw.Table? {
        val tbl = frame.deep("tbl").firstOrNull() ?: return null
        val r = box(frame.kid("xfrm")) ?: return null
        val cols = tbl.path("tblGrid")?.all("gridCol").orEmpty().map { (it.long("w") ?: 0) / EMU }
        val rows = tbl.all("tr")
        val heights = rows.map { (it.long("h") ?: 0) / EMU }
        // the usual table style: a header row in the accent colour with white bold text, banded rows in its tints
        val pr = tbl.kid("tblPr")
        val accent = c.theme.colors["accent1"] ?: 0xFF4472C4.toInt()
        val styled = pr?.kid("tableStyleId") != null || pr?.a("firstRow") == "1"
        val cells = rows.mapIndexed { ri, tr ->
            val header = styled && pr?.a("firstRow") == "1" && ri == 0
            val band = if (styled && pr?.a("bandRow") == "1" && !header) mix(accent, Color.WHITE, if ((ri - (if (pr.a("firstRow") == "1") 1 else 0)) % 2 == 0) 0.8f else 0.9f) else null
            tr.all("tc").map { tc ->
                val paras = tc.kid("txBody")?.all("p").orEmpty().map { para(c, it, listOfNotNull(tc.path("txBody", "lstStyle"), c.defaults), null, if (header) Color.WHITE else null) }
                    .map { p0 -> if (header) Draw.Para(p0.runs.map { r -> Draw.Run(r.text, r.sizePt, true, r.italic, r.underline, r.strike, if (r.color == Color.BLACK || r.color == c.theme.colors["dk1"]) Color.WHITE else r.color, r.font) }, p0.align) else p0 }
                val own = fill(c, tc.kid("tcPr"))?.takeIf { it != Color.TRANSPARENT }
                Draw.TextBox(RectF(), paras, own ?: if (header) accent else band, anchor = when (tc.kid("tcPr")?.a("anchor")) { "ctr" -> 'c'; "b" -> 'b'; else -> 't' })
            }
        }
        val m = xf.map(r)
        val sx = if (cols.sum() > 0) m.width() / cols.sum() else 1f
        return Draw.Table(m, cols.map { it * sx }, heights.map { maxOf(it, 14f) }, cells)
    }
}
