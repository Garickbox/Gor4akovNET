package ru.garickbox.gor4akovnet

import android.content.Context
import gboxcore.Gboxcore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class OfflineManifestInfo(
    val available: Boolean,
    val z2kTag: String,
    val adguardTag: String,
    val archesReady: List<String>,
    val totalMb: Float
)

object OfflineAssets {
    private fun assetExists(context: Context, path: String): Boolean =
        runCatching { context.assets.open(path).close(); true }.getOrDefault(false)

    private fun readAssetBytes(context: Context, path: String): ByteArray =
        context.assets.open(path).use { it.readBytes() }

    private fun resolveVariantAsset(context: Context, xzPath: String, gzPath: String): Pair<String, Boolean>? = when {
        assetExists(context, xzPath) -> xzPath to true
        assetExists(context, gzPath) -> gzPath to false
        else -> null
    }

    fun inspectManifest(context: Context): OfflineManifestInfo {
        return runCatching {
            val json = JSONObject(readAssetBytes(context, "offline/manifest.json").toString(Charsets.UTF_8))
            val ent = json.optJSONObject("entware")
            val z2k = json.optJSONObject("z2k")
            val agh = json.optJSONObject("adguard")
            val arches = mutableListOf<String>()
            var totalBytes = 0L
            ent?.keys()?.forEach { k ->
                arches.add(k)
                totalBytes += ent.optJSONObject(k)?.optLong("size", 0L) ?: 0L
            }
            val ipks = json.optJSONObject("ipks")
            ipks?.keys()?.forEach { k ->
                totalBytes += ipks.optJSONObject(k)?.optLong("size", 0L) ?: 0L
            }
            totalBytes += z2k?.optLong("repo_size", 0L) ?: 0L
            totalBytes += z2k?.optLong("zapret2_size", 0L) ?: 0L
            val aghArches = agh?.optJSONObject("arches")
            aghArches?.keys()?.forEach { k ->
                totalBytes += aghArches.optJSONObject(k)?.optLong("size", 0L) ?: 0L
            }
            OfflineManifestInfo(
                available = arches.isNotEmpty(),
                z2kTag = z2k?.optString("tag", "unknown") ?: "unknown",
                adguardTag = agh?.optString("tag", "-") ?: "-",
                archesReady = arches,
                totalMb = totalBytes / 1024f / 1024f
            )
        }.getOrElse {
            OfflineManifestInfo(false, "-", "-", emptyList(), 0f)
        }
    }

    suspend fun uploadEntwareViaWebdavAndConfigure(
        context: Context,
        passport: RouterPassport,
        user: String,
        pass: String,
        targetMedia: StorageMedia,
        onLog: (String) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val gzName = passport.entwareInstaller
            val xzName = gzName.removeSuffix(".gz") + ".xz"
            val resolved = resolveVariantAsset(context, "offline/entware/$xzName", "offline/entware/$gzName")
                ?: error("Архив $gzName/.xz не найден в APK (используйте онлайн-пинок через URL).")
            if (targetMedia.freeMb in 1..15) {
                error("Накопитель ${targetMedia.label} почти заполнен (${targetMedia.freeMb} МБ свободно, нужно минимум 16 МБ).")
            }

            val rawAsset = readAssetBytes(context, resolved.first)
            val bytes = if (resolved.second) {
                onLog("Распаковываю ${resolved.first.substringAfterLast('/')} -> $gzName...")
                Gboxcore.decompressXzToGz(rawAsset)
            } else {
                rawAsset
            }

            val session = RciSession(passport.host, user, pass)
            session.ensureAuth()

            onLog("Включаю WebDAV и права OPKG на роутере...")
            runCatching {
                session.parseCli(listOf(
                    "user $user tag opt",
                    "ip http webdav",
                    "ip http webdav enable",
                    "ip http webdav security-level private",
                    "system configuration save"
                ))
            }

            val portsToTry = listOfNotNull(
                passport.webdavPort.takeIf { it > 0 },
                80,
                8081,
                8080
            ).distinct()

            var livePort: Int? = null
            for (port in portsToTry) {
                if (Gboxcore.probeTCP(passport.host, port, 1500)) {
                    livePort = port
                    break
                }
            }
            if (livePort == null) {
                error("WebDAV не отвечает (${portsToTry.joinToString("/")}). Проверьте компонент «Сервер WebDAV» или жмите «Пнуть онлайн».")
            }

            val shareName = if (targetMedia.isInternalStorage) "storage" else targetMedia.label.ifBlank { targetMedia.name }
            val candidates = listOf(
                "/install" to "/install/$gzName",
                "/$shareName/install" to "/$shareName/install/$gzName",
                "/webdav/$shareName/install" to "/webdav/$shareName/install/$gzName",
                "/webdav/install" to "/webdav/install/$gzName",
                "" to "/$gzName"
            )

            var uploadedPath: String? = null
            val deadline = System.currentTimeMillis() + 90_000L
            for ((dir, path) in candidates) {
                val remaining = (deadline - System.currentTimeMillis()).toInt()
                if (remaining <= 4000) break
                if (dir.isNotBlank()) session.mkcolWebDav(livePort, dir)
                val putRes = session.putWebDavFile(livePort, path, bytes, readTimeoutMs = remaining)
                if (putRes.isSuccess) {
                    uploadedPath = "$livePort:$path"
                    onLog("Создан архив по WebDAV -> http://${passport.host}:$livePort$path")
                    break
                }
            }

            if (uploadedPath == null) {
                error("Не удалось загрузить $gzName по WebDAV. Попробуйте кнопку «Пнуть онлайн».")
            }

            val diskId = if (targetMedia.isInternalStorage) "storage:" else "${targetMedia.uuid}:/"
            onLog("Пинаю OPKG: opkg disk $diskId + initrc...")
            session.parseCli(listOf(
                "user $user tag opt",
                "no opkg dns-override",
                "no opkg disk",
                "opkg disk $diskId",
                "opkg initrc /opt/etc/init.d/rc.unslung",
                "system configuration save"
            ))
            "Архив /install/$gzName создан и установка запущена на $diskId! Жду SSH :222..."
        }
    }
}
