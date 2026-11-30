package fr.frohub.weft.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NameRulesTest {
    private val phone = "a".repeat(32)
    private val pc = "b".repeat(32)
    private val tablet = "c".repeat(32)

    @Test fun packetLeavesOutTheRecipient() {
        val json = JSONObject(NameRules.packet(listOf(pc to "PC", tablet to "Tablet"), to = pc)!!.toString(Charsets.UTF_8))
        assertEquals("names", json.getString("type"))
        val names = json.getJSONArray("names")
        assertEquals(1, names.length())
        assertEquals(tablet, names.getJSONObject(0).getString("id"))
        assertEquals("Tablet", names.getJSONObject(0).getString("name"))
        assertNull(NameRules.packet(listOf(pc to "PC"), to = pc))
    }

    @Test fun parseKeepsOnlyValidNamesOfOtherMembers() {
        val json = JSONObject("""{"type":"names","names":[
            {"id":"${tablet.uppercase()}","name":"Tablet"},
            {"id":"$pc","name":"Not the sender"},
            {"id":"$phone","name":"Not me"},
            {"id":"abc","name":"Short id"},
            {"id":"${"d".repeat(32)}","name":""},
            {"id":"${"e".repeat(32)}","name":"Line\nbreak"},
            {"id":"${"f".repeat(32)}"},
            "not an object"
        ],"extra":1}""")
        assertEquals(listOf(tablet to "Tablet"), NameRules.parse(json, from = pc, local = phone))
        assertEquals(emptyList<Pair<String, String>>(), NameRules.parse(JSONObject("""{"type":"names"}"""), pc, phone))
    }
}
