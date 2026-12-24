import app.frame.color.*
import org.junit.*
import org.junit.Assert.*
import java.util.Random

class GraphTest {
    private fun List<Node>.told() = joinToString(" ") { n -> n.id + (if (n.tool == Tool.PARALLEL) "+" else if (n.tool == Tool.LAYER) "=" else "") + "(" + n.inputs.joinToString(",") + ")" }
    /** Whatever is done to a graph, every node comes after its inputs, and all of them lead to the last one. */
    private fun fine(l: List<Node>, what: String) {
        val seen = hashSetOf(Node.START)
        for (n in l) { assertTrue("$what: ${l.told()}", seen.containsAll(n.inputs) && n.inputs.isNotEmpty() && seen.add(n.id) && (n.outside == null || n.outside in seen)); assertTrue("$what: ${l.told()}", if (n.mixer) n.inputs.size > 1 else n.inputs.size == 1) }
        assertTrue("$what leaves a node hanging: ${l.told()}", l.dropLast(1).all { n -> l.any { n.id in it.inputs } }); assertTrue(what, l.any { !it.mixer })
        assertEquals("$what puts two nodes in one place: ${l.told()} ${l.places()}", l.size, l.places().values.toSet().size)
    }

    @Test fun buildsLikeAnEditorOnAComputer() {
        val a = serial(Grade())
        val ab = a.after("1", Node("2")); assertEquals("1() 2(1)", ab.told())
        assertEquals("3() 1(3) 2(1)", ab.before("1", Node("3")).told()); assertEquals("3() 1(3) 2(1)", ab.after(Node.START, Node("3")).told())
        val p = ab.beside("2", Node("3"), Tool.PARALLEL); assertEquals("1() 2(1) 3(1) 4+(2,3)", p.told()); assertEquals("1() 2(1) 3(1) 5(1) 4+(2,3,5)", p.beside("3", Node("5"), Tool.PARALLEL).told())
        assertEquals("1", p.sourceOf()["4"]); assertEquals("1() 2(1) 3(1) 4+(2,3) 5(4)", p.after("4", Node("5")).told()); assertEquals("1() 2(1) 5(2) 3(1) 4+(5,3)", p.after("2", Node("5")).told())
        assertEquals("a branch goes with its only node", "1() 2(1)", p.without("3").told()); assertEquals("1() 3(1)", p.without("2").told()); assertEquals("2() 3() 4+(2,3)", p.without("1").told())
        assertEquals("1()", a.without("1").told()); assertEquals("2()", ab.without("1").told()); assertEquals("1()", ab.without("2").told())
        val o = ab.after("1", Node("9", outside = "1")); assertEquals("1() 9(1) 2(9)", o.told()); assertNull(o.without("1").node("9")!!.outside)
        assertEquals(mapOf("1" to (0 to 0), "2" to (1 to 0), "3" to (1 to 1), "4" to (2 to 0)), p.places())
        assertEquals("1() 2(1) 3(1) 4+(2,3) 5(4) 6(5)", p.append(serial(Grade(exposure = 1f), Grade())).told()); assertEquals("an empty grade does not stay in front", "1()", a.append(serial(Grade(exposure = 1f))).told())
    }

    @Test fun staysSoundThroughAnything() {
        for (seed in 0 until 300L) { val r = Random(seed); var l = serial(Grade())
            repeat(25) { val id = l.filter { !it.mixer }.let { it[r.nextInt(it.size)].id }; val any = l[r.nextInt(l.size)].id; val n = Node(l.free())
                val (w, m) = when (r.nextInt(8)) { 0 -> "after $any" to l.after(any, n); 1 -> "before $id" to l.before(id, n); 2 -> "parallel $id" to l.beside(id, n, Tool.PARALLEL); 3 -> "layer $id" to l.beside(id, n, Tool.LAYER)
                    4 -> "outside $id" to l.after(id, n.copy(outside = id)); 5 -> "append" to (if (l.size < 12) l.append(l) else l); else -> "delete $id" to l.without(id) }
                fine(m, "seed $seed, $w on ${l.told()}"); l = m }
            fine(chain("pre" to l, "" to l, "all" to l), "chain") }
    }

    @Test fun valuesMoveBetweenKeys() {
        val a = Anim(listOf(Key(0, listOf(0f, 10f)), Key(1000, listOf(1f, 20f))))
        assertEquals(listOf(.25f, 12.5f), a.at(250)); assertEquals(listOf(0f, 10f), a.at(-5)); assertEquals(listOf(1f, 20f), a.at(5000))
        for (e in listOf(Ease.SMOOTH, Ease.IN, Ease.OUT, Ease(.1f, .9f, .2f, 1f))) { var last = 0f; for (i in 0..100) { val v = e.at(i / 100f); assertTrue("$e", v >= last - 1e-4f); last = v }; assertEquals(0f, e.at(0f), 1e-3f); assertEquals(1f, e.at(1f), 1e-3f) }
        assertEquals(.5f, Ease.SMOOTH.at(.5f), 1e-3f); assertTrue(Ease.SMOOTH.at(.2f) < .1f); assertTrue(Ease.IN.at(.3f) < .15f && Ease.OUT.at(.3f) > .4f)
        // Reference from the definition: x(u) = 3(.25)u(1-u)^2 + 3(.25)u^2(1-u) + u^3 at u = .5 is .3125, where y(u) = 3(.1)(.125) + 3(1)(.125) + .125 = .5375.
        assertEquals(.5375f, Ease(.25f, .1f, .25f, 1f).at(.3125f), 1e-3f)
        val h = Anim(listOf(Key(0, listOf(0f), Ease.HOLD), Key(1000, listOf(1f)))); assertEquals(0f, h.at(999)[0]); assertEquals(1f, h.at(1000)[0])
        assertEquals(a, Anim.fromJson(org.json.JSONArray(a.toJson().toString()))); assertNull(Anim(listOf(Key(1, listOf(1f)))).without(1)); assertEquals(listOf(0L, 500, 1000), a.with(500, listOf(3f, 3f)).keys.map { it.us })
    }

