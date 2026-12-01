package pt.ipleiria.museuvirtual.data

import org.json.JSONArray
import org.json.JSONObject

/* JSON da API (contrato v1) <-> DTOs. org.json vem com o Android: sem biblioteca nem plugin de serialização. */

private fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k)
private fun <T> JSONArray?.list(f: (JSONObject) -> T): List<T> = if (this == null) emptyList() else List(length()) { f(getJSONObject(it)) }
private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else List(length()) { getString(it) }

fun labelDto(j: JSONObject) = LabelDto(
    j.getString("name"),
    if (j.isNull("score")) null else j.getDouble("score").toFloat(),
    j.optString("source", "human"),
    j.str("modelVersion"),
    j.optBoolean("confirmed"),
)

fun photoDto(j: JSONObject) = PhotoDto(
    id = j.getString("id"),
    title = j.str("title"),
    description = j.str("description"),
    memory = j.str("memory"),
    takenAt = j.str("takenAt"),
    location = j.str("location"),
    width = j.getInt("width"),
    height = j.getInt("height"),
    mimeType = j.getString("mimeType"),
    fileUrl = j.getString("fileUrl"),
    thumbnailUrl = j.getString("thumbnailUrl"),
    labels = j.optJSONArray("labels").list(::labelDto),
    exhibitionIds = j.optJSONArray("exhibitionIds").strings(),
    version = j.getInt("version"),
    createdAt = j.getString("createdAt"),
    updatedAt = j.getString("updatedAt"),
)

fun exhibitionDto(j: JSONObject) = ExhibitionDto(
    id = j.getString("id"),
    name = j.getString("name"),
    description = j.str("description"),
    photos = j.optJSONArray("photos").list { ExhibitionPhotoDto(it.getString("photoId"), it.getInt("position")) },
    createdAt = j.getString("createdAt"),
    updatedAt = j.getString("updatedAt"),
)

fun photoDtos(text: String) = JSONArray(text).list(::photoDto)
fun exhibitionDtos(text: String) = JSONArray(text).list(::exhibitionDto)

/** PATCH /photos/{id}: só os campos não nulos; labels substitui a lista. */
fun PhotoUpdateDto.toJson() = JSONObject().apply {
    title?.let { put("title", it) }
    description?.let { put("description", it) }
    memory?.let { put("memory", it) }
    labels?.let { l ->
        put("labels", JSONArray(l.map { JSONObject().put("name", it.name).put("score", it.score ?: JSONObject.NULL).put("source", it.source).put("modelVersion", it.modelVersion ?: JSONObject.NULL).put("confirmed", it.confirmed) }))
    }
}
