package app.nectar.core.matrix

/**
 * Persists one account's session (access token, device and store paths).
 * Each platform keeps it encrypted with its own key store: the Android Keystore
 * ([KeystoreSessionStore]) or Windows DPAPI on desktop. Every account has a
 * store of its own.
 */
interface SessionStore {
    fun load(): StoredSession?
    fun save(stored: StoredSession)
    fun clear()
}
