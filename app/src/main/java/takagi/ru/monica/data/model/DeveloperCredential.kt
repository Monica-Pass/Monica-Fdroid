package takagi.ru.monica.data.model

import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import takagi.ru.monica.data.CustomFieldDraft
import takagi.ru.monica.data.PasswordEntry

/** Store both passwords and the file together in the encrypted secret column, never in Room custom fields. */
@Serializable
internal data class SigningStore(val fileName: String, val file: String, val storePassword: String, val keyPassword: String) {
    override fun toString() = "SigningStore(redacted)"
    fun bytes(): ByteArray {
        require(fileName.isNotBlank() && fileName.length <= 255 && fileName.none { it == '/' || it == '\\' || it.isISOControl() })
        require(fileName != "." && fileName != "..")
        require(file.length <= (MAX_BYTES + 2) / 3 * 4)
        val bytes = Base64.getDecoder().decode(file)
        require(bytes.size in 1..MAX_BYTES && Base64.getEncoder().encodeToString(bytes) == file)
        return bytes
    }
    fun pack(): String {
        bytes()
        return PREFIX + Json.encodeToString(this)
    }
    companion object {
        const val MAX_BYTES = 32 * 1024
        private const val PREFIX = "monica:signing:v1:"
        fun unpack(value: String): SigningStore {
            require(value.startsWith(PREFIX))
            return Json.decodeFromString<SigningStore>(value.removePrefix(PREFIX)).also { it.bytes() }
        }
        fun from(draft: TemplateCredentialDraft) = SigningStore(draft.value("fileName"), draft.value("file"),
            draft.value("storePassword"), draft.value("keyPassword"))
        fun digest(bytes: ByteArray): String = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))
    }
}

internal object DeveloperCredential {
    const val SSH = "SSH_SERVER"
    const val SIGNING = "SIGNING_KEYSTORE"
    const val MARKER = "monica.dev.type"
    const val HOST = "monica.dev.host"
    const val PORT = "monica.dev.port"
    const val FINGERPRINT = "monica.dev.hostFingerprint"
    val types = setOf(SSH, SIGNING)
    private val names = setOf(MARKER, HOST, PORT, FINGERPRINT)
    fun loginPassword(type: String, secret: String): String =
        if (type == SIGNING) SigningStore.unpack(secret).storePassword else secret
    fun owns(name: String) = name in names
    fun valid(d: TemplateCredentialDraft) = when (d.type) {
        SSH -> d.value("host").trim().let { host -> host.isNotBlank() && host.length <= 255 &&
            host.none { it.isWhitespace() || it.isISOControl() || it in "/@?#" } } &&
            d.value("port").toIntOrNull() in 1..65535 && d.value("user").isNotBlank()
        SIGNING -> d.value("alias").isNotBlank() && d.value("file").isNotEmpty() && d.value("fileName").isNotBlank()
        else -> false
    }
    fun fields(d: TemplateCredentialDraft) = buildList {
        add(CustomFieldDraft(title = MARKER, value = d.type))
        if (d.type == SSH) {
            add(CustomFieldDraft(title = HOST, value = d.value("host").trim()))
            add(CustomFieldDraft(title = PORT, value = d.value("port")))
            if (d.value("fingerprint").isNotBlank()) add(CustomFieldDraft(title = FINGERPRINT, value = d.value("fingerprint")))
        }
    }
    fun load(type: String, entry: PasswordEntry, fields: List<CustomFieldDraft>): Map<String, String> {
        val owned = fields.filter { owns(it.title) }
        val map = owned.associate { it.title to it.value }
        require(owned.size == map.size && (map[MARKER] == type || (entry.id == 0L && owned.isEmpty())))
        if (type == SSH) {
            require(owned.isEmpty() || (HOST in map && PORT in map))
            return mapOf("host" to map[HOST].orEmpty(), "port" to (map[PORT] ?: "22"), "user" to entry.username,
                "password" to entry.password, "fingerprint" to map[FINGERPRINT].orEmpty())
        }
        if (owned.isEmpty() && entry.password.isEmpty()) return emptyMap()
        require(map.keys == setOf(MARKER))
        val store = SigningStore.unpack(entry.password)
        return mapOf("alias" to entry.username, "fileName" to store.fileName, "file" to store.file,
            "storePassword" to store.storePassword, "keyPassword" to store.keyPassword)
    }
}
