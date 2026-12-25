package my.spectrum.notify

import android.graphics.Color
import android.graphics.RectF
import android.text.Layout
import org.apache.poi.ddf.EscherChildAnchorRecord
import org.apache.poi.ddf.EscherClientAnchorRecord
import org.apache.poi.ddf.EscherOptRecord
import org.apache.poi.ddf.EscherPropertyTypes
import org.apache.poi.ddf.EscherSimpleProperty
import org.apache.poi.ddf.EscherSpgrRecord
import org.apache.poi.hslf.usermodel.HSLFGroupShape
import org.apache.poi.hslf.usermodel.HSLFPictureShape
import org.apache.poi.hslf.usermodel.HSLFShape
import org.apache.poi.hslf.usermodel.HSLFSheet
import org.apache.poi.hslf.usermodel.HSLFSlideShow
import org.apache.poi.hslf.usermodel.HSLFTextParagraph
import org.apache.poi.hslf.usermodel.HSLFTextShape
import java.io.File

/**
 * PowerPoint 97-2003 slides drawn as slides (R10 page view). Apache POI's own positions and colours go through desktop
 * Java's drawing classes, which Android doesn't have, so they are read here from the file's records directly
 * (anchors in master units, 576 to the inch; colours stored blue-green-red).
 */
object HslfPages {
    private const val MASTER = 8f   // master units per point

    fun read(file: File): List<Draw.Page> = file.inputStream().use { s ->
        HSLFSlideShow(s).use { show ->
            val atom = show.documentRecord.documentAtom
            val w = atom.slideSizeX / MASTER; val h = atom.slideSizeY / MASTER
            // POI copies a picture's bytes each time it is asked: one copy for a logo on every slide
            val pictures = java.util.IdentityHashMap<org.apache.poi.hslf.usermodel.HSLFPictureData, ByteArray>()
            show.slides.map { slide ->
                val items = ArrayList<Draw.Item>()
                try {
                    if (slide.followMasterObjects) slide.masterSheet?.let { m -> for (sh in m.shapes) shape(sh, m, items, template = true, map = null, pictures = pictures) }
                } catch (_: Throwable) { }
                for (sh in slide.shapes) shape(sh, slide, items, template = false, map = null, pictures = pictures)
                Draw.Page(w, h, items, background(slide) ?: Color.WHITE)
            }
        }
    }

    private fun prop(sh: HSLFShape, t: EscherPropertyTypes): Int? = try {
        (sh.spContainer.getChildById(EscherOptRecord.RECORD_ID) as? EscherOptRecord)?.lookup<EscherSimpleProperty>(t)?.propertyValue
    } catch (_: Throwable) { null }

    /** An Office colour: low 3 bytes blue-green-red, or (high byte 8) a scheme colour of the sheet. */
    private fun color(v: Int, sheet: HSLFSheet): Int {
        val bgr = if ((v ushr 24) == 0x08) try { sheet.colorScheme.getColor(v and 0xFF) } catch (_: Throwable) { 0 } else v
        val r = bgr and 0xFF; val g = (bgr shr 8) and 0xFF; val b = (bgr shr 16) and 0xFF
        return Color.rgb(r, g, b)
    }

    private fun background(slide: HSLFSheet): Int? = try {
        val bg = slide.background ?: slide.masterSheet?.background
        bg?.let { b -> prop(b, EscherPropertyTypes.FILL__FILLCOLOR)?.let { color(it, slide) } }
    } catch (_: Throwable) { null }

    /** The shape's box in points: its own anchor, or a child anchor mapped through its group. */
    private fun anchor(sh: HSLFShape, map: ((RectF) -> RectF)?): RectF? {
        val c = sh.spContainer
        (c.getChildById(EscherChildAnchorRecord.RECORD_ID) as? EscherChildAnchorRecord)?.let { a ->
            val r = RectF(a.dx1.toFloat(), a.dy1.toFloat(), a.dx2.toFloat(), a.dy2.toFloat())
            return map?.invoke(r) ?: RectF(r.left / MASTER, r.top / MASTER, r.right / MASTER, r.bottom / MASTER)
        }
        (c.getChildById(EscherClientAnchorRecord.RECORD_ID) as? EscherClientAnchorRecord)?.let { a ->
            // PowerPoint keeps top, left, right, bottom in these four fields
            return RectF(a.col1 / MASTER, a.flag / MASTER, a.dx1 / MASTER, a.row1 / MASTER)
        }
        return null
    }

