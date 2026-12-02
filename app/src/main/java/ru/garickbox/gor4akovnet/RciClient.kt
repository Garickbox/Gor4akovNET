package ru.garickbox.gor4akovnet

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import gboxcore.Gboxcore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64

class RciException(message: String) : Exception(message)

class RciSession(
    val host: String,
    private val user: String,
    private val pass: String,
    private var cookieHeader: String = ""
) {
    private fun md5Hex(s: String): String =
        MessageDigest.getInstance("MD5")
            .digest(s.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun sha256Hex(s: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(s.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun ensureAuth() {
        val url = URL("http://$host/auth")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5000
            readTimeout = 7000
            if (cookieHeader.isNotBlank()) setRequestProperty("Cookie", cookieHeader)
        }
        val code = conn.responseCode
        val setCookies = conn.headerFields["Set-Cookie"] ?: conn.headerFields["set-cookie"]
        if (!setCookies.isNullOrEmpty()) {
            cookieHeader = setCookies.joinToString("; ") { it.substringBefore(";") }
        }
        if (code == 200) {
            conn.disconnect()
            return
        }
        val realm = conn.getHeaderField("X-NDM-Realm") ?: "Keenetic"
        val challenge = conn.getHeaderField("X-NDM-Challenge") ?: ""
        conn.disconnect()

        if (challenge.isBlank()) {
            throw RciException("Роутер вернул HTTP $code без X-NDM-Challenge")
        }

        val md5 = md5Hex("$user:$realm:$pass")
        val sha = sha256Hex("$challenge$md5")
        val body = JSONObject().apply {
            put("login", user)
            put("password", sha)
        }.toString()

        val post = (URL("http://$host/auth").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 5000
            readTimeout = 7000
            setRequestProperty("Content-Type", "application/json")
            if (cookieHeader.isNotBlank()) setRequestProperty("Cookie", cookieHeader)
            outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
        }
        val postCode = post.responseCode
        val postCookies = post.headerFields["Set-Cookie"] ?: post.headerFields["set-cookie"]
        if (!postCookies.isNullOrEmpty()) {
            cookieHeader = postCookies.joinToString("; ") { it.substringBefore(";") }
        }
        post.disconnect()
        if (postCode !in 200..299) {
            throw RciException("Неверный логин или пароль роутера (HTTP $postCode)")
        }
    }

    fun request(
        path: String,
        method: String = "GET",
        jsonBody: String? = null,
        retryAuth: Boolean = true,
        readTimeoutMs: Int = 45000
    ): String {
        val conn = (URL("http://$host$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 6000
            readTimeout = readTimeoutMs
            if (cookieHeader.isNotBlank()) setRequestProperty("Cookie", cookieHeader)
            if (jsonBody != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                outputStream.use { it.write(jsonBody.toByteArray(StandardCharsets.UTF_8)) }
            }
        }
        val code = conn.responseCode
        if (code == 401 && retryAuth) {
            conn.disconnect()
            ensureAuth()
            return request(path, method, jsonBody, retryAuth = false, readTimeoutMs = readTimeoutMs)
        }
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.let { BufferedReader(InputStreamReader(it, StandardCharsets.UTF_8)).readText() } ?: ""
        conn.disconnect()
        if (code !in 200..299) {
            throw RciException("RCI $path -> HTTP $code: ${text.take(200)}")
        }
        return text
    }

    fun getRunningConfigText(): String {
        val raw = request("/rci/show/running-config", readTimeoutMs = 45000).trim()
        if (raw.isBlank() || raw == "{}" || raw == "[]") return ""
        val obj = runCatching { JSONObject(raw) }.getOrNull()
        if (obj != null) {
            val arr = obj.optJSONArray("message") ?: return ""
            return buildString {
                for (i in 0 until arr.length()) {
                    append(arr.optString(i)).append('\n')
                }
            }
        }
        return raw
    }

    fun parseCli(commands: List<String>, readTimeoutMs: Int = 45000): String {
        val payload = JSONArray()
        for (cmd in commands) {
            payload.put(JSONObject().put("parse", cmd))
        }
        return request("/rci/parse", method = "POST", jsonBody = payload.toString(), readTimeoutMs = readTimeoutMs)
    }

    fun mkcolWebDav(port: Int, remoteDir: String) {
        runCatching {
            val cleanDir = if (remoteDir.startsWith("/")) remoteDir else "/$remoteDir"
            val conn = (URL("http://$host:$port$cleanDir").openConnection() as HttpURLConnection).apply {
                requestMethod = "MKCOL"
                connectTimeout = 5000
                readTimeout = 5000
                val basic = Base64.getEncoder().encodeToString("$user:$pass".toByteArray(StandardCharsets.UTF_8))
                setRequestProperty("Authorization", "Basic $basic")
            }
            conn.responseCode
            conn.disconnect()
        }
    }

    fun putWebDavFile(port: Int, remotePath: String, bytes: ByteArray, readTimeoutMs: Int = 60000): Result<String> = runCatching {
        val cleanPath = if (remotePath.startsWith("/")) remotePath else "/$remotePath"
        val url = URL("http://$host:$port$cleanPath")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            doOutput = true
            connectTimeout = 8000
            readTimeout = readTimeoutMs.coerceIn(8000, 120000)
            setFixedLengthStreamingMode(bytes.size)
            val basic = Base64.getEncoder().encodeToString("$user:$pass".toByteArray(StandardCharsets.UTF_8))
            setRequestProperty("Authorization", "Basic $basic")
            setRequestProperty("Content-Type", "application/octet-stream")
            outputStream.use { it.write(bytes) }
        }
        val code = conn.responseCode
        conn.disconnect()
        if (code !in 200..299 && code != 201 && code != 204) {
            error("WebDAV PUT $cleanPath HTTP $code")
        }
        "HTTP $code (${bytes.size} B)"
    }
}

object RciClient {
    fun detectDefaultGateway(context: Context): String {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val net = cm.activeNetwork ?: return@runCatching "192.169.1.1"
            val caps = cm.getNetworkCapabilities(net)
            if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                val lp = cm.getLinkProperties(net)
                val gw = lp?.routes
                    ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
                    ?.gateway?.hostAddress
                if (!gw.isNullOrBlank()) return@runCatching gw
            }
            "192.169.1.1"
        }.getOrDefault("192.169.1.1")
    }

    suspend fun autoFindRouterIp(context: Context): String = withContext(Dispatchers.IO) {
        val gw = detectDefaultGateway(context)
        val candidates = listOf(gw, "192.169.1.1", "192.168.1.1").distinct()
        for (ip in candidates) {
            if (Gboxcore.probeTCP(ip, 80, 1000)) {
                return@withContext ip
            }
        }
        gw
    }

    suspend fun probePassport(host: String, user: String, pass: String): Result<RouterPassport> = withContext(Dispatchers.IO) {
        runCatching {
            val session = RciSession(host, user, pass)
            session.ensureAuth()

            val verJson = JSONObject(session.request("/rci/show/version"))
            val sysJson = runCatching { JSONObject(session.request("/rci/show/system")) }.getOrNull()
            val compJson = runCatching { JSONObject(session.request("/rci/show/components")) }.getOrNull()
            val mediaRes = runCatching { session.request("/rci/show/media") }
            val mediaRaw = mediaRes.getOrDefault("{}")
            val runCfg = runCatching { session.getRunningConfigText() }.getOrDefault("")

            val modelFromCfg = Regex("""(?m)^!\s*\$\$\$\s*Model:\s*(.+)$""")
                .find(runCfg)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            val model = verJson.optString("model", "").ifBlank {
                verJson.optString("device", "").ifBlank { modelFromCfg }
            }.ifBlank { "Netcraze / Keenetic" }
            val hwId = verJson.optString("hw_id", "")
            val archRaw = verJson.optString("arch", "")
            val ndmObj = verJson.optJSONObject("ndm")
            val ndmTitle = ndmObj?.optString("title", "")?.ifBlank { verJson.optString("title", "") }
                ?: verJson.optString("title", "")

            val verMatch = listOf(
                verJson.optString("release", ""),
                verJson.optString("title", ""),
                ndmTitle,
                ndmObj?.optString("exact", "") ?: ""
            ).asSequence().mapNotNull { Regex("""(\d+)\.(\d+)""").find(it) }.firstOrNull()
            val ndmsMajor = verMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            val ndmsMinor = verMatch?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0

            val (entwareArch, entwareInstaller) = CompatibilityMatrix.resolveArch(hwId, model, archRaw)

            var ramBytes = sysJson?.optLong("memtotal", 0L) ?: 0L
            if (ramBytes <= 0L) {
                val memStr = sysJson?.optString("memory", "") ?: ""
                val tot = memStr.substringAfter("/", "").trim().toLongOrNull() ?: 0L
                ramBytes = if (tot in 1L..20_000_000L) tot * 1024L else tot
            }
            val ramMb = if (ramBytes > 1_000_000L) (ramBytes / 1024L / 1024L).toInt() else (ramBytes / 1024L).toInt()
            val cpuCount = sysJson?.optInt("cpucount", 0) ?: 0
            val uptimeSec = sysJson?.optLong("uptime", 0L) ?: 0L

            val comps = mutableSetOf<String>()
            val compMap = compJson?.optJSONObject("component") ?: compJson
            compMap?.keys()?.forEach { key ->
                val item = compMap.optJSONObject(key)
                if (item == null || item.optBoolean("installed", true)) {
                    comps.add(key.lowercase())
                }
            }

            val mediaList = parseMedia(mediaRaw)
            val hasUsb = mediaList.any { it.isUsb }
            val hasInternalOpkg = mediaList.any { it.isInternalStorage && (it.freeMb >= 32 || it.totalMb >= 64) }

            val opkgDiskLine = runCfg.lines().firstOrNull { it.trim().startsWith("opkg disk ") }?.trim()?.removePrefix("opkg disk ") ?: ""
            val opkgInitrc = runCfg.lines().firstOrNull { it.trim().startsWith("opkg initrc ") }?.trim()?.removePrefix("opkg initrc ") ?: ""
            val ndms5WebdavMatch = Regex("""(?ms)^ip http webdav\b[^!]*?^[ \t]+port (\d+)""").find(runCfg)
            val webdavPortLine = runCfg.lines().firstOrNull { it.trim().startsWith("webdav port ") }?.trim()
            val webdavEnabled5 = Regex("""(?ms)^ip http webdav\b[^!]*?^[ \t]+enable\b""").containsMatchIn(runCfg)
            val webdavPort = ndms5WebdavMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: webdavPortLine?.substringAfter("webdav port ")?.toIntOrNull()
                ?: if (webdavEnabled5) 80 else if (runCfg.contains("webdav enable")) 8080 else 0

            val ssh222 = Gboxcore.probeTCP(host, 222, 1000)
            if (comps.none { it.contains("opkg") } || comps.none { it.contains("netfilter") } || comps.none { it.contains("webdav") }) {
                val compListRaw = buildString {
                    append(runCatching { session.request("/rci/components/list") }.getOrDefault(""))
                    append('\n')
                    append(runCatching { session.parseCli(listOf("components list")) }.getOrDefault(""))
                }
                if (compListRaw.contains("opkg", ignoreCase = true) || runCfg.contains("opkg ")) comps.add("opkg")
                if (compListRaw.contains("netfilter", ignoreCase = true) || compListRaw.contains("kmod-netfilter", ignoreCase = true)) comps.add("opkg-kmod-netfilter")
                if (compListRaw.contains("\"ext\"", ignoreCase = true) || compListRaw.contains("ext4", ignoreCase = true)) comps.add("ext")
                if (compListRaw.contains("webdav", ignoreCase = true) || runCfg.contains("ip http webdav") || runCfg.contains("webdav")) comps.add("webdav")
                if (compListRaw.contains("\"cifs\"", ignoreCase = true) || runCfg.contains("service cifs")) comps.add("smb")
                if (compListRaw.contains("\"ssh\"", ignoreCase = true) || runCfg.contains("service ssh") || runCfg.contains("ip ssh")) comps.add("ssh")
            }
            if (ssh222) {
                if (comps.none { it.contains("opkg") }) comps.add("opkg")
                if (comps.none { it.contains("netfilter") }) comps.add("opkg-kmod-netfilter")
                if (comps.none { it == "ssh" }) comps.add("ssh")
            }

            val (compatLevel, compatReason) = CompatibilityMatrix.evaluate(
                major = ndmsMajor,
                minor = ndmsMinor,
                hasUsb = hasUsb,
                hasInternalOpkg = hasInternalOpkg,
                mediaProbed = mediaRes.isSuccess,
                sshAlreadyUp = ssh222
            )

            val ssh22 = Gboxcore.probeTCP(host, 22, 800)
            val agh3000 = Gboxcore.probeTCP(host, 3000, 600)
            val wp8088 = Gboxcore.probeTCP(host, 8088, 600)

            val wanOnline = runCatching {
                val pingOut = session.parseCli(listOf("tools ping 1.1.1.1 count 1"))
                pingOut.contains("received", ignoreCase = true) && !pingOut.contains("0 received")
            }.getOrDefault(false)

            RouterPassport(
                host = host,
                model = model,
                hwId = hwId,
                ndmsTitle = ndmTitle.ifBlank { "NDMS" },
                ndmsMajor = ndmsMajor,
                ndmsMinor = ndmsMinor,
                cpuArch = archRaw.ifBlank { entwareArch },
                entwareArch = entwareArch,
                entwareInstaller = entwareInstaller,
                compatLevel = compatLevel,
                compatReason = compatReason,
                ramTotalMb = ramMb,
                cpuCount = cpuCount,
                uptimeSec = uptimeSec,
                mediaList = mediaList,
                components = comps,
                hasOpkgComp = comps.any { it == "opkg" || it.contains("opkg") },
                hasNetfilterComp = comps.any { it.contains("netfilter") || it.contains("xtables") },
                hasExtComp = comps.any { it == "ext" || it.contains("ext4") || it.contains("extfs") } || mediaList.any { it.isExt4 },
                hasWebdavComp = comps.any { it.contains("webdav") },
                hasSshComp = comps.any { it == "ssh" },
                hasSmbComp = comps.any { it.contains("smb") || it.contains("cifs") },
                webdavPort = webdavPort,
                opkgDisk = opkgDiskLine,
                opkgInitrc = opkgInitrc,
                ssh222Open = ssh222,
                ssh22Open = ssh22,
                agh3000Open = agh3000,
                webpanel8088Open = wp8088,
                wanOnline = wanOnline
            )
        }
    }

    private fun parseMedia(raw: String): List<StorageMedia> {
        val result = mutableListOf<StorageMedia>()
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return result

        fun addDevice(devName: String, dev: JSONObject) {
            val isStorage = devName.equals("STORAGE", ignoreCase = true) ||
                devName.equals("INTERNAL", ignoreCase = true) ||
                devName.contains("STORAGE", ignoreCase = true)

            fun addPart(uuidKey: String, p: JSONObject) {
                val fs = p.optString("fstype", p.optString("fs", p.optString("filesystem", "")))
                val total = p.optLong("total", 0L) / 1024L / 1024L
                val free = p.optLong("free", 0L) / 1024L / 1024L
                val label = p.optString("label", p.optString("name", uuidKey)).ifBlank { devName }
                val internalUsable = isStorage && (fs.equals("ext4", ignoreCase = true) || fs.equals("ubifs", ignoreCase = true) || (fs.isBlank() && (free >= 32 || total >= 64)))
                result.add(
                    StorageMedia(
                        name = devName,
                        label = label,
                        uuid = p.optString("uuid", uuidKey),
                        fsType = fs,
                        totalMb = total,
                        freeMb = free,
                        isUsb = !isStorage,
                        isExt4 = fs.equals("ext4", ignoreCase = true) || internalUsable,
                        isInternalStorage = isStorage
                    )
                )
            }

            val partObj = dev.optJSONObject("partition")
            val partArr = dev.optJSONArray("partition")
            when {
                partObj != null -> partObj.keys().forEach { uuidKey ->
                    val p = partObj.optJSONObject(uuidKey) ?: return@forEach
                    addPart(uuidKey, p)
                }
                partArr != null -> for (i in 0 until partArr.length()) {
                    val p = partArr.optJSONObject(i) ?: continue
                    addPart(p.optString("uuid", "$devName-$i"), p)
                }
                else -> addPart(dev.optString("uuid", devName), dev)
            }
        }

        if (trimmed.startsWith("[")) {
            val arr = runCatching { JSONArray(trimmed) }.getOrNull() ?: return result
            for (i in 0 until arr.length()) {
                val dev = arr.optJSONObject(i) ?: continue
                val devName = dev.optString("name", dev.optString("label", "MEDIA$i"))
                addDevice(devName, dev)
            }
            return result
        }

        val root = runCatching { JSONObject(trimmed) }.getOrNull() ?: return result
        val mediaArr = root.optJSONArray("media")
        if (mediaArr != null) {
            for (i in 0 until mediaArr.length()) {
                val dev = mediaArr.optJSONObject(i) ?: continue
                val devName = dev.optString("name", dev.optString("label", "MEDIA$i"))
                addDevice(devName, dev)
            }
            return result
        }
        val mediaObj = root.optJSONObject("media") ?: root
        mediaObj.keys().forEach { devName ->
            val dev = mediaObj.optJSONObject(devName) ?: return@forEach
            addDevice(devName, dev)
        }
        return result
    }

    suspend fun enableWebdavAndSsh(host: String, user: String, pass: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val s = RciSession(host, user, pass)
            s.ensureAuth()
            val cmds = listOf(
                "user $user tag opt",
                "ip http webdav",
                "ip http webdav enable",
                "ip http webdav security-level private",
                "service cifs",
                "system configuration save"
            )
            s.parseCli(cmds)
            "WebDAV, SMB и права OPKG (tag opt) включены и сохранены."
        }
    }

    suspend fun kickEntwareOnline(
        host: String,
        user: String,
        pass: String,
        diskId: String,
        installerUrl: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val s = RciSession(host, user, pass)
            s.ensureAuth()
            s.parseCli(listOf(
                "user $user tag opt",
                "no opkg dns-override",
                "opkg disk $diskId $installerUrl",
                "opkg initrc /opt/etc/init.d/rc.unslung",
                "system configuration save"
            ))
            "Онлайн-пинок Entware отправлен ($diskId). Жду распаковки и SSH :222..."
        }
    }

    suspend fun kickEntwareLocal(host: String, user: String, pass: String, diskId: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val s = RciSession(host, user, pass)
            s.ensureAuth()
            s.parseCli(listOf(
                "user $user tag opt",
                "no opkg dns-override",
                "no opkg disk",
                "opkg disk $diskId",
                "opkg initrc /opt/etc/init.d/rc.unslung",
                "system configuration save"
            ))
            "Повторный пинок Entware на $diskId выполнен!"
        }
    }

    suspend fun rebootRouter(host: String, user: String, pass: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val s = RciSession(host, user, pass)
            s.ensureAuth()
            runCatching { s.parseCli(listOf("system configuration save"), readTimeoutMs = 10000) }
            runCatching { s.parseCli(listOf("system reboot"), readTimeoutMs = 5000) }
            "Команда перезагрузки отправлена роутеру! Подождите 1–2 минуты."
        }
    }

    suspend fun fetchArpDevices(host: String, user: String, pass: String): Result<List<Pair<String, String>>> = withContext(Dispatchers.IO) {
        runCatching {
            val s = RciSession(host, user, pass)
            s.ensureAuth()
            val nameByMac = mutableMapOf<String, String>()
            val ipByMac = mutableMapOf<String, String>()
            val hsRaw = runCatching { s.request("/rci/show/ip/hotspot") }.getOrDefault("").trim()
            if (hsRaw.startsWith("{")) {
                val hsArr = runCatching { JSONObject(hsRaw).optJSONArray("host") }.getOrNull()
                if (hsArr != null) {
                    for (i in 0 until hsArr.length()) {
                        val h = hsArr.optJSONObject(i) ?: continue
                        val mac = h.optString("mac", "").trim().lowercase()
                        val ip = h.optString("ip", "").trim()
                        val nm = h.optString("name", h.optString("hostname", "")).trim()
                        if (mac.contains(":")) {
                            if (nm.isNotBlank()) nameByMac[mac] = nm
                            if (ip.isNotBlank()) ipByMac[mac] = ip
                        }
                    }
                }
            }

            val raw = s.request("/rci/show/ip/arp").trim()
            val list = mutableListOf<Pair<String, String>>()
            val seen = mutableSetOf<String>()
            fun addEntry(macRaw: String, ipRaw: String, nmRaw: String) {
                val mac = macRaw.trim().lowercase()
                if (!mac.contains(":") || !seen.add(mac)) return
                val ip = ipRaw.trim().ifBlank { ipByMac[mac].orEmpty() }
                val nm = nmRaw.trim().ifBlank { nameByMac[mac].orEmpty() }
                if (ip.isBlank() && nm.isBlank()) return
                list.add(mac to listOfNotNull(ip.ifBlank { null }, nm.ifBlank { null }).joinToString(" • "))
            }

            if (raw.startsWith("[")) {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    addEntry(o.optString("mac", ""), o.optString("ip", ""), o.optString("name", o.optString("hostname", "")))
                }
            } else if (raw.startsWith("{")) {
                val root = JSONObject(raw)
                root.keys().forEach { k ->
                    val o = root.optJSONObject(k) ?: return@forEach
                    addEntry(o.optString("mac", k), o.optString("ip", ""), o.optString("name", o.optString("hostname", "")))
                }
            }
            ipByMac.forEach { (mac, ip) -> addEntry(mac, ip, "") }
            list
        }
    }

    suspend fun runCli(host: String, user: String, pass: String, cmds: List<String>): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val s = RciSession(host, user, pass)
            s.ensureAuth()
            s.parseCli(cmds)
        }
    }
}
