package fr.frohub.weft.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * The `names` packet (docs/features.md, section 2): the names a member knows for the other
 * members, so a device learns the name of a member it never heard from.
 */
internal object NameRules {
    const val TYPE = "names"

    /** The packet for [to]: every name in [known] (device id hex to name) except its own; null if none. */
    fun packet(known: List<Pair<String, String>>, to: String): ByteArray? {
        val names = JSONArray()
        for ((id, name) in known) {
            if (id != to) names.put(JSONObject().put("id", id).put("name", name))
        }
        if (names.length() == 0) return null
        return JSONObject().put("type", TYPE).put("names", names).toString().toByteArray(Charsets.UTF_8)
    }

    /**
     * The names [json] gives, from [from] to [local]: a name for either of them, an id that is
     * not 32 hex characters, or a name that is not a valid Device name, is left out.
     */
    fun parse(json: JSONObject, from: String, local: String): List<Pair<String, String>> {
        if (json.optString("type") != TYPE) return emptyList()
        val names = json.optJSONArray("names") ?: return emptyList()
        return (0 until names.length()).mapNotNull { index ->
            val entry = names.opt(index) as? JSONObject ?: return@mapNotNull null
            val id = (entry.opt("id") as? String)?.lowercase() ?: return@mapNotNull null
            val name = entry.opt("name") as? String ?: return@mapNotNull null
            val valid = id.length == 32 && id.all { it in '0'..'9' || it in 'a'..'f' } &&
                id != from && id != local && deviceNameProblem(name) == null
            if (valid) id to name else null
        }
    }
}
