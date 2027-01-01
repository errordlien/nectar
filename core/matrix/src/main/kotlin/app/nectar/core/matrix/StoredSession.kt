package app.nectar.core.matrix

import org.json.JSONObject
import org.matrix.rustcomponents.sdk.Session
import org.matrix.rustcomponents.sdk.SlidingSyncVersion

/**
 * Everything needed to bring a logged-in client back after process death:
 * the SDK [Session] plus the on-disk store directories it was created with.
 */
data class StoredSession(
    val session: Session,
    val dataPath: String,
    val cachePath: String,
    /**
     * Encrypts the stores in [dataPath] and [cachePath]: 32 random bytes in
     * base64, made at sign-in. Null for sign-ins from before Nectar did this;
     * the SDK can't encrypt a store afterwards, so those stay as they are
     * until the person signs in again.
     */
    val storeKey: String? = null,
    /** Opens what Swarm keeps on Honeycomb, once the person has asked to search it; see [app.nectar.core.matrix.swarm.SwarmKeys]. */
    val swarmKeys: String? = null,
) {
    fun toJson(): String = JSONObject()
        .put("accessToken", session.accessToken)
        .put("refreshToken", session.refreshToken ?: JSONObject.NULL)
        .put("userId", session.userId)
        .put("deviceId", session.deviceId)
        .put("homeserverUrl", session.homeserverUrl)
        .put("oauthData", session.oauthData ?: JSONObject.NULL)
        .put("slidingSyncVersion", session.slidingSyncVersion.name)
        .put("dataPath", dataPath)
        .put("cachePath", cachePath)
        .put("storeKey", storeKey ?: JSONObject.NULL)
        .put("swarmKeys", swarmKeys ?: JSONObject.NULL)
        .toString()

    companion object {
        fun fromJson(json: String): StoredSession {
            val o = JSONObject(json)
            return StoredSession(
                session = Session(
                    accessToken = o.getString("accessToken"),
                    refreshToken = o.optStringOrNull("refreshToken"),
                    userId = o.getString("userId"),
                    deviceId = o.getString("deviceId"),
                    homeserverUrl = o.getString("homeserverUrl"),
                    oauthData = o.optStringOrNull("oauthData"),
                    slidingSyncVersion = SlidingSyncVersion.valueOf(o.getString("slidingSyncVersion")),
                ),
                dataPath = o.getString("dataPath"),
                cachePath = o.getString("cachePath"),
                storeKey = o.optStringOrNull("storeKey"),
                swarmKeys = o.optStringOrNull("swarmKeys"),
            )
        }

        private fun JSONObject.optStringOrNull(key: String): String? =
            if (isNull(key)) null else optString(key)
    }
}
