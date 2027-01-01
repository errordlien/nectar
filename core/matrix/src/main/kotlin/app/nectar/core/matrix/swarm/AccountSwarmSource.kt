package app.nectar.core.matrix.swarm

import app.nectar.core.matrix.honeycomb.Honeycomb
import app.nectar.core.matrix.settings.ServerAccountData
import org.json.JSONObject

/** The signed-in account's own part of its Honeycomb and homeserver. */
internal class AccountSwarmSource(
    override val userId: String,
    private val honeycomb: Honeycomb,
    private val data: ServerAccountData,
) : SwarmSource {
    override suspend fun get(name: String): ByteArray? = honeycomb.stored("swarm", name)

    override suspend fun accountData(type: String): JSONObject? = data.fetch(type)?.let(::JSONObject)
}
