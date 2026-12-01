package dev.snh26.mesh.job

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI

/** Use case B: requests a phone without internet asks the mesh to perform via a phone that has it. */
@Serializable
sealed interface GatewayRequest {
    /** Current weather from Open-Meteo (free, no API key). */
    @Serializable @SerialName("weather")
    data class Weather(val latitude: Double, val longitude: Double, val place: String) : GatewayRequest

    /** "Is there internet, and how fast?" via Google's connectivity-check endpoint (HTTP 204). */
    @Serializable @SerialName("internet_check")
    data object InternetCheck : GatewayRequest
}

@Serializable
data class GatewayResponse(
    val ok: Boolean,
    val status: Int = 0,
    val body: String = "",
    /** Round trip of the HTTP request as measured on the gateway phone. */
    val ms: Long = 0,
    val error: String? = null,
)

/**
 * Security: a gateway phone must NOT become an open proxy for whoever is in the mesh. Requests are typed (no raw URLs on
 * the wire), URLs are built here, and only HTTPS to an allow-listed host is ever fetched. Responses are size-capped.
 */
object Gateway {
    val ALLOWED_HOSTS = setOf("api.open-meteo.com", "connectivitycheck.gstatic.com")
    const val MAX_BODY_CHARS = 16_384

    private val json = Json { classDiscriminator = "type" }

    fun encode(r: GatewayRequest): ByteArray = json.encodeToString(GatewayRequest.serializer(), r).encodeToByteArray()
    fun decode(b: ByteArray): GatewayRequest = json.decodeFromString(GatewayRequest.serializer(), b.decodeToString())
    fun encodeResponse(r: GatewayResponse): ByteArray = json.encodeToString(GatewayResponse.serializer(), r).encodeToByteArray()
    fun decodeResponse(b: ByteArray): GatewayResponse = json.decodeFromString(GatewayResponse.serializer(), b.decodeToString())

    fun job(id: String, requests: List<GatewayRequest>) = MeshJob(id, TaskKinds.FETCH, requests.map(::encode))

    /** @throws IllegalArgumentException for invalid parameters. */
    fun urlFor(r: GatewayRequest): String = when (r) {
        is GatewayRequest.Weather -> {
            require(r.latitude in -90.0..90.0 && r.longitude in -180.0..180.0) { "coordinates out of range" }
            "https://api.open-meteo.com/v1/forecast?latitude=${r.latitude}&longitude=${r.longitude}" +
                "&current=temperature_2m,relative_humidity_2m,wind_speed_10m,weather_code"
        }
        GatewayRequest.InternetCheck -> "https://connectivitycheck.gstatic.com/generate_204"
    }

    /** Exact host match over HTTPS, no user-info or odd ports (blocks tricks like https://allowed.com@evil.com). */
    fun isAllowed(url: String): Boolean = try {
        val u = URI(url)
        u.scheme == "https" && u.rawUserInfo == null && u.port == -1 && u.host in ALLOWED_HOSTS
    } catch (_: Exception) {
        false
    }

    /**
     * The FETCH task executor. [http] does the actual GET (HttpURLConnection on Android, a fake in tests) and returns
     * (status code, body); [clock] in ms.
     */
    fun executor(http: suspend (String) -> Pair<Int, String>, clock: () -> Long = { System.nanoTime() / 1_000_000 }) =
        TaskExecutor { input ->
            val response = try {
                val url = urlFor(decode(input))
                if (!isAllowed(url)) {
                    GatewayResponse(ok = false, error = "blocked: host not allow-listed")
                } else {
                    val t0 = clock()
                    val (status, body) = http(url)
                    GatewayResponse(ok = status in 200..299, status = status, body = body.take(MAX_BODY_CHARS), ms = clock() - t0)
                }
            } catch (e: Exception) {
                GatewayResponse(ok = false, error = e.message ?: e.javaClass.simpleName)
            }
            encodeResponse(response)
        }
}
