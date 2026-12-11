package com.portraitcoach.app

import com.portraitcoach.app.reference.OutlineTemplate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验证 OutlineTemplate 与 docs/05 §3 的字段、坐标空间和往返一致性。 */
class OutlineTemplateTest {
    private val line = PersonLine(listOf(GuidePoint(.3f, .2f), GuidePoint(.5f, .15f), GuidePoint(.58f, .82f)))
    private val closed = PersonLine(listOf(GuidePoint(.1f, .1f), GuidePoint(.9f, .1f), GuidePoint(.9f, .9f)), closed = true)
    private val detail = PersonLine(listOf(GuidePoint(.4f, .5f), GuidePoint(.6f, .5f)), detail = true)

    private fun template(lines: List<PersonLine> = listOf(line)) =
        OutlineTemplate("ref_demo_01", 768, 1024, OutlineTemplate.Method.LOCAL_OUTLINE, lines)

    @Test fun usesContractCoordinateSpaceAndVersion() {
        val json = JSONObject(template().toJson())
        assertEquals(1, json.getInt("schema_version"))
        assertEquals("upright_crop_normalized", json.getString("coordinate_space"))
        assertEquals("local_outline", json.getString("method"))
        assertEquals("ref_demo_01", json.getString("reference_id"))
        assertEquals(768, json.getInt("source_width"))
        assertEquals(1024, json.getInt("source_height"))
    }

    @Test fun personLineFieldsMatchContractExample() {
        val first = JSONObject(template().toJson()).getJSONArray("person_lines").getJSONObject(0)
        assertFalse(first.getBoolean("closed"))
        assertFalse(first.getBoolean("detail"))
        val points = first.getJSONArray("points")
        assertEquals(3, points.length())
        assertEquals(.3, points.getJSONObject(0).getDouble("x"), 1e-6)
        assertEquals(.2, points.getJSONObject(0).getDouble("y"), 1e-6)
    }

    @Test fun roundTripPreservesGeometryAndFlags() {
        val original = template(listOf(line, closed, detail))
        val parsed = OutlineTemplate.parse(original.toJson())
        assertNotNull(parsed)
        assertEquals(original, parsed)
        assertTrue(parsed!!.personLines[1].closed)
        assertTrue(parsed.personLines[2].detail)
    }

    @Test fun cloudSketchMethodUsesWireName() {
        val cloud = template().copy(method = OutlineTemplate.Method.CLOUD_SKETCH)
        assertEquals("cloud_sketch", JSONObject(cloud.toJson()).getString("method"))
        assertEquals(OutlineTemplate.Method.CLOUD_SKETCH, OutlineTemplate.parse(cloud.toJson())!!.method)
    }

    @Test fun fromReferenceDropsLocalDetailLines() {
        val reference = ImportedReference(referenceShape(PracticeGuide()), .75f, personLines = listOf(line, detail))
        val built = OutlineTemplate.from(reference, "ref_1", 900, 1200)
        assertEquals(1, built.personLines.size)
        assertFalse(built.personLines.single().detail)
        assertEquals(900, built.sourceWidth)
    }

    @Test fun unknownSchemaVersionIsRejected() {
        val json = JSONObject(template().toJson()).put("schema_version", 2).toString()
        assertNull(OutlineTemplate.parse(json))
    }

    @Test fun otherCoordinateSpaceIsRejected() {
        val json = JSONObject(template().toJson()).put("coordinate_space", "buffer_pixels").toString()
        assertNull(OutlineTemplate.parse(json))
    }

    @Test fun unknownMethodIsRejected() {
        val json = JSONObject(template().toJson()).put("method", "magic_sketch").toString()
        assertNull(OutlineTemplate.parse(json))
    }

    @Test fun outOfRangePointIsRejected() {
        val json = JSONObject(template().toJson())
        val points = org.json.JSONArray()
            .put(JSONObject().put("x", 1.4).put("y", .5))
            .put(JSONObject().put("x", .5).put("y", .5))
        json.getJSONArray("person_lines").getJSONObject(0).put("points", points)
        assertNull(OutlineTemplate.parse(json.toString()))
    }

    @Test fun truncatedJsonReturnsNullInsteadOfThrowing() {
        assertNull(OutlineTemplate.parse("{\"schema_version\":1,"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun blankReferenceIdIsRejected() {
        template().copy(referenceId = " ")
    }

    @Test(expected = IllegalArgumentException::class)
    fun zeroDimensionIsRejected() {
        template().copy(sourceWidth = 0)
    }
}
