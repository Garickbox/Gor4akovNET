package ru.garickbox.gor4akovnet

import android.content.Context
import gboxcore.Gboxcore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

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

    private fun downloadBytes(urlStr: String): ByteArray {
        var currentUrl = urlStr
        for (hop in 0 until 5) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 10_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "Gor4akovNET/2.0")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) error("HTTP $code без Location")
                currentUrl = URL(URL(currentUrl), loc).toString()
                continue
            }
            if (code !in 200..299) {
                conn.disconnect()
                error("HTTP $code при скачивании $currentUrl")
            }
            return conn.inputStream.use { it.readBytes() }.also { conn.disconnect() }
        }
        error("Слишком много редиректов для $urlStr")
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
            if (targetMedia.freeMb in 1..15) {
                error("Накопитель ${targetMedia.label} почти заполнен (${targetMedia.freeMb} МБ свободно, нужно минимум 16 МБ).")
            }

            val xzName = gzName.removeSuffix(".gz") + ".xz"
            val resolved = resolveVariantAsset(context, "offline/entware/$xzName", "offline/entware/$gzName")
            val bytes = if (resolved != null) {
                val rawAsset = readAssetBytes(context, resolved.first)
                if (resolved.second) {
                    onLog("Распаковываю ${resolved.first.substringAfterLast('/')} -> $gzName...")
                    Gboxcore.decompressXzToGz(rawAsset)
                } else {
                    rawAsset
                }
            } else {
                val url = "https://bin.entware.net/${passport.entwareArch}/installer/$gzName"
                onLog("Скачиваю $gzName с bin.entware.net...")
                val data = downloadBytes(url)
                onLog("Скачано ${data.size / 1024} КБ ($gzName)")
                data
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
