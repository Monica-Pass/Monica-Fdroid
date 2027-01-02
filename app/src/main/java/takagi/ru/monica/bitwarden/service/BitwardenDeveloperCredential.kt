package takagi.ru.monica.bitwarden.service

import takagi.ru.monica.data.model.DeveloperCredential
import takagi.ru.monica.data.model.SigningStore

/** Wire-only fields. The ordinary Bitwarden login still exposes the alias and store password.
 * The protected file parts never become plaintext rows in the local custom-field table. */
internal object BitwardenDeveloperCredential {
    private const val PREFIX = "monica.signing.v1."
    private const val NAME = PREFIX + "filename"
    private const val PASS = PREFIX + "keyPassword"
    private const val HASH = PREFIX + "sha256"
    private const val PART = PREFIX + "part."
    private const val SIZE = 1600
    fun wireField(name: String?) = name?.startsWith(PREFIX) == true

    fun encode(secret: String): List<PasswordPlainUploadField> {
        val store = SigningStore.unpack(secret)
        return buildList {
            fun hidden(name: String, text: String) { add(PasswordPlainUploadField(name, text, BitwardenPasswordCustomFieldAdapter.TYPE_HIDDEN)) }
            hidden(NAME, store.fileName)
            hidden(PASS, store.keyPassword)
            hidden(HASH, SigningStore.digest(store.bytes()))
            store.file.chunked(SIZE).forEachIndexed { i, text -> hidden(PART + i, text) }
        }
    }

    fun restore(password: String, fields: List<BitwardenPlainCustomField>, previous: String? = null): String {
        val types = fields.filter { it.name == DeveloperCredential.MARKER }
        val parts = fields.filter { wireField(it.name) }
        if (parts.isEmpty() && types.none { it.value in DeveloperCredential.types } && previous !in DeveloperCredential.types) return password
        val type = types.single().value
        require(type in DeveloperCredential.types && (previous !in DeveloperCredential.types || previous == type))
        if (type == DeveloperCredential.SSH) {
            require(parts.isEmpty() && !fields.single { it.name == DeveloperCredential.HOST }.value.isNullOrBlank())
            require(fields.single { it.name == DeveloperCredential.PORT }.value?.toIntOrNull() in 1..65535)
            return password
        }
        val count = parts.size - 3
        require(count in 1..((SigningStore.MAX_BYTES + 2) / 3 * 4 + SIZE - 1) / SIZE)
        val values = parts.associate { field ->
            require(field.type == BitwardenPasswordCustomFieldAdapter.TYPE_HIDDEN && field.linkedId == null)
            field.name to requireNotNull(field.value)
        }
        require(values.size == parts.size)
        val encoded = (0 until count).joinToString("") { index ->
            values.getValue(PART + index).also { require(it.length in 1..SIZE && (index == count - 1 || it.length == SIZE)) }
        }
        val store = SigningStore(values.getValue(NAME), encoded, password, values.getValue(PASS))
        require(SigningStore.digest(store.bytes()) == values.getValue(HASH))
        return store.pack()
    }
}
