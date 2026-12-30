package app.hoshino.harness.core

import android.util.Base64
import dev.hoshino.bridge.ProviderStore

/** The public card goes to the UI. Device secrets only cross the authenticated native bridge. */
internal fun interface MeshIdentityStore {
    fun getOrCreate(initial: String): String?
}

internal class EncryptedMeshIdentity(private val vault: ProviderStore) : MeshIdentityStore {
    override fun getOrCreate(initial: String): String? = synchronized(lock) {
        val ref = "HOSHINO_MESH_DEVICE"
        vault.resolve(ref) ?: initial.takeIf { it.isNotBlank() }?.also {
            check(!vault.hasSecret(ref)) { "配对密钥不可用，已保留原记录" }
            require(it.length == 88 && Base64.decode(it, Base64.NO_WRAP).size == 64)
            vault.putSecret(ref, it)
            check(vault.resolve(ref) == it) { "设备配对信息保存失败" }
        }
    }

    private companion object { val lock = Any() }
}
