package app.nectar.core.matrix

/**
 * Persists the single active session (access token, device and store paths).
 * Each platform keeps it encrypted with its own key store: the Android Keystore
 * ([KeystoreSessionStore]) or Windows DPAPI on desktop. Multi-account support
 * will turn this into a keyed store.
 */
interface SessionStore {
    fun load(): StoredSession?
    fun save(stored: StoredSession)
    fun clear()
}