    @Test fun controlsMakeKeyframes() {
        val g = Grade(exposure = 1f, layers = listOf(Layer(cx = .1f), Layer(cx = .2f)))
        assertEquals("without keys nothing changes over time", Node("1", g), Node("1").changed(g, 500))
        var n = Node("1", g).keyed(0); assertEquals(listOf(0L), n.times); assertEquals(g, n.gradeAt(777))
        n = n.changed(g.copy(exposure = 3f, saturation = 1.5f, layers = listOf(g.layers[0].copy(cx = .5f), g.layers[1])), 1000, true); assertEquals(listOf(0L, 1000L), n.times)
        assertEquals(2f, n.gradeAt(500).exposure, 1e-5f); assertEquals(1.25f, n.gradeAt(500).saturation, 1e-5f); assertEquals(.3f, n.gradeAt(500).layers[0].cx, 1e-5f); assertEquals(.2f, n.gradeAt(500).layers[1].cx, 1e-5f)
        // A mask that goes takes its keys along, and the next one keeps its own.
        val m = n.changed(n.gradeAt(500).let { it.copy(layers = it.layers.drop(1)) }, 500, true); assertEquals(1, m.gradeAt(0).layers.size); assertEquals(.2f, m.gradeAt(1000).layers[0].cx, 1e-5f); assertFalse("mask1" in m.keys)
        // A mask added later starts to move from what it was.
        val more = m.changed(m.gradeAt(500).let { it.copy(layers = it.layers + Layer(cx = .4f)) }, 500, true).let { x -> x.changed(x.gradeAt(1000).let { q -> q.copy(layers = listOf(q.layers[0], q.layers[1].copy(cx = .8f))) }, 1000, true) }
        assertEquals(.6f, more.gradeAt(750).layers[1].cx, 1e-4f)
        assertEquals(n.gradeAt(500), n.at(500).grade); assertTrue(n.at(500).keys.isEmpty())
        val one = n.unkeyed(1000); assertEquals(1f, one.gradeAt(1000).exposure); val none = one.unkeyed(0); assertTrue(none.keys.isEmpty()); assertEquals(g, none.grade)
        assertEquals(1f, n.eased(0, Ease.HOLD).gradeAt(999).exposure)
        for (p in Param.all) { val v = p.get(g); if (v.isNotEmpty()) assertEquals(p.name, g, p.set(g, v)) }
        assertEquals("every setting can have keys", Grade::class.java.declaredFields.count { !java.lang.reflect.Modifier.isStatic(it.modifiers) } - 4 + 7 + Layer.MAX, Param.all.count { !it.rare })
        // Of the later tools only the switch "Keep the light" has no keys. Those at rest get none, which keeps projects small.
        assertEquals(More::class.java.declaredFields.count { !java.lang.reflect.Modifier.isStatic(it.modifiers) } - 4 + 3 + 7 + 2, Param.all.count { it.rare }); assertTrue(Node("1").keyed(0).keys.keys.none { Param[it]!!.rare })
        val q = Node("1", Grade(more = More(boost = .2f))).keyed(0); assertTrue("boost" in q.keys); val w = q.changed(q.gradeAt(1000).let { it.copy(more = it.more.copy(blur = 1f)) }, 1000, true); assertEquals(.5f, w.gradeAt(500).more.blur, 1e-5f); assertEquals(.2f, w.gradeAt(500).more.boost, 1e-5f)
    }

    @Test fun nodesKnowTheirColorSpace() {
        val l = serial(Grade(), Grade(), Grade()).change("2") { it.copy(tool = Tool.SPACE, from = Log.SLOG3_CINE, to = Log.LOGC4) }
        fun r(l: List<Node>, w: Log? = Log.SLOG3_CINE) = Recipe(l, Footage(Log.VLOG), working = w)
        assertEquals(listOf(Log.SLOG3_CINE, Log.SLOG3_CINE, Log.LOGC4, Log.LOGC4), r(l).let { x -> l.map { x.spaces[it.id] } + x.end }); assertEquals(Log.SLOG3_CINE, r(l.change("2") { it.copy(on = false) }).end)
        assertEquals(Log.VLOG, r(l, null).start); assertEquals(Log.LOGC3, r(serial(Grade()), Log.LOGC3).end)
    }
}
