package com.gipril.picturesong

/** Ready looks: they set the transitions, colours, frame and cards, and leave the pictures alone. */
object Templates {

    class T(
        val name: String, val open: String, val close: String, val palette: Int, val font: Int, val ink: Int,
        val trans: List<Int>, val filter: Int, val motion: Boolean, val frame: Int, val back: Int, val durMs: Int, val beat: Boolean, val anim: Int
    )

    private val GOLD = 0xFFF3CF6B.toInt()
    private const val WHITE = -1

    val ALL = listOf(
        T("عيد ميلاد", "كل سنة وأنت طيب", "عقبال ١٠٠ سنة", 1, 6, WHITE, listOf(5, 2, 1, 6), 5, true, 6, 0, 2800, false, 3),
        T("فرح", "ألف مبروك", "بالرفاء والبنين", 2, 5, GOLD, listOf(0, 8, 2), 3, true, 2, 0, 3500, false, 1),
        T("مولود جديد", "نوّرت الدنيا", "ربنا يحفظك", 6, 1, WHITE, listOf(0, 5, 3), 10, true, 7, 0, 3200, false, 2),
        T("سفر", "رحلتنا", "لحد الرحلة الجاية", 3, 2, WHITE, listOf(1, 3, 11, 2), 7, true, 0, 0, 2600, false, 4),
        T("رمضان", "رمضان كريم", "كل عام وأنتم بخير", 0, 7, GOLD, listOf(0, 7, 5), 3, true, 8, 0, 3500, false, 2),
        T("نجاح وتخرج", "مبروك النجاح", "عقبال الأعلى", 4, 0, GOLD, listOf(11, 1, 2), 0, true, 2, 0, 3000, false, 3),
        T("ذكريات", "أيام حلوة", "وتفضل الذكرى", 5, 4, WHITE, listOf(0, 8), 8, true, 3, 0, 4000, false, 1),
        T("سريع على الإيقاع", "", "", 7, 6, WHITE, listOf(6, 1, 9, 2, 12), 7, false, 0, 0, 1500, true, 0)
    )

    fun apply(p: Project, t: T) {
        p.clips.removeAll { it.auto }
        for ((i, c) in p.clips.withIndex()) {
            c.trans = t.trans[i % t.trans.size]
            c.filter = t.filter
            if (c.kind == Clip.IMAGE) { c.motion = t.motion; c.durMs = t.durMs }
        }
        p.transition = t.trans[0]
        p.frame = t.frame
        p.back = t.back
        p.beatSync = t.beat && p.song.isNotBlank()
        fun card(text: String) = Clip(
            kind = Clip.CARD, durMs = 3000, palette = t.palette, auto = true, text = text, font = t.font, ink = t.ink,
            textPos = 1, textStyle = 0, textAnim = t.anim, trans = 0
        )
        if (t.open.isNotBlank()) p.clips.add(0, card(t.open))
        if (t.close.isNotBlank()) p.clips.add(card(t.close))
    }
}