    private fun shape(sh: HSLFShape, sheet: HSLFSheet, out: MutableList<Draw.Item>, template: Boolean, map: ((RectF) -> RectF)?,
                      pictures: MutableMap<org.apache.poi.hslf.usermodel.HSLFPictureData, ByteArray>) {
        try {
            if (sh is HSLFGroupShape) {
                val outer = anchor(sh, map) ?: return
                val spgr = sh.spContainer.childContainers.firstOrNull()?.getChildById(EscherSpgrRecord.RECORD_ID) as? EscherSpgrRecord
                    ?: sh.spContainer.getChildById(EscherSpgrRecord.RECORD_ID) as? EscherSpgrRecord
                val inner: (RectF) -> RectF = if (spgr != null && spgr.rectX2 != spgr.rectX1 && spgr.rectY2 != spgr.rectY1) { r ->
                    val sx = outer.width() / (spgr.rectX2 - spgr.rectX1); val sy = outer.height() / (spgr.rectY2 - spgr.rectY1)
                    RectF(outer.left + (r.left - spgr.rectX1) * sx, outer.top + (r.top - spgr.rectY1) * sy, outer.left + (r.right - spgr.rectX1) * sx, outer.top + (r.bottom - spgr.rectY1) * sy)
                } else { r -> RectF(r.left / MASTER, r.top / MASTER, r.right / MASTER, r.bottom / MASTER) }
                for (k in sh.shapes) shape(k, sheet, out, template, inner, pictures)
                return
            }
            // a master's placeholders are prompts, not content
            if (template && (sh as? org.apache.poi.hslf.usermodel.HSLFSimpleShape)?.let { s -> try { s.placeholder != null } catch (_: Throwable) { false } } == true) return
            val r = anchor(sh, map) ?: return
            val rot = try { (sh as? org.apache.poi.hslf.usermodel.HSLFSimpleShape)?.rotation?.toFloat() ?: 0f } catch (_: Throwable) { 0f }
            if (sh is HSLFPictureShape) {
                sh.pictureData?.let { d -> out.add(Draw.Picture(r, pictures.getOrPut(d) { d.data }, rot)) }
                return
            }
            // fill and line from the shape's properties (a text box has none unless set)
            val fillFlags = prop(sh, EscherPropertyTypes.FILL__NOFILLHITTEST)
            val filled = fillFlags?.let { (it and 0x10) != 0 } ?: (prop(sh, EscherPropertyTypes.FILL__FILLCOLOR) != null && sh !is HSLFTextShape)
            val fill = if (filled) prop(sh, EscherPropertyTypes.FILL__FILLCOLOR)?.let { color(it, sheet) } ?: Color.WHITE else null
            val lineFlags = prop(sh, EscherPropertyTypes.LINESTYLE__NOLINEDRAWDASH)
            val lined = lineFlags?.let { (it and 0x08) != 0 } ?: false
            val line = if (lined) prop(sh, EscherPropertyTypes.LINESTYLE__COLOR)?.let { color(it, sheet) } ?: Color.BLACK else null
            val lineW = (prop(sh, EscherPropertyTypes.LINESTYLE__LINEWIDTH) ?: 9525) / 12700f
            val paras = if (sh is HSLFTextShape) text(sh, sheet) else emptyList()
            val anchorV = if (sh is HSLFTextShape) try {
                when (sh.verticalAlignment?.name) { "MIDDLE" -> 'c'; "BOTTOM" -> 'b'; else -> 't' }
            } catch (_: Throwable) { 't' } else 'c'
            val ellipse = try { sh.shapeType?.name?.contains("ELLIPSE") == true } catch (_: Throwable) { false }
            if (fill == null && line == null && paras.all { it.text.isBlank() }) return
            out.add(Draw.TextBox(r, paras, fill, line, lineW, anchorV, ellipse = ellipse, rotation = rot))
        } catch (_: Throwable) { /* one odd shape never loses the slide */ }
    }

    private fun text(sh: HSLFTextShape, sheet: HSLFSheet): List<Draw.Para> = sh.textParagraphs.map { p: HSLFTextParagraph ->
        val runs = p.textRuns.map { r ->
            val col = try {
                r.characterStyle?.findByName<org.apache.poi.hslf.model.textproperties.TextProp>("font.color")?.value?.let { v: Int ->
                    // text colours: a scheme index in the high byte when the low bytes are empty, else blue-green-red
                    if ((v and 0xFFFFFF) == 0 && (v ushr 24) in 0..7) color(sheet.colorScheme.getColor(v ushr 24), sheet) else color(v and 0xFFFFFF, sheet)
                }
            } catch (_: Throwable) { null } ?: Color.BLACK
            Draw.Run(r.rawText.replace('\u000B', '\n').replace("\r", ""), (try { r.fontSize } catch (_: Throwable) { null } ?: 18.0).toFloat(),
                try { r.isBold } catch (_: Throwable) { false }, try { r.isItalic } catch (_: Throwable) { false },
                try { r.isUnderlined } catch (_: Throwable) { false }, try { r.isStrikethrough } catch (_: Throwable) { false }, col,
                try { r.fontFamily.orEmpty() } catch (_: Throwable) { "" })
        }
        val align = try { when (p.textAlign?.name) { "CENTER" -> Layout.Alignment.ALIGN_CENTER; "RIGHT" -> Layout.Alignment.ALIGN_OPPOSITE; else -> Layout.Alignment.ALIGN_NORMAL } } catch (_: Throwable) { Layout.Alignment.ALIGN_NORMAL }
        val bullet = try { if (p.isBullet && runs.any { it.text.isNotBlank() }) (p.bulletChar?.toString()?.takeIf { it.isNotBlank() && it[0].code >= 0x20 && it[0] !in "§Øün" } ?: "•") else "" } catch (_: Throwable) { "" }
        val left = try { p.leftMargin?.toFloat() ?: 0f } catch (_: Throwable) { 0f }
        val ind = try { p.indent?.toFloat() ?: 0f } catch (_: Throwable) { 0f }
        Draw.Para(runs, align, left, ind - left, bullet)
    }
}
