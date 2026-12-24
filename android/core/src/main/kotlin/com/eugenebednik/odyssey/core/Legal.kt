package com.eugenebednik.odyssey.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.Year
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

// The About / Legal text lives server-side so the web and the apps cannot drift apart, and is
// cached aggressively: it changes at most once in a while, and the panel has to work offline.

@Serializable
data class LegalSection(val heading: String, val body: String) {
    val id: String get() = heading
}

@Serializable
data class LegalAttribution(val name: String, val detail: String) {
    val id: String get() = name
}

/** One entry in the cookies-and-storage table: what is kept, where, why and for how long. */
@Serializable
data class LegalStorageItem(val name: String, val kind: String, val purpose: String, val retention: String) {
    val id: String get() = name
}

/** A prose summary plus, for cookies, the table of what is stored. */
data class LegalPolicy<T>(val summary: List<String> = emptyList(), val detail: List<T> = emptyList()) {
    val isEmpty: Boolean get() = summary.isEmpty() && detail.isEmpty()
}

@Serializable(with = LegalContent.Serializer::class)
data class LegalContent(
    val app: String,
    val tagline: String,
    val authors: List<String> = emptyList(),
    val year: Int,
    /** The date the texts last changed, "2026-12-23". Empty in a copy from before they said so. */
    val updated: String = "",
    /** Computed per request server-side, so the notice stays current on its own. */
    val copyright: String,
    /** Where a privacy or GDPR rights request goes. */
    val contactUrl: String = "",
    val about: List<String> = emptyList(),
    val privacy: LegalPolicy<LegalSection> = LegalPolicy(),
    val cookies: LegalPolicy<LegalStorageItem> = LegalPolicy(),
    val disclaimer: List<LegalSection> = emptyList(),
    val attributions: List<LegalAttribution> = emptyList(),
) {
    /**
     * Each policy is nested under its own item key ("sections", "items"), and written back the
     * same way. OdysseyKit learnt this the hard way: a synthesised encoder wrote `detail`, the
     * decoder looked for "sections", and from the second launch on the stored copy came back
     * with its tables empty. Lists may be absent on an older payload: empty, not a failure.
     */
    object Serializer : KSerializer<LegalContent> {
        override val descriptor: SerialDescriptor = JsonObject.serializer().descriptor

        private val strings = ListSerializer(String.serializer())

        override fun deserialize(decoder: Decoder): LegalContent {
            val json = decoder as? JsonDecoder ?: throw SerializationException("LegalContent reads JSON only")
            val obj = json.decodeJsonElement() as? JsonObject ?: throw SerializationException("LegalContent is an object")

            fun text(key: String): String? = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun <T> list(element: JsonElement?, serializer: KSerializer<T>): List<T>? =
                element?.let { runCatching { json.json.decodeFromJsonElement(ListSerializer(serializer), it) }.getOrNull() }

            fun <T> policy(key: String, itemsKey: String, serializer: KSerializer<T>): LegalPolicy<T> {
                val element = obj[key]
                // An older payload sent a bare array of strings; that still reads as a summary.
                if (element is JsonArray) return LegalPolicy(summary = list(element, String.serializer()) ?: emptyList())
                val nested = element as? JsonObject ?: return LegalPolicy()
                val summary = list(nested["summary"], String.serializer()) ?: emptyList()
                // A copy stored as "detail" still reads, so a bad cache heals instead of lingering.
                val detail = list(nested[itemsKey], serializer)?.takeIf { it.isNotEmpty() }
                    ?: list(nested["detail"], serializer)
                    ?: emptyList()
                return LegalPolicy(summary, detail)
            }

            return LegalContent(
                app = text("app") ?: "Odyssey",
                tagline = text("tagline") ?: "",
                authors = list(obj["authors"], String.serializer()) ?: emptyList(),
                year = (obj["year"] as? JsonPrimitive)?.intOrNull ?: Year.now().value,
                updated = text("updated") ?: "",
                copyright = text("copyright") ?: "",
                contactUrl = text("contactUrl") ?: "",
                about = list(obj["about"], String.serializer()) ?: emptyList(),
                privacy = policy("privacy", "sections", LegalSection.serializer()),
                cookies = policy("cookies", "items", LegalStorageItem.serializer()),
                disclaimer = list(obj["disclaimer"], LegalSection.serializer()) ?: emptyList(),
                attributions = list(obj["attributions"], LegalAttribution.serializer()) ?: emptyList(),
            )
        }

        override fun serialize(encoder: Encoder, value: LegalContent) {
            val json = encoder as? JsonEncoder ?: throw SerializationException("LegalContent writes JSON only")
            val format = json.json
            fun <T> policy(policy: LegalPolicy<T>, itemsKey: String, serializer: KSerializer<T>) = buildJsonObject {
                put("summary", format.encodeToJsonElement(strings, policy.summary))
                put(itemsKey, format.encodeToJsonElement(ListSerializer(serializer), policy.detail))
            }
            json.encodeJsonElement(
                buildJsonObject {
                    put("app", value.app)
                    put("tagline", value.tagline)
                    put("authors", format.encodeToJsonElement(strings, value.authors))
                    put("year", value.year)
                    put("updated", value.updated)
                    put("copyright", value.copyright)
                    put("contactUrl", value.contactUrl)
                    put("about", format.encodeToJsonElement(strings, value.about))
                    put("privacy", policy(value.privacy, "sections", LegalSection.serializer()))
                    put("cookies", policy(value.cookies, "items", LegalStorageItem.serializer()))
                    put("disclaimer", format.encodeToJsonElement(ListSerializer(LegalSection.serializer()), value.disclaimer))
                    put("attributions", format.encodeToJsonElement(ListSerializer(LegalAttribution.serializer()), value.attributions))
                },
            )
        }
    }

    companion object {
        internal const val BUNDLED = "/com/eugenebednik/odyssey/core/legal-bundled.json"

        private val fallback = LegalContent(
            app = "Odyssey",
            tagline = "What is open around you, right now.",
            year = 2026,
            copyright = "© 2026 Roman Javadyan and Eugene Bednik. All rights reserved.",
        )

        /**
         * The last known response, compiled in so the panel works before the first fetch and with
         * no network at all. Generated from api/app/Domain/LegalContent.php; the server's copy
         * wins whenever one has been fetched.
         */
        val bundled: LegalContent by lazy {
            bundledJson.takeIf { it.isNotEmpty() }
                ?.let { runCatching { OdysseyJson.decodeFromString(Serializer, it) }.getOrNull() }
                ?: fallback
        }

        /** The compiled-in JSON itself; empty if the resource is missing from the build. */
        internal val bundledJson: String by lazy {
            // By its whole name: a release build renames this class, and with it what is "beside" it.
            LegalContent::class.java.getResourceAsStream(BUNDLED)
                ?.use { it.readBytes().decodeToString() }
                ?: ""
        }
    }
}

