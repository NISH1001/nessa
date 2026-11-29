package dev.nish.nessa.whisker

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * Whisker's REST API for Litter-Robot 5 / EVO. Mirrors pylitterbot robot/litterrobot5.py,
 * so a fix there can be copied here.
 */
class WhiskerApi(
    private val http: OkHttpClient,
    private val baseUrl: String = API_URL,
    private val userAgent: String,
    /** Called when Whisker refuses a token, so the next [idToken] call returns a renewed one. */
    private val invalidateToken: suspend () -> Unit = {},
    private val idToken: suspend () -> String,
) {
    suspend fun robots(): List<Robot> = decode(call("GET", "robots"))

    suspend fun robot(serial: String): Robot = decode(call("GET", "robots/$serial"))

    /** Changes settings; [body] is keyed by setting name, e.g. `sleepSchedules`. */
    suspend fun patchRobot(serial: String, body: JsonObject) {
        call("PATCH", "robots/$serial", body.toString().toByteArray().toRequestBody(JSON))
    }

    suspend fun command(serial: String, type: RobotCommand) {
        val body = buildJsonObject { put("type", type.name) }.toString()
        call("POST", "robots/$serial/commands", body.toByteArray().toRequestBody(JSON))
    }

    suspend fun activities(serial: String, limit: Int = 50, offset: Int = 0): List<Activity> =
        decode(call("GET", "robots/$serial/activities?limit=$limit&offset=$offset"))

    /** Where the pet profile service lives; changed only by tests. */
    internal var petUrl: String = PET_URL

    /**
     * The account's pets, from Whisker's separate pet profile service (pylitterbot pet.py, query_by_user).
     * The user id comes from the token itself, as in pylitterbot's session.get_user_id.
     */
    suspend fun pets(): List<Pet> {
        val userId = userIdOf(idToken()) ?: return emptyList()
        val body = buildJsonObject {
            put("query", PETS_QUERY)
            put("variables", buildJsonObject { put("userId", userId) })
        }.toString()
        val response = call("POST", "", body.toByteArray().toRequestBody(JSON), base = petUrl)
        return try {
            val pets = WhiskerJson.parseToJsonElement(response.second).jsonObject["data"]?.jsonObject?.get("getPetsByUser")
            if (pets == null || pets is JsonNull) emptyList() else WhiskerJson.decodeFromJsonElement(pets)
        } catch (e: SerializationException) {
            throw WhiskerException.Server(response.first, "UnexpectedBody")
        } catch (e: IllegalArgumentException) {
            throw WhiskerException.Server(response.first, "UnexpectedBody")
        }
    }

    private suspend fun call(method: String, path: String, body: RequestBody? = null, base: String = baseUrl): Pair<Int, String> {
        val first = send(method, path, body, idToken(), base)
        if (first.first !in REFUSED) return checked(first)
        // Whisker refused a token we thought was good (revoked, or the phone's clock is off).
        // Renew it and try once more. If the sign-in itself is dead, idToken() throws NeedsReconnect.
        invalidateToken()
        return checked(send(method, path, body, idToken(), base))
    }

    private fun checked(response: Pair<Int, String>): Pair<Int, String> =
        if (response.first in 200..299) response else throw WhiskerException.Server(response.first, null)

    private suspend fun send(method: String, path: String, body: RequestBody?, token: String, base: String): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(base.trimEnd('/') + "/" + path)
                .header("authorization", "Bearer $token")
                .header("User-Agent", userAgent)
                .method(method, body)
                .build()
            try {
                http.newCall(request).execute().use { it.code to it.body?.string().orEmpty() }
            } catch (e: IOException) {
                throw WhiskerException.Network(e)
            }
        }

    private inline fun <reified T> decode(response: Pair<Int, String>): T = try {
        WhiskerJson.decodeFromString<T>(response.second)
    } catch (e: SerializationException) {
        throw WhiskerException.Server(response.first, "UnexpectedBody")
    }

    companion object {
        const val API_URL = "https://ub.prod.iothings.site/"
        const val PET_URL = "https://pet-profile.iothings.site/graphql/"
        private const val PETS_QUERY =
            "query GetPetsByUser(\$userId: String!) { getPetsByUser(userId: \$userId) { petId name weight lastWeightReading isActive } }"

        /** The Whisker user id inside an id token (its "mid" claim), or null if the token isn't one. */
        fun userIdOf(idToken: String): String? = runCatching {
            val payload = java.util.Base64.getUrlDecoder().decode(idToken.split('.')[1])
            WhiskerJson.parseToJsonElement(String(payload)).jsonObject["mid"]?.jsonPrimitive?.content
        }.getOrNull()
        private val JSON = "application/json".toMediaType()
        private val REFUSED = setOf(401, 403)
    }
}
