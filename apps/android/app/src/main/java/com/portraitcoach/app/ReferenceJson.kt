package com.portraitcoach.app

import org.json.JSONArray
import org.json.JSONObject

/** Pure JSON codec shared by the applied reference and the pending review snapshot. */
internal object ReferenceJson {
    fun encode(reference: ImportedReference): JSONObject {
        val joints = JSONObject()
        reference.shape.joints.forEach { (joint, point) ->
            joints.put(joint.name, JSONObject().put("x", point.x).put("y", point.y))
        }
        val scenery = JSONArray()
        reference.scenery.forEach { line ->
            val points = JSONArray()
            line.points.forEach { points.put(JSONObject().put("x", it.x).put("y", it.y)) }
            scenery.put(JSONObject().put("depth", line.depth.name).put("points", points))
        }
        val person = JSONArray()
        reference.personLines.forEach { line ->
            val points = JSONArray()
            line.points.forEach { points.put(JSONObject().put("x", it.x).put("y", it.y)) }
            person.put(JSONObject().put("closed", line.closed).put("detail", line.detail).put("points", points))
        }
        val attribution = JSONObject()
            .put("origin", reference.attribution.origin.name)
            .put("platform", reference.attribution.platform)
            .put("author", reference.attribution.author)
            .put("title", reference.attribution.title)
            .put("source_url", reference.attribution.sourceUrl)
            .put("album_position", reference.attribution.albumPosition)
        return JSONObject().put("version", 5).put("ai_generated", reference.aiGenerated).put("aspect", reference.aspectRatio)
            .put("joints", joints).put("scenery", scenery).put("person", person).put("attribution", attribution)
    }

    fun decode(data: JSONObject): ImportedReference {
        require(data.getInt("version") in 1..5)
        val points = data.getJSONObject("joints")
        val joints = points.keys().asSequence().associate { key ->
            val point = points.getJSONObject(key)
            Joint.valueOf(key) to GuidePoint(point.getDouble("x").toFloat(), point.getDouble("y").toFloat())
        }
        val lines = data.optJSONArray("scenery") ?: JSONArray()
        val scenery = (0 until lines.length()).map { index ->
            val line = lines.getJSONObject(index)
            val coords = line.getJSONArray("points")
            SceneLine((0 until coords.length()).map { i ->
                val p = coords.getJSONObject(i)
                GuidePoint(p.getDouble("x").toFloat(), p.getDouble("y").toFloat())
            }, SceneDepth.valueOf(line.getString("depth")))
        }
        val person = data.optJSONArray("person") ?: JSONArray()
        val personLines = (0 until person.length()).map { index ->
            val line = person.getJSONObject(index)
            val coords = line.getJSONArray("points")
            PersonLine((0 until coords.length()).map { i ->
                val p = coords.getJSONObject(i)
                GuidePoint(p.getDouble("x").toFloat(), p.getDouble("y").toFloat())
            }, line.getBoolean("closed"), line.getBoolean("detail"))
        }
        val aiGenerated = data.optBoolean("ai_generated")
        val attr = data.optJSONObject("attribution")
        val attribution = if (attr != null) {
            ReferenceAttribution(
                origin = runCatching { ReferenceOrigin.valueOf(attr.optString("origin")) }.getOrDefault(ReferenceOrigin.LOCAL_IMPORT),
                platform = attr.optString("platform").takeUnless { it.isBlank() || it == "null" },
                author = attr.optString("author").cleanAuthor(),
                title = attr.optString("title").takeUnless { it.isBlank() || it == "null" },
                albumPosition = attr.optInt("album_position", -1).takeIf { it >= 0 },
                sourceUrl = attr.optString("source_url").takeUnless { it.isBlank() || it == "null" },
            )
        } else ReferenceAttribution.localImport()
        return ImportedReference(PoseShape(joints), data.getDouble("aspect").toFloat(), scenery,
            if (aiGenerated) personLines else personLines.filter { !it.detail }, aiGenerated, attribution)
    }
}

/** A rotation or process restart must not drop the pending candidate route or its manual draft. */
data class PendingReferenceReview(
    val uri: String,
    val reference: ImportedReference,
    val draft: ReferenceDraft = ReferenceDraft(),
)

internal object PendingReferenceJson {
    fun encode(uri: String, reference: ImportedReference, draft: ReferenceDraft = ReferenceDraft()): String =
        JSONObject().put("version", 2).put("uri", uri)
            .put("reference", ReferenceJson.encode(reference)).put("draft", draft.toJson()).toString()

    fun decode(raw: String): PendingReferenceReview {
        val data = JSONObject(raw)
        val version = data.getInt("version")
        require(version in 1..2)
        return PendingReferenceReview(
            data.getString("uri"),
            ReferenceJson.decode(data.getJSONObject("reference")),
            if (version >= 2) ReferenceDraft.fromJson(data.getString("draft")) else ReferenceDraft(),
        )
    }
}

/** In-process handoff makes configuration recreation synchronous; the disk copy covers process death. */
internal object PendingReviewSession {
    private val reviewScope by lazy { kotlinx.coroutines.MainScope() }
    private var activeSketch: SketchJob<ReviewSketch>? = null
    fun sketch(): SketchJob<ReviewSketch> = activeSketch
        ?: SketchJob<ReviewSketch>(reviewScope).also { activeSketch = it }

    @Volatile var current: PendingReferenceReview? = null

    fun put(uri: String, reference: ImportedReference, draft: ReferenceDraft = ReferenceDraft()) {
        // New imports reuse the same preview file path. Compare the original reference
        // by identity so a different photo never inherits a previous generation.
        if (current?.reference !== reference || current?.uri != uri) {
            activeSketch?.reset()
            activeSketch = null
        }
        current = PendingReferenceReview(uri, reference, draft)
    }

    fun clear() {
        activeSketch?.reset()
        activeSketch = null
        current = null
    }
}
