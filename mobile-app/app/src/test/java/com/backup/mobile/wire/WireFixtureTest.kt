package com.backup.mobile.wire

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Runs the same shared fixtures as contracts/test/fixtures.test.ts. */
class WireFixtureTest {
    private val dir = File("../../test-fixtures/wire")

    private fun files(): List<File> =
        dir.listFiles { f -> f.extension == "json" }?.sortedBy { it.name }.orEmpty()

    @Test
    fun fixturesExistForEverySchema() {
        val schemas = files().map {
            Json.parseToJsonElement(it.readText()).jsonObject["schema"]!!.jsonPrimitive.content
        }.sorted()
        assertEquals(
            listOf("commitRequest", "digestResponse", "pairingRequest", "pairingRequestResponse", "receipt", "uploadStatus"),
            schemas,
        )
    }

    @Test
    fun validAccepted_invalidRejected() {
        assertTrue("no fixtures found at ${dir.absolutePath}", files().isNotEmpty())
        for (f in files()) {
            val root: JsonObject = Json.parseToJsonElement(f.readText()).jsonObject
            val schema = root["schema"]!!.jsonPrimitive.content
            for (c in root["valid"]!!.jsonArray.cases()) {
                try {
                    WireJson.decode(schema, c.second)
                } catch (e: Exception) {
                    fail("$schema should accept '${c.first}': ${e.message}")
                }
            }
            for (c in root["invalid"]!!.jsonArray.cases()) {
                try {
                    WireJson.decode(schema, c.second)
                    fail("$schema should reject '${c.first}'")
                } catch (e: IllegalArgumentException) {
                    // expected: serialization errors extend IllegalArgumentException
                }
            }
        }
    }

    private fun JsonArray.cases() = map {
        val o = it.jsonObject
        o["name"]!!.jsonPrimitive.content to o["value"]!!
    }
}
