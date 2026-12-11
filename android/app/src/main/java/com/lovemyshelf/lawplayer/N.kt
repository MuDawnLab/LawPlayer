package com.lovemyshelf.lawplayer

import com.tom_roush.pdfbox.cos.COSName

/** PDF 이름들(PdfBox 판마다 상수가 달라서 직접 만들어 둬요). */
object N {
    private fun n(s: String): COSName = COSName.getPDFName(s)
    val TYPE = n("Type"); val SUBTYPE = n("Subtype"); val LENGTH = n("Length")
    val ROOT = n("Root"); val INFO = n("Info"); val ID = n("ID"); val SIZE = n("Size")
    val PAGES = n("Pages"); val KIDS = n("Kids"); val MEDIA_BOX = n("MediaBox"); val CROP_BOX = n("CropBox"); val ROTATE = n("Rotate")
    val ANNOTS = n("Annots"); val ANNOT = n("Annot"); val RECT = n("Rect"); val F = n("F"); val C = n("C"); val IC = n("IC")
    val CA = n("CA"); val ca = n("ca"); val BM = n("BM"); val IT = n("IT")
    val INKLIST = n("InkList"); val QUADPOINTS = n("QuadPoints"); val L = n("L"); val VERTICES = n("Vertices"); val CL = n("CL")
    val BS = n("BS"); val W = n("W"); val S = n("S"); val BORDER = n("Border")
    val CONTENTS = n("Contents"); val RC = n("RC"); val DA = n("DA"); val DS = n("DS")
    val NM = n("NM"); val M = n("M"); val CREATION_DATE = n("CreationDate"); val P = n("P"); val POPUP = n("Popup"); val PARENT = n("Parent"); val OPEN = n("Open")
    val IRT = n("IRT"); val NAME = n("Name"); val AP = n("AP"); val AS = n("AS"); val N_ = n("N")
    val RESOURCES = n("Resources"); val EXT_G_STATE = n("ExtGState"); val XOBJECT = n("XObject")
    val FORM = n("Form"); val FORM_TYPE = n("FormType"); val IMAGE = n("Image"); val BBOX = n("BBox"); val MATRIX = n("Matrix")
    val WIDTH = n("Width"); val HEIGHT = n("Height"); val COLORSPACE = n("ColorSpace"); val BPC = n("BitsPerComponent")
    val FILTER = n("Filter"); val SMASK = n("SMask"); val MASK = n("Mask"); val DECODE = n("Decode")
    val DCT = n("DCTDecode"); val FLATE = n("FlateDecode"); val RGB = n("DeviceRGB"); val GRAY = n("DeviceGray")
    val INK = n("Ink"); val FREETEXT = n("FreeText"); val TEXT = n("Text"); val STAMP = n("Stamp")
    val MULTIPLY = n("Multiply"); val NORMAL = n("Normal"); val COMMENT = n("Comment"); val IM0 = n("Im0"); val GS0 = n("GS0")
    val HIGHLIGHT = n("Highlight"); val UNDERLINE = n("Underline"); val T = n("T")
    val Q = n("Q")
    /** 글에 맞춰 너비가 늘어나는 글상자인지(이 앱만 읽는 값) */
    val LP_AUTOW = n("LPAutoW")
    fun name(s: String): COSName = n(s)
}