/** What a conditional GET came back with. */
sealed interface LegalFetch {
    data class Modified(val content: LegalContent, val etag: String?) : LegalFetch

    /** `304`: the stored copy is still current. */
    data object NotModified : LegalFetch
}

fun interface LegalFetching {
    /** Public endpoint: no session, no token. */
    suspend fun legal(ifNoneMatch: String?): LegalFetch
}

data class StoredLegal(val content: LegalContent, val etag: String?)

/**
 * Where the fetched copy is kept between launches. Not user data: the same public text everyone
 * receives.
 */
interface LegalStoring {
    fun load(): StoredLegal?
    fun save(content: LegalContent, etag: String?)

    /** A 304 refreshes nothing but the knowledge that the copy is current. */
    fun touch(etag: String?)
}

/**
 * Feeds the About / Legal panel. Renders instantly from the stored (or bundled) copy and
 * revalidates once per launch in the background, never blocking anything.
 */
class LegalModel(private val api: LegalFetching, private val store: LegalStoring) {
    var content: LegalContent by mutableStateOf(LegalContent.bundled)
        private set

    /** True once this launch has fetched or revalidated; the panel does not wait for it. */
    var hasRefreshed: Boolean by mutableStateOf(false)
        private set

    private var etag: String? = null
    private var refreshing = false

    init {
        // The texts in the app are promises about this version of it. A copy from before they changed,
        // which an older version left here, is not used.
        store.load()?.takeIf { it.content.updated >= content.updated }?.let {
            content = it.content
            etag = it.etag
        }
    }

    /** At most one network call per launch. Failures are silent: whatever is on screen stays. */
    suspend fun refreshOnce() {
        if (hasRefreshed || refreshing) return
        refreshing = true
        try {
            when (val fetched = api.legal(etag)) {
                // Older when the server is still on the texts from before this version.
                is LegalFetch.Modified -> if (fetched.content.updated >= LegalContent.bundled.updated) {
                    content = fetched.content
                    etag = fetched.etag
                    store.save(fetched.content, fetched.etag)
                }
                LegalFetch.NotModified -> store.touch(etag)
            }
            hasRefreshed = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Offline, rate-limited, anything: the stored or bundled copy is already showing.
        } finally {
            refreshing = false
        }
    }

    /** The footer's copyright line. */
    val copyright: String get() = content.copyright
}
