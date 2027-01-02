package com.hexadecinull.vineos.data.repository

import android.content.Context
import com.hexadecinull.vineos.data.models.VMInstance
import com.hexadecinull.vineos.data.models.VMStatus
import com.hexadecinull.vineos.data.models.VmSnapshot
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

@Singleton
class SnapshotRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val instanceRepo: InstanceRepository,
) {
    private val root = File(context.filesDir, "snapshots").also { it.mkdirs() }
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    }

    suspend fun list(instanceId: String): List<VmSnapshot> = withContext(Dispatchers.IO) {
        val dir = File(root, instanceId)
        dir.listFiles()?.filter { it.isDirectory }?.mapNotNull { dirFile ->
            val meta = File(dirFile, "snapshot.json")
            if (!meta.isFile) return@mapNotNull null
            runCatching { json.decodeFromString<VmSnapshot>(meta.readText()) }.getOrNull()
        }?.sortedByDescending { it.createdAt }.orEmpty()
    }

    suspend fun create(instance: VMInstance, name: String): VmSnapshot = withContext(Dispatchers.IO) {
        val id = UUID.randomUUID().toString()
        val dir = File(root, "${instance.id}/$id")
        dir.mkdirs()

        val dataDir = File(instance.storagePath, "data")
        var backedUp = false
        if (dataDir.isDirectory) {
            val backup = File(dir, "data")
            dataDir.copyRecursively(backup, overwrite = true)
            backedUp = true
        }
        val snapshot = VmSnapshot(
            id = id,
            instanceId = instance.id,
            name = name,
            createdAt = System.currentTimeMillis(),
            note = if (backedUp) "已保存实例配置与 data 目录" else "已保存实例配置",
            statusAtCapture = instance.status.name,
            ramMb = instance.ramMb,
            cpuCores = instance.cpuCores,
            storageMb = instance.storageMb,
            isRooted = instance.isRooted,
            sizeBytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() },
            dataBackup = backedUp,
        )
        File(dir, "snapshot.json").writeText(json.encodeToString(snapshot))
        snapshot
    }

    suspend fun restore(snapshot: VmSnapshot): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val instance = instanceRepo.getById(snapshot.instanceId) ?: error("实例不存在")
            val dir = File(root, "${snapshot.instanceId}/${snapshot.id}")
            val backup = File(dir, "data")
            if (backup.isDirectory) {
                val dataDir = File(instance.storagePath, "data")
                if (dataDir.exists()) dataDir.deleteRecursively()
                backup.copyRecursively(dataDir, overwrite = true)
            }
            instanceRepo.update(
                instance.copy(
                    ramMb = snapshot.ramMb,
                    cpuCores = snapshot.cpuCores,
                    storageMb = snapshot.storageMb,
                    isRooted = snapshot.isRooted,
                    status = VMStatus.STOPPED,
                ),
            )
        }
    }

    suspend fun delete(snapshot: VmSnapshot) = withContext(Dispatchers.IO) {
        File(root, "${snapshot.instanceId}/${snapshot.id}").deleteRecursively()
        Unit
    }
}
