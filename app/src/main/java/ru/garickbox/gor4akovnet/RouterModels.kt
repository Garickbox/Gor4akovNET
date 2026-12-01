package ru.garickbox.gor4akovnet

enum class CompatLevel {
    FULL,
    USB_ONLY,
    UNSUPPORTED,
    UNKNOWN
}

data class StorageMedia(
    val name: String,
    val label: String,
    val uuid: String,
    val fsType: String,
    val totalMb: Long,
    val freeMb: Long,
    val isUsb: Boolean,
    val isExt4: Boolean,
    val isInternalStorage: Boolean
)

data class RouterPassport(
    val host: String,
    val model: String = "Неизвестная модель",
    val hwId: String = "",
    val ndmsTitle: String = "",
    val ndmsMajor: Int = 0,
    val ndmsMinor: Int = 0,
    val cpuArch: String = "",
    val entwareArch: String = "aarch64-k3.10",
    val entwareInstaller: String = "aarch64-installer.tar.gz",
    val compatLevel: CompatLevel = CompatLevel.UNKNOWN,
    val compatReason: String = "",
    val ramTotalMb: Int = 0,
    val cpuCount: Int = 0,
    val uptimeSec: Long = 0L,
    val mediaList: List<StorageMedia> = emptyList(),
    val components: Set<String> = emptySet(),
    val hasOpkgComp: Boolean = false,
    val hasNetfilterComp: Boolean = false,
    val hasExtComp: Boolean = false,
    val hasWebdavComp: Boolean = false,
    val hasSshComp: Boolean = false,
    val hasSmbComp: Boolean = false,
    val webdavPort: Int = 0,
    val opkgDisk: String = "",
    val opkgInitrc: String = "",
    val ssh222Open: Boolean = false,
    val ssh22Open: Boolean = false,
    val agh3000Open: Boolean = false,
    val webpanel8088Open: Boolean = false,
    val wanOnline: Boolean = false
)

data class SystemStats(
    val cpuPct: Int = 0,
    val ramUsedMb: Int = 0,
    val ramTotalMb: Int = 0,
    val swapUsedMb: Int = 0,
    val swapTotalMb: Int = 0,
    val tempCpuC: Int = 0,
    val conntrackCur: Int = 0,
    val conntrackMax: Int = 0,
    val loadAvg: String = "0.00",
    val uptimeStr: String = "-",
    val optFreeMb: Int = 0,
    val optTotalMb: Int = 0,
    val optMount: String = "-",
    val arch: String = "-",
    val hostname: String = "-",
    val firmware: String = "-"
)

data class ServiceStatus(
    val entwareOk: Boolean = false,
    val z2kInstalled: Boolean = false,
    val z2kRunning: Boolean = false,
    val z2kMode: String = "-",
    val nfqwsCount: Int = 0,
    val iptablesRules: Int = 0,
    val webpanelRunning: Boolean = false,
    val aghInstalled: Boolean = false,
    val aghRunning: Boolean = false,
    val aghDnsOverride: Boolean = false,
    val warpInstalled: Boolean = false,
    val warpRunning: Boolean = false,
    val tgProxyRunning: Boolean = false,
    val nginxRunning: Boolean = false,
    val dropbearRunning: Boolean = false
)

data class ClientHost(
    val mac: String,
    val ip: String,
    val name: String,
    val segment: String,
    val policy: String,
    val isOnline: Boolean,
    val isStaticDhcp: Boolean
)

object CompatibilityMatrix {
    private val AARCH64_MODELS = setOf(
        "KN-1012", "NC-1012", "KN-1811", "KN-2710", "KN-3510", "KN-3811", "KN-3812",
        "KN-3911", "KN-4710", "KN-4910", "KN-1912"
    )
    private val MIPSEL_MODELS = setOf(
        "KN-1010", "KN-1011", "KN-1810", "KN-1910", "KN-1913", "KN-2310", "KN-2311",
        "KN-2610", "KN-2910", "KN-3010", "KN-3012", "KN-3710", "KN-3711", "KN-3810",
        "KN-1710", "KN-1711", "KN-1713", "KN-1610", "KN-1611", "KN-1613"
    )
    private val MIPS_MODELS = setOf(
        "KN-2010", "KN-2011", "KN-2012", "KN-2110", "KN-2111", "KN-2112",
        "KN-2210", "KN-2211", "KN-2410", "KN-2510", "KN-3610"
    )

    fun resolveArch(hwId: String, model: String, rawArch: String): Pair<String, String> {
        val hay = "$hwId $model $rawArch".uppercase()
        return when {
            hay.contains("AARCH64") || hay.contains("ARM64") || AARCH64_MODELS.any { hay.contains(it) } ->
                "aarch64-k3.10" to "aarch64-installer.tar.gz"
            hay.contains("MIPSEL") || MIPSEL_MODELS.any { hay.contains(it) } ->
                "mipselsf-k3.4" to "mipsel-installer.tar.gz"
            hay.contains("MIPS") || MIPS_MODELS.any { hay.contains(it) } ->
                "mipssf-k3.4" to "mips-installer.tar.gz"
            else -> "aarch64-k3.10" to "aarch64-installer.tar.gz"
        }
    }

    fun evaluate(
        major: Int,
        minor: Int,
        hasUsb: Boolean,
        hasInternalOpkg: Boolean,
        mediaProbed: Boolean = true,
        sshAlreadyUp: Boolean = false
    ): Pair<CompatLevel, String> {
        if (!mediaProbed && !sshAlreadyUp) {
            return CompatLevel.UNKNOWN to
                "Не удалось прочитать список накопителей по RCI. Проверьте USB-диск на шаге 3."
        }
        if (!hasUsb && !hasInternalOpkg && !sshAlreadyUp) {
            return CompatLevel.UNSUPPORTED to
                "USB-накопитель (ext4) не обнаружен. Подготовьте флешку на шаге 3."
        }
        if (!hasUsb && hasInternalOpkg) {
            return CompatLevel.USB_ONLY to
                "USB не найден. Доступна только внутренняя память, но для AdGuard Home / z2k лучше USB ext4."
        }
        if (major >= 4) {
            return CompatLevel.FULL to
                "Netcraze / KeeneticOS $major.$minor: полная поддержка (USB ext4 + OPKG + Netfilter)."
        }
        if (major == 3 && minor >= 7) {
            return CompatLevel.FULL to
                "KeeneticOS $major.$minor: полная поддержка."
        }
        if (sshAlreadyUp) {
            return CompatLevel.FULL to
                "Entware SSH :222 уже запущен — можно сразу ставить пакеты и следить в Мониторе."
        }
        return CompatLevel.USB_ONLY to
            "Прошивка $major.$minor: рекомендуется USB-флешка в ext4."
    }
}
