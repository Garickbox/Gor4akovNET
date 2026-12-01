package ru.garickbox.gor4akovnet

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import gboxcore.Gboxcore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class ReadOnlyTab(val label: String) {
    OVERVIEW("Обзор"),
    SERVICES("Сервисы"),
    CLIENTS("Устройства"),
    LOGS("Логи и DNS")
}

@Composable
fun MonitorPanelScreen(
    prefs: Prefs,
    passport: RouterPassport?
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val host = prefs.routerHost.ifBlank { "192.168.1.1" }
    val sshPort = prefs.sshPort
    val wpPort = prefs.webpanelPort
    val aghPort = prefs.adguardPort
    val ngPort = prefs.nginxPort

    var activeTab by remember { mutableStateOf(ReadOnlyTab.OVERVIEW) }
    var loading by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf("") }

    var dash by remember { mutableStateOf<SystemStats?>(null) }
    var svc by remember { mutableStateOf<ServiceStatus?>(null) }
    var clients by remember { mutableStateOf<List<ClientHost>>(emptyList()) }
    var logSource by remember { mutableStateOf("agh") }
    var logText by remember { mutableStateOf("") }
    var probeText by remember { mutableStateOf("") }

    fun openBrowser(url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { errorMsg = "Не удалось открыть $url" }
    }

    fun refreshCurrent() {
        scope.launch {
            loading = true
            errorMsg = ""
            try {
                when (activeTab) {
                    ReadOnlyTab.OVERVIEW, ReadOnlyTab.SERVICES -> {
                        val dRaw = withContext(Dispatchers.IO) {
                            Gboxcore.runRouterSSH(host, sshPort, prefs.sshUser, prefs.sshPass, GboxScripts.DASHBOARD_SCRIPT)
                        }
                        dRaw.lines().firstOrNull { it.startsWith("DASH|") }?.split("|")?.let { p ->
                            if (p.size >= 18) {
                                dash = SystemStats(
                                    cpuPct = p[1].toIntOrNull() ?: 0,
                                    ramUsedMb = p[2].toIntOrNull() ?: 0,
                                    ramTotalMb = p[3].toIntOrNull() ?: 0,
                                    swapUsedMb = p[4].toIntOrNull() ?: 0,
                                    swapTotalMb = p[5].toIntOrNull() ?: 0,
                                    tempCpuC = p[6].toIntOrNull() ?: 0,
                                    conntrackCur = p[7].toIntOrNull() ?: 0,
                                    conntrackMax = p[8].toIntOrNull() ?: 0,
                                    loadAvg = p[9],
                                    uptimeStr = "${p[10]}д ${p[11]}ч ${p[12]}м",
                                    optFreeMb = p[13].toIntOrNull() ?: 0,
                                    optTotalMb = p[14].toIntOrNull() ?: 0,
                                    optMount = p[15],
                                    arch = p[16],
                                    hostname = p[17],
                                    firmware = p.getOrElse(18) { "-" }
                                )
                            }
                        }

                        val sRaw = withContext(Dispatchers.IO) {
                            Gboxcore.runRouterSSH(host, sshPort, prefs.sshUser, prefs.sshPass, GboxScripts.serviceRadarScript(wpPort, ngPort))
                        }
                        sRaw.lines().firstOrNull { it.startsWith("SVC|") }?.split("|")?.let { p ->
                            if (p.size >= 16) {
                                svc = ServiceStatus(
                                    entwareOk = p[1] == "1",
                                    z2kInstalled = p[2] == "1",
                                    z2kRunning = p[3] == "1",
                                    z2kMode = p[4],
                                    nfqwsCount = p[5].toIntOrNull() ?: 0,
                                    iptablesRules = p[6].toIntOrNull() ?: 0,
                                    webpanelRunning = p[7] == "1",
                                    aghInstalled = p[8] == "1",
                                    aghRunning = p[9] == "1",
                                    aghDnsOverride = p[10] == "1",
                                    warpInstalled = p[11] == "1",
                                    warpRunning = p[12] == "1",
                                    tgProxyRunning = p[13] == "1",
                                    nginxRunning = p[14] == "1",
                                    dropbearRunning = p[15] == "1"
                                )
                            }
                        }
                    }

                    ReadOnlyTab.CLIENTS -> {
                        val cRaw = withContext(Dispatchers.IO) {
                            Gboxcore.runRouterSSH(host, sshPort, prefs.sshUser, prefs.sshPass, GboxScripts.CLIENTS_SCRIPT)
                        }
                        clients = cRaw.lines().filter { it.startsWith("HOST|") }.mapNotNull { line ->
                            val p = line.split("|")
                            if (p.size >= 8) {
                                ClientHost(
                                    mac = p[1],
                                    ip = p[2],
                                    name = p[3],
                                    segment = p[4],
                                    policy = p[5],
                                    isOnline = p[6] == "1",
                                    isStaticDhcp = p[7] == "1"
                                )
                            } else null
                        }
                    }

                    ReadOnlyTab.LOGS -> {
                        logText = withContext(Dispatchers.IO) {
                            Gboxcore.runRouterSSH(host, sshPort, prefs.sshUser, prefs.sshPass, GboxScripts.readLogScript(logSource))
                        }
                    }
                }
            } catch (e: Throwable) {
                errorMsg = "Нет связи с SSH $host:$sshPort (${e.message})"
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(activeTab, logSource) {
        refreshCurrent()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Монитор (Только чтение)", color = DeckColors.Text, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text("SSH $host:$sshPort • Режим наблюдения без изменений", color = DeckColors.Muted, fontSize = 11.5.sp)
            }
            IconButton(onClick = { refreshCurrent() }, enabled = !loading) {
                Icon(Icons.Outlined.Refresh, contentDescription = "Обновить", tint = DeckColors.Emerald)
            }
        }

        if (loading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = DeckColors.Emerald)
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ReadOnlyTab.entries.forEach { tab ->
                val sel = activeTab == tab
                Surface(
                    onClick = { activeTab = tab },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(8.dp),
                    color = if (sel) DeckColors.Sky.copy(0.2f) else DeckColors.Card,
                    border = BorderStroke(1.dp, if (sel) DeckColors.Sky else DeckColors.Border)
                ) {
                    Text(
                        text = tab.label,
                        color = if (sel) DeckColors.Sky else DeckColors.Muted,
                        fontSize = 11.sp,
                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                        modifier = Modifier.padding(vertical = 8.dp).fillMaxWidth(),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        maxLines = 1
                    )
                }
            }
        }

        if (errorMsg.isNotBlank()) {
            Surface(color = DeckColors.Rose.copy(0.12f), shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, DeckColors.Rose.copy(0.45f))) {
                Text(errorMsg, color = DeckColors.Rose, fontSize = 12.sp, modifier = Modifier.padding(10.dp).fillMaxWidth())
            }
        }

        when (activeTab) {
            ReadOnlyTab.OVERVIEW -> {
                val d = dash
                DeckCard(borderColor = DeckColors.Emerald.copy(0.4f)) {
                    Text(
                        "${passport?.model ?: d?.hostname ?: "Роутер"} (${d?.firmware ?: passport?.ndmsTitle ?: "-"})",
                        color = DeckColors.Text,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    if (d == null) {
                        Text("Загрузка телеметрии с роутера...", color = DeckColors.Muted, fontSize = 12.sp)
                    } else {
                        MetricRow("CPU / Температура", "${d.cpuPct}% • ${if (d.tempCpuC > 0) "${d.tempCpuC}°C" else "—"} (load ${d.loadAvg})")
                        MetricRow("RAM / Swap", "${d.ramUsedMb} / ${d.ramTotalMb} МБ (swap ${d.swapUsedMb}/${d.swapTotalMb} МБ)")
                        MetricRow("Conntrack", "${d.conntrackCur} / ${d.conntrackMax}")
                        MetricRow("Аптайм", d.uptimeStr)
                        MetricRow("Флешка /opt", "Свободно ${d.optFreeMb} МБ из ${d.optTotalMb} МБ (${d.arch})")
                    }
                }

                svc?.let { s ->
                    DeckCard {
                        Text("Сводка служб", color = DeckColors.Text, fontWeight = FontWeight.Bold, fontSize = 14.5.sp)
                        ReadOnlyStatusRow("Entware (/opt)", s.entwareOk)
                        ReadOnlyStatusRow("zapret2 (nfqws2, правил: ${s.iptablesRules})", s.z2kRunning)
                        ReadOnlyStatusRow("z2k WebPanel (:$wpPort)", s.webpanelRunning)
                        ReadOnlyStatusRow("AdGuard Home (:$aghPort / :53)", s.aghRunning)
                        ReadOnlyStatusRow("opkg dns-override", s.aghDnsOverride)
                        ReadOnlyStatusRow("Cloudflare WARP", s.warpRunning)
                        ReadOnlyStatusRow("Telegram tunnel (:1443)", s.tgProxyRunning)
                        ReadOnlyStatusRow("Сайт nginx (:$ngPort)", s.nginxRunning)
                    }
                }
            }

            ReadOnlyTab.SERVICES -> {
                val s = svc
                DeckCard {
                    Text("Активные службы и порты", color = DeckColors.Text, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    if (s == null) {
                        Text("Нет данных", color = DeckColors.Muted, fontSize = 12.sp)
                    } else {
                        ReadOnlyStatusRow("Dropbear SSH (:$sshPort)", s.dropbearRunning)
                        ReadOnlyStatusRow("nfqws2 (${s.z2kMode})", s.z2kRunning)
                        ReadOnlyStatusRow("z2k-webpanel (:$wpPort)", s.webpanelRunning)
                        ReadOnlyStatusRow("AdGuard Home (:$aghPort)", s.aghRunning)
                        ReadOnlyStatusRow("WARP туннель", s.warpRunning)
                        ReadOnlyStatusRow("nginx сайт (:$ngPort)", s.nginxRunning)
                    }
                }

                DeckCard(borderColor = DeckColors.Sky.copy(0.45f)) {
                    Text("Веб-интерфейсы (только просмотр в браузере)", color = DeckColors.Sky, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { openBrowser("http://$host") }, modifier = Modifier.weight(1f)) {
                            Text("Роутер", fontSize = 12.sp)
                        }
                        OutlinedButton(onClick = { openBrowser("http://$host:$wpPort") }, modifier = Modifier.weight(1f)) {
                            Text("z2k :$wpPort", fontSize = 12.sp)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { openBrowser("http://$host:$aghPort") }, modifier = Modifier.weight(1f)) {
                            Text("AdGuard :$aghPort", fontSize = 12.sp)
                        }
                        OutlinedButton(onClick = { openBrowser("http://$host:$ngPort") }, modifier = Modifier.weight(1f)) {
                            Text("Сайт :$ngPort", fontSize = 12.sp)
                        }
                    }
                }
            }

            ReadOnlyTab.CLIENTS -> {
                DeckCard {
                    Text("Клиенты сети (${clients.size})", color = DeckColors.Text, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    if (clients.isEmpty()) {
                        Text("Список устройств пуст или загружается...", color = DeckColors.Muted, fontSize = 12.sp)
                    } else {
                        clients.sortedByDescending { it.isOnline }.forEach { c ->
                            Surface(
                                color = DeckColors.CardAlt,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, if (c.isOnline) DeckColors.Emerald.copy(0.4f) else DeckColors.Border)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(c.name, color = DeckColors.Text, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                        Text("${c.ip} • ${c.mac}", color = DeckColors.Sky, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                                        Text("${c.segment}${if (c.isStaticDhcp) " • Статический IP" else ""}", color = DeckColors.Muted, fontSize = 11.sp)
                                    }
                                    StatusTag(if (c.isOnline) "ОНЛАЙН" else "ОФФЛАЙН", if (c.isOnline) DeckColors.Emerald else DeckColors.Muted)
                                }
                            }
                        }
                    }
                }
            }

            ReadOnlyTab.LOGS -> {
                DeckCard {
                    Text("Журналы (Только чтение)", color = DeckColors.Text, fontWeight = FontWeight.Bold, fontSize = 14.5.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("agh" to "AdGuard", "z2k" to "Zapret2", "nginx" to "nginx", "sys" to "Syslog").forEach { (k, lbl) ->
                            FilterChip(
                                selected = logSource == k,
                                onClick = { logSource = k },
                                label = { Text(lbl, fontSize = 11.sp) }
                            )
                        }
                    }
                    Surface(color = DeckColors.Bg, shape = RoundedCornerShape(8.dp)) {
                        SelectionContainer {
                            Text(
                                text = logText.ifBlank { "Лог пуст" }.takeLast(5000),
                                color = DeckColors.Text,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.5.sp,
                                modifier = Modifier.padding(10.dp).fillMaxWidth()
                            )
                        }
                    }
                }

                DeckCard {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Проверка DNS и сайтов", color = DeckColors.Sky, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    loading = true
                                    probeText = withContext(Dispatchers.IO) {
                                        runCatching {
                                            Gboxcore.runRouterSSH(host, sshPort, prefs.sshUser, prefs.sshPass, GboxScripts.VERIFY_BYPASS_SCRIPT)
                                        }.getOrElse { "Ошибка теста: ${it.message}" }
                                    }
                                    loading = false
                                }
                            },
                            enabled = !loading
                        ) {
                            Text("Замерить", fontSize = 11.5.sp)
                        }
                    }
                    if (probeText.isNotBlank()) {
                        Surface(color = DeckColors.Bg, shape = RoundedCornerShape(8.dp)) {
                            SelectionContainer {
                                Text(
                                    text = probeText,
                                    color = DeckColors.Emerald,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(10.dp).fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = DeckColors.Muted, fontSize = 12.sp)
        Text(value, color = DeckColors.Text, fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ReadOnlyStatusRow(label: String, active: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = DeckColors.Text, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
        StatusTag(if (active) "РАБОТАЕТ" else "ВЫКЛ", if (active) DeckColors.Emerald else DeckColors.Muted)
    }
}
