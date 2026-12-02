package ru.garickbox.gor4akovnet

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import gboxcore.Gboxcore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class PendingConfirm(
    val title: String,
    val message: String,
    val detail: String = "",
    val isDanger: Boolean = false,
    val confirmLabel: String = "Подтвердить и выполнить",
    val onConfirm: () -> Unit
)

private fun isValidIpv4(ip: String): Boolean {
    val parts = ip.trim().split(".")
    if (parts.size != 4) return false
    return parts.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true }
}

@Composable
fun GuideWizardScreen(
    prefs: Prefs,
    passport: RouterPassport?,
    onPassportUpdated: (RouterPassport) -> Unit,
    onOpenMonitor: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    var step by remember { mutableIntStateOf(prefs.wizardStep.coerceIn(0, 6)) }
    fun setStep(s: Int) {
        step = s.coerceIn(0, 6)
        prefs.wizardStep = step
    }

    var host by remember { mutableStateOf(prefs.routerHost.ifBlank { RciClient.detectDefaultGateway(context) }) }
    var rciUser by remember { mutableStateOf(prefs.rciUser) }
    var rciPass by remember { mutableStateOf(prefs.rciPass) }
    var showRciPass by remember { mutableStateOf(false) }

    var sshPortStr by remember { mutableStateOf(prefs.sshPort.toString()) }
    var sshUser by remember { mutableStateOf(prefs.sshUser) }
    var sshPass by remember { mutableStateOf(prefs.sshPass) }
    var showSshPass by remember { mutableStateOf(false) }

    var wpPortStr by remember { mutableStateOf(prefs.webpanelPort.toString()) }
    var aghPortStr by remember { mutableStateOf(prefs.adguardPort.toString()) }
    var nginxPortStr by remember { mutableStateOf(prefs.nginxPort.toString()) }
    var keendnsProxy by remember { mutableStateOf(prefs.keendnsProxy) }
    var deviceMac by remember { mutableStateOf(prefs.deviceMac) }
    var deviceStaticIp by remember { mutableStateOf(prefs.deviceStaticIp) }
    var targetLanIp by remember { mutableStateOf(prefs.targetLanIp) }

    var optAdguard by remember { mutableStateOf(prefs.optAdguard) }
    var optWarp by remember { mutableStateOf(prefs.optWarp) }
    var optNginx by remember { mutableStateOf(prefs.optNginx) }

    var customSshLine by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf("") }
    var logOut by remember { mutableStateOf("") }
    var pendingConfirm by remember { mutableStateOf<PendingConfirm?>(null) }
    var arpDevices by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var showArpPicker by remember { mutableStateOf(false) }

    fun appendLog(line: String) {
        logOut = if (logOut.isBlank()) line else "$logOut\n$line"
    }

    fun openUrl(url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { errorMsg = "Не удалось открыть: $url" }
    }

    fun probeRouter(autoAdvance: Boolean = false) {
        scope.launch {
            busy = true
            errorMsg = ""
            statusMsg = "Подключаюсь к $host по RCI..."
            prefs.routerHost = host
            prefs.rciUser = rciUser
            prefs.rciPass = rciPass
            val res = RciClient.probePassport(host, rciUser, rciPass)
            res.onSuccess { p ->
                onPassportUpdated(p)
                statusMsg = "Связь ОК: ${p.model} (${p.ndmsTitle}, ${p.entwareArch})"
                if (autoAdvance) {
                    val next = when {
                        p.ssh222Open && p.webpanel8088Open -> 6
                        p.ssh222Open -> 4
                        p.hasOpkgComp && p.hasNetfilterComp && p.mediaList.any { it.isExt4 } -> 3
                        p.hasOpkgComp && p.hasNetfilterComp -> 2
                        else -> 1
                    }
                    setStep(next)
                }
            }.onFailure {
                errorMsg = it.message ?: "Нет ответа от $host"
                statusMsg = ""
            }
            busy = false
        }
    }

    val stepNames = listOf(
        "1. Вход",
        "2. Модули",
        "3. USB",
        "4. Пинок",
        "5. Софт",
        "6. IP 1.1",
        "7. Финал"
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            stepNames.forEachIndexed { idx, label ->
                val active = step == idx
                Surface(
                    onClick = { setStep(idx) },
                    shape = RoundedCornerShape(8.dp),
                    color = if (active) DeckColors.Emerald.copy(alpha = 0.2f) else DeckColors.Card,
                    border = BorderStroke(1.dp, if (active) DeckColors.Emerald else DeckColors.Border)
                ) {
                    Text(
                        text = label,
                        color = if (active) DeckColors.Emerald else DeckColors.Muted,
                        fontSize = 11.5.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }
            }
        }

        if (statusMsg.isNotBlank()) {
            Surface(
                color = DeckColors.Emerald.copy(0.12f),
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, DeckColors.Emerald.copy(0.45f))
            ) {
                Text(statusMsg, color = DeckColors.Emerald, fontSize = 12.sp, modifier = Modifier.padding(10.dp).fillMaxWidth())
            }
        }
        if (errorMsg.isNotBlank()) {
            Surface(
                color = DeckColors.Rose.copy(0.12f),
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, DeckColors.Rose.copy(0.45f))
            ) {
                Text(errorMsg, color = DeckColors.Rose, fontSize = 12.sp, modifier = Modifier.padding(10.dp).fillMaxWidth())
            }
        }

        when (step) {
            0 -> {
                DeckCard(borderColor = DeckColors.Emerald.copy(0.45f)) {
                    Text("Шаг 1. Вход в стоковый роутер", color = DeckColors.Text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(
                        "Чистый Netcraze Giga (NC-1012) после сброса заводится на 192.169.1.1.\n" +
                            "Имя Wi-Fi и код сети (пароль) указаны на наклейке снизу роутера. Сначала подключитесь к Wi-Fi и задайте пароль админа в браузере, затем войдите здесь.",
                        color = DeckColors.Muted,
                        fontSize = 12.5.sp
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AssistChip(onClick = { host = "192.169.1.1" }, label = { Text("192.169.1.1 (Сток)") })
                        AssistChip(onClick = { host = "192.168.1.1" }, label = { Text("192.168.1.1") })
                        AssistChip(
                            onClick = {
                                scope.launch {
                                    busy = true
                                    host = RciClient.autoFindRouterIp(context)
                                    statusMsg = "Найден IP роутера: $host"
                                    busy = false
                                }
                            },
                            label = { Text("Автопоиск") }
                        )
                    }

                    OutlinedTextField(
                        value = host,
                        onValueChange = { host = it },
                        label = { Text("Текущий IP роутера") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = rciUser,
                        onValueChange = { rciUser = it },
                        label = { Text("Логин (admin)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = rciPass,
                        onValueChange = { rciPass = it },
                        label = { Text("Пароль от веб-интерфейса / наклейки") },
                        singleLine = true,
                        visualTransformation = if (showRciPass) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showRciPass = !showRciPass }) {
                                Icon(if (showRciPass) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, null)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { openUrl("http://$host") },
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Открыть UI")
                        }
                        Button(
                            onClick = { probeRouter(autoAdvance = false) },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            if (busy) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            else Icon(Icons.Outlined.Router, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Проверить связь по RCI")
                        }
                    }

                    if (passport != null) {
                        StatusTag("${passport.model} • ${passport.ndmsTitle} • ${passport.entwareArch}", DeckColors.Emerald)
                        if (passport.ssh222Open || passport.webpanel8088Open || passport.agh3000Open) {
                            Surface(
                                color = DeckColors.Sky.copy(0.12f),
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, DeckColors.Sky.copy(0.5f))
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        "Система уже настроена (SSH :222 / службы активны). Для безопасного просмотра без изменений перейдите в «Монитор» — любые изменения в мастере защищены подтверждением.",
                                        color = DeckColors.Sky,
                                        fontSize = 12.sp
                                    )
                                    OutlinedButton(
                                        onClick = onOpenMonitor,
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(8.dp)
                                    ) {
                                        Text("Открыть безопасный Монитор (Read-Only)")
                                    }
                                }
                            }
                        }
                        Button(
                            onClick = { setStep(1) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = DeckColors.Sky)
                        ) {
                            Text("Дальше -> Шаг 2: Компоненты и инструкция Netcraze")
                        }
                    }
                }
            }

            1 -> {
                val p = passport
                DeckCard(borderColor = DeckColors.Sky.copy(0.45f)) {
                    Text("Шаг 2. Компоненты прошивки + Перезагрузка #1", color = DeckColors.Text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(
                        "Откройте веб-интерфейс роутера -> Управление -> Общие настройки -> Изменить набор компонентов и отметьте:",
                        color = DeckColors.Muted,
                        fontSize = 12.5.sp
                    )
                    Text(
                        "• Поддержка открытых пакетов (OPKG)\n" +
                            "• Модули ядра подсистемы Netfilter\n" +
                            "• Файловая система Ext (для ext4)\n" +
                            "• Сервер WebDAV (и по желанию Сервер SSH / SMB)",
                        color = DeckColors.Text,
                        fontSize = 12.5.sp
                    )

                    Surface(color = DeckColors.Amber.copy(0.14f), shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, DeckColors.Amber.copy(0.5f))) {
                        Text(
                            "ПЕРЕЗАГРУЗКА #1: После нажатия «Установить» в интерфейсе роутер сам уйдёт в перезагрузку на 1–2 минуты. Дождитесь Wi-Fi и нажмите «Проверить компоненты».",
                            color = DeckColors.Amber,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(10.dp)
                        )
                    }

                    ComponentStatusRow("OPKG (Поддержка открытых пакетов)", p?.hasOpkgComp == true)
                    ComponentStatusRow("Netfilter (Модули ядра для zapret2)", p?.hasNetfilterComp == true)
                    ComponentStatusRow("Ext (Поддержка ext4)", p?.hasExtComp == true)
                    ComponentStatusRow("WebDAV (Для создания /install/архив)", p?.hasWebdavComp == true)

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { openUrl(GboxHelp.NETCRAZE_OPKG_DOC_URL) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Справка 20980", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = { openUrl("http://$host/#controlPanel/components") },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Компоненты UI", fontSize = 12.sp)
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                pendingConfirm = PendingConfirm(
                                    title = "Включить WebDAV и SMB по RCI?",
                                    message = "Роутер изменит настройки HTTP WebDAV, откроет CIFS/SMB, выдаст пользователю '$rciUser' тег 'opt' и сохранит конфиг в память.",
                                    detail = "Роутер: $host\nКоманды:\nuser $rciUser tag opt\nip http webdav / enable / private\nservice cifs\nsystem configuration save",
                                    isDanger = false,
                                    confirmLabel = "Включить и сохранить"
                                ) {
                                    scope.launch {
                                        busy = true
                                        errorMsg = ""
                                        val res = RciClient.enableWebdavAndSsh(host, rciUser, rciPass)
                                        res.onSuccess { statusMsg = it; probeRouter(false) }
                                            .onFailure { errorMsg = it.message ?: "Ошибка RCI" }
                                        busy = false
                                    }
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Вкл. WebDAV по RCI", fontSize = 12.sp)
                        }
                        Button(
                            onClick = { probeRouter(false) },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Проверить компоненты", fontSize = 12.sp)
                        }
                    }

                    Button(
                        onClick = { setStep(2) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = DeckColors.Sky)
                    ) {
                        Text("Дальше -> Шаг 3: Флешка (FAT на ПК -> ext4)")
                    }
                }
            }

            2 -> {
                val media = passport?.mediaList.orEmpty()
                DeckCard(borderColor = DeckColors.Emerald.copy(0.45f)) {
                    Text("Шаг 3. Подготовка USB-флешки", color = DeckColors.Text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(
                        "1. Отформатируйте флешку на ПК в FAT32 (чтобы очистить разделы и проверить носитель).\n" +
                            "2. Вставьте флешку в USB-порт роутера.\n" +
                            "3. В веб-интерфейсе роутера (Приложения -> USB-устройства) отформатируйте её в ext4 (требование Netcraze 20980 для Linux-прав AdGuard и Zapret2).",
                        color = DeckColors.Muted,
                        fontSize = 12.5.sp
                    )

                    if (media.isEmpty()) {
                        StatusTag("ФЛЕШКА НЕ ОБНАРУЖЕНА", DeckColors.Amber)
                    } else {
                        media.forEach { m ->
                            val ok = (m.isUsb && m.isExt4) || (m.isInternalStorage && (m.freeMb >= 32 || m.totalMb >= 64))
                            Surface(
                                color = DeckColors.CardAlt,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, if (ok) DeckColors.Emerald.copy(0.45f) else DeckColors.Amber.copy(0.55f))
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("${m.name} (${m.label})", color = DeckColors.Text, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                        Text("ФС: ${m.fsType.ifBlank { "-" }} • Свободно ${m.freeMb}/${m.totalMb} МБ • UUID: ${m.uuid}", color = DeckColors.Muted, fontSize = 11.sp)
                                    }
                                    val badge = when {
                                        m.isInternalStorage && !ok -> "MTD ${m.totalMb} МБ"
                                        ok -> "EXT4 OK"
                                        else -> "НУЖЕН EXT4"
                                    }
                                    StatusTag(badge, if (ok) DeckColors.Emerald else DeckColors.Amber)
                                }
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { openUrl("http://$host") },
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Меню роутера")
                        }
                        Button(
                            onClick = { probeRouter(false) },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Проверить USB")
                        }
                    }

                    Button(
                        onClick = { setStep(3) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = DeckColors.Sky)
                    ) {
                        Text("Дальше -> Шаг 4: /install/архив и Пинок Entware")
                    }
                }
            }

            3 -> {
                val p = passport
                val targetMedia = p?.mediaList?.firstOrNull { it.isUsb && it.isExt4 }
                    ?: p?.mediaList?.firstOrNull { it.isUsb }
                    ?: p?.mediaList?.firstOrNull { it.isInternalStorage && (it.freeMb >= 32 || it.totalMb >= 64) }
                val diskId = if (targetMedia == null) "<UUID>:/" else if (targetMedia.isInternalStorage) "storage:" else "${targetMedia.uuid}:/"
                val arch = p?.entwareArch ?: "aarch64-k3.10"
                val inst = p?.entwareInstaller ?: "aarch64-installer.tar.gz"
                val onlineUrl = "https://bin.entware.net/$arch/installer/$inst"
                val cliLine = "opkg disk $diskId $onlineUrl"

                DeckCard(borderColor = DeckColors.Emerald.copy(0.45f)) {
                    Text("Шаг 4. Папка /install и «Пинок» Entware (SSH :222)", color = DeckColors.Text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(
                        "Создаём папку /install/$inst и пинаем запуск Entware. Распаковка идёт 40–90 сек, после чего открывается порт SSH :222.",
                        color = DeckColors.Muted,
                        fontSize = 12.5.sp
                    )

                    CommandLineBox(
                        title = "Команда запуска (можно скопировать или пнуть прямо с APK):",
                        cmd = cliLine,
                        onCopy = {
                            clipboard.setText(AnnotatedString(cliLine))
                            statusMsg = "Команда скопирована"
                        }
                    )

                    if (p?.ssh222Open == true) {
                        StatusTag("SSH :222 ОТКРЫТ И РАБОТАЕТ", DeckColors.Emerald)
                    } else {
                        StatusTag("ОЖИДАНИЕ SSH :222", DeckColors.Amber)
                    }

                    val sshAlreadyUp = p?.ssh222Open == true
                    Button(
                        onClick = {
                            val passObj = p ?: run {
                                errorMsg = "Сначала нажмите «Проверить связь по RCI» на Шаге 1"
                                return@Button
                            }
                            val m = targetMedia ?: run {
                                errorMsg = "Флешка не найдена — проверьте Шаг 3"
                                return@Button
                            }
                            val warnPrefix = when {
                                sshAlreadyUp ->
                                    "⚠️ ВНИМАНИЕ: На роутере УЖЕ запущен Entware (SSH :222 открыт)! Если вы просто проверяете приложение — нажмите «Отмена»!\n\nПовторный запуск выполнит `no opkg disk`, отключит `opkg dns-override` и перемонтирует /opt — это может уронить работающие AdGuard Home и zapret2."
                                m.isUsb && !m.isExt4 ->
                                    "⚠️ ПРЕДУПРЕЖДЕНИЕ: Флешка сейчас в ФС '${m.fsType.ifBlank { "не ext4" }}'!\nПо инструкции Netcraze 20980 для работы прав Linux (AdGuard Home и zapret2) флешку нужно отформатировать в ext4 в меню роутера (Приложения -> USB-устройства).\n\nВсё равно продолжить загрузку /install/$inst?"
                                else ->
                                    "Создадим /install/$inst по WebDAV, выдадим права OPKG и запустим инициализацию Entware на диске $diskId."
                            }
                            val needDanger = sshAlreadyUp || (m.isUsb && !m.isExt4)
                            pendingConfirm = PendingConfirm(
                                title = if (sshAlreadyUp) "ОПАСНО: Перемонтировать Entware?" else "Загрузить /install/$inst и пнуть Entware?",
                                message = warnPrefix,
                                detail = "Роутер: $host\nДиск: $diskId (${m.fsType.ifBlank { "storage" }}, свободно ${m.freeMb} МБ)\nАрхив: $inst",
                                isDanger = needDanger,
                                confirmLabel = if (sshAlreadyUp) "Да, рискнуть и перезапустить" else "Загрузить и пнуть"
                            ) {
                                scope.launch {
                                    busy = true
                                    errorMsg = ""
                                    logOut = ""
                                    val res = OfflineAssets.uploadEntwareViaWebdavAndConfigure(
                                        context = context,
                                        passport = passObj,
                                        user = rciUser,
                                        pass = rciPass,
                                        targetMedia = m
                                    ) { msg ->
                                        statusMsg = msg
                                        appendLog(msg)
                                    }
                                    res.onSuccess { msg ->
                                        statusMsg = msg
                                        appendLog(msg)
                                        var up = false
                                        repeat(35) {
                                            delay(3000)
                                            if (withContext(Dispatchers.IO) { Gboxcore.probeTCP(host, 222, 2000) }) {
                                                up = true
                                                probeRouter(false)
                                                return@repeat
                                            }
                                        }
                                        if (!up) {
                                            appendLog("SSH :222 не ответил за 105с — нажмите «Перезагрузить роутер» ниже.")
                                        }
                                    }.onFailure {
                                        errorMsg = it.message ?: "Ошибка WebDAV"
                                        appendLog("ERR: $errorMsg")
                                    }
                                    busy = false
                                }
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("1) Создать /install/$inst (WebDAV) и пнуть")
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                if (p == null || diskId.startsWith("<")) {
                                    errorMsg = "Сначала выполните «Проверить связь по RCI» на Шаге 1 и убедитесь, что USB-диск виден."
                                    return@OutlinedButton
                                }
                                pendingConfirm = PendingConfirm(
                                    title = if (sshAlreadyUp) "ОПАСНО: Переустановить Entware онлайн?" else "Запустить онлайн-установку Entware?",
                                    message = if (sshAlreadyUp) {
                                        "⚠️ ВНИМАНИЕ: Entware (SSH :222) уже работает! Команда `opkg disk $diskId <URL>` перезапишет /opt заново и собьёт текущую настройку!"
                                    } else {
                                        "Роутер сам скачает $inst с bin.entware.net, отключит opkg dns-override и установит Entware на $diskId."
                                    },
                                    detail = "Роутер: $host\nКоманда:\nopkg disk $diskId $onlineUrl",
                                    isDanger = sshAlreadyUp,
                                    confirmLabel = "Да, запустить установку"
                                ) {
                                    scope.launch {
                                        busy = true
                                        errorMsg = ""
                                        val res = RciClient.kickEntwareOnline(host, rciUser, rciPass, diskId, onlineUrl)
                                        res.onSuccess { msg ->
                                            statusMsg = msg
                                            appendLog(msg)
                                            repeat(30) {
                                                delay(3000)
                                                if (withContext(Dispatchers.IO) { Gboxcore.probeTCP(host, 222, 2000) }) {
                                                    probeRouter(false)
                                                    return@repeat
                                                }
                                            }
                                        }.onFailure { errorMsg = it.message ?: "Ошибка RCI" }
                                        busy = false
                                    }
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("2) Пнуть онлайн URL", fontSize = 11.5.sp)
                        }
                        OutlinedButton(
                            onClick = {
                                if (p == null || diskId.startsWith("<")) {
                                    errorMsg = "Сначала выполните «Проверить связь по RCI» на Шаге 1."
                                    return@OutlinedButton
                                }
                                pendingConfirm = PendingConfirm(
                                    title = "Сбросить и заново привязать OPKG (reset opkg)?",
                                    message = if (sshAlreadyUp) {
                                        "⚠️ ОПАСНО ДЛЯ ЖИВОЙ СИСТЕМЫ! Команда выполнит `no opkg dns-override` и `no opkg disk`, что мгновенно остановит работающий Entware, AdGuard Home и zapret2!"
                                    } else {
                                        "Снимет и заново назначит opkg disk $diskId и initrc для повторного старта Entware."
                                    },
                                    detail = "Команды:\nno opkg dns-override\nno opkg disk\nopkg disk $diskId\nopkg initrc /opt/etc/init.d/rc.unslung",
                                    isDanger = true,
                                    confirmLabel = "Да, сбросить opkg"
                                ) {
                                    scope.launch {
                                        busy = true
                                        errorMsg = ""
                                        val res = RciClient.kickEntwareLocal(host, rciUser, rciPass, diskId)
                                        res.onSuccess { statusMsg = it; appendLog(it) }
                                            .onFailure { errorMsg = it.message ?: "Ошибка RCI" }
                                        busy = false
                                    }
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Пинок reset opkg", fontSize = 11.5.sp)
                        }
                    }

                    Surface(color = DeckColors.Amber.copy(0.12f), shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, DeckColors.Amber.copy(0.45f))) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "ПЕРЕЗАГРУЗКА #2 (если не завелось за 90с): Иногда Netcraze на чистой флешке поднимает /opt только после перезагрузки.",
                                color = DeckColors.Amber,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            OutlinedButton(
                                onClick = {
                                    pendingConfirm = PendingConfirm(
                                        title = "Перезагрузить роутер $host?",
                                        message = "Интернет и Wi-Fi во всём доме пропадут на 1–2 минуты до полной загрузки роутера.",
                                        detail = "Команда RCI: system configuration save -> system reboot",
                                        isDanger = true,
                                        confirmLabel = "Да, перезагрузить"
                                    ) {
                                        scope.launch {
                                            busy = true
                                            val res = RciClient.rebootRouter(host, rciUser, rciPass)
                                            res.onSuccess { statusMsg = it; appendLog(it) }
                                                .onFailure { errorMsg = it.message ?: "Ошибка перезагрузки" }
                                            busy = false
                                        }
                                    }
                                },
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text("Перезагрузить роутер (RCI)", color = DeckColors.Amber)
                            }
                        }
                    }

                    HorizontalDivider(color = DeckColors.Border)
                    Text("Проверка входа SSH :222 (по умолчанию root / keenetic):", color = DeckColors.Muted, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = sshPortStr,
                            onValueChange = { sshPortStr = it.filter { c -> c.isDigit() } },
                            label = { Text("Порт") },
                            modifier = Modifier.weight(0.32f),
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = sshUser,
                            onValueChange = { sshUser = it },
                            label = { Text("Логин") },
                            modifier = Modifier.weight(0.68f),
                            singleLine = true
                        )
                    }
                    OutlinedTextField(
                        value = sshPass,
                        onValueChange = { sshPass = it },
                        label = { Text("Пароль SSH") },
                        singleLine = true,
                        visualTransformation = if (showSshPass) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showSshPass = !showSshPass }) {
                                Icon(if (showSshPass) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, null)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AssistChip(onClick = { sshPass = "keenetic" }, label = { Text("keenetic") })
                        AssistChip(onClick = { sshPass = rciPass }, label = { Text("Как RCI") })
                        AssistChip(
                            onClick = {
                                scope.launch {
                                    busy = true
                                    val port = sshPortStr.toIntOrNull() ?: 222
                                    val found = withContext(Dispatchers.IO) {
                                        runCatching { Gboxcore.tryPasswordsSSH(host, port, sshUser, rciPass) }.getOrNull()
                                    }
                                    if (found != null) {
                                        sshPass = found
                                        prefs.sshPass = found
                                        statusMsg = "Пароль SSH найден!"
                                    } else {
                                        errorMsg = "Автоподбор не подошёл — введите пароль вручную"
                                    }
                                    busy = false
                                }
                            },
                            label = { Text("Автоподбор") }
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                scope.launch {
                                    busy = true
                                    errorMsg = ""
                                    val port = sshPortStr.toIntOrNull() ?: 222
                                    prefs.sshPort = port
                                    prefs.sshUser = sshUser
                                    prefs.sshPass = sshPass
                                    val res = withContext(Dispatchers.IO) {
                                        runCatching { Gboxcore.runRouterSSH(host, port, sshUser, sshPass, "uname -a && which opkg") }
                                    }
                                    res.onSuccess { out ->
                                        statusMsg = "SSH подключён!"
                                        appendLog(out)
                                        probeRouter(false)
                                    }.onFailure { errorMsg = "SSH недоступен: ${it.message}" }
                                    busy = false
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Проверить SSH :$sshPortStr", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = {
                                if (rciPass.isBlank()) {
                                    errorMsg = "Сначала введите пароль RCI на Шаге 1"
                                    return@OutlinedButton
                                }
                                pendingConfirm = PendingConfirm(
                                    title = "Сменить пароль SSH (root) на пароль RCI?",
                                    message = "Пароль пользователя '$sshUser' на Entware SSH ($host:${sshPortStr.ifBlank { "222" }}) будет перезаписан на ваш пароль от веб-интерфейса роутера.",
                                    detail = "Целевой SSH: $sshUser@$host:${sshPortStr.ifBlank { "222" }}",
                                    isDanger = true,
                                    confirmLabel = "Сменить пароль"
                                ) {
                                    scope.launch {
                                        busy = true
                                        val port = sshPortStr.toIntOrNull() ?: 222
                                        val res = withContext(Dispatchers.IO) {
                                            runCatching {
                                                Gboxcore.runRouterSSH(host, port, sshUser, sshPass, GboxScripts.buildChangeRootPassScript(rciPass))
                                            }
                                        }
                                        res.onSuccess {
                                            if (it.contains("PASS_OK")) {
                                                sshPass = rciPass
                                                prefs.sshPass = rciPass
                                                statusMsg = "Пароль root изменён на пароль RCI!"
                                            } else errorMsg = "Не удалось сменить пароль"
                                        }.onFailure { errorMsg = it.message ?: "Ошибка смены пароля" }
                                        busy = false
                                    }
                                }
                            },
                            enabled = !busy,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Пароль=RCI", fontSize = 11.5.sp)
                        }
                    }

                    Button(
                        onClick = { setStep(4) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = DeckColors.Sky)
                    ) {
                        Text("Дальше -> Шаг 5: Запрет, программы и порты")
                    }
                }
            }

            4 -> {
                val wpPort = wpPortStr.toIntOrNull() ?: 8088
                val aghPort = aghPortStr.toIntOrNull() ?: 3000
                val ngPort = nginxPortStr.toIntOrNull() ?: 11111
                val previewCmd = "Z2K_AUTO_UPDATE=1 sh /opt/tmp/z2k.sh install non-interactive && lighttpd.conf :$wpPort"

                DeckCard(borderColor = DeckColors.Emerald.copy(0.45f)) {
                    Text("Шаг 5. Запрет + программы и порты", color = DeckColors.Text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(
                        "Ставим z2k (nfqws2) + WebPanel + WARP + AdGuard Home (bootstrap_dns + авто-откат DNS) + nginx (nginx -t) + KeenDNS + фикс. IP для телефона.",
                        color = DeckColors.Muted,
                        fontSize = 12.5.sp
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = wpPortStr,
                            onValueChange = { wpPortStr = it.filter { c -> c.isDigit() } },
                            label = { Text("z2k Panel") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = aghPortStr,
                            onValueChange = { aghPortStr = it.filter { c -> c.isDigit() } },
                            label = { Text("AdGuard UI") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = nginxPortStr,
                            onValueChange = { nginxPortStr = it.filter { c -> c.isDigit() } },
                            label = { Text("Сайт nginx") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = keendnsProxy,
                            onValueChange = { keendnsProxy = it },
                            label = { Text("KeenDNS прокси") },
                            modifier = Modifier.weight(0.42f),
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = deviceStaticIp,
                            onValueChange = { deviceStaticIp = it },
                            label = { Text("IP для телефона") },
                            modifier = Modifier.weight(0.58f),
                            singleLine = true
                        )
                    }
                    OutlinedTextField(
                        value = deviceMac,
                        onValueChange = { deviceMac = it },
                        label = { Text("MAC телефона (для фиксации в DHCP)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AssistChip(
                            onClick = {
                                scope.launch {
                                    busy = true
                                    errorMsg = ""
                                    val res = RciClient.fetchArpDevices(host, rciUser, rciPass)
                                    res.onSuccess { list ->
                                        if (list.isEmpty()) errorMsg = "Список ARP роутера пуст"
                                        else {
                                            arpDevices = list
                                            showArpPicker = true
                                        }
                                    }.onFailure { errorMsg = it.message ?: "Не удалось прочитать ARP (нужен RCI пароль на Шаге 1)" }
                                    busy = false
                                }
                            },
                            label = { Text("Выбрать MAC из сети (RCI)") }
                        )
                    }

                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("AdGuard Home (:$aghPort + DNS :53 + HaGeZi PRO)", color = DeckColors.Text, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
                        Checkbox(checked = optAdguard, onCheckedChange = { optAdguard = it })
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Cloudflare WARP в zapret2", color = DeckColors.Text, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
                        Checkbox(checked = optWarp, onCheckedChange = { optWarp = it })
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("nginx сайт (:$ngPort) + KeenDNS ($keendnsProxy)", color = DeckColors.Text, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
                        Checkbox(checked = optNginx, onCheckedChange = { optNginx = it })
                    }

                    CommandLineBox(
                        title = "Главная строка (выполняется с APK):",
                        cmd = previewCmd,
                        onCopy = {
                            clipboard.setText(AnnotatedString(previewCmd))
                            statusMsg = "Строка скопирована"
                        }
                    )

                    val alreadyActive = passport?.webpanel8088Open == true || passport?.agh3000Open == true
                    Button(
                        onClick = {
                            val summary = buildString {
                                append("• SSH: $sshUser@$host:${sshPortStr.toIntOrNull() ?: 222}\n")
                                append("• zapret2 (z2k) + WebPanel :$wpPort\n")
                                if (optWarp) append("• Cloudflare WARP: ВКЛ\n")
                                if (optAdguard) append("• AdGuard Home :$aghPort + DNS :53 (opkg dns-override с откатом по ya.ru)\n")
                                if (optNginx) append("• nginx :$ngPort + KeenDNS ($keendnsProxy)\n")
                                if (deviceMac.isNotBlank() && deviceStaticIp.isNotBlank()) append("• Статика DHCP: $deviceMac -> $deviceStaticIp")
                            }.trimEnd()
                            pendingConfirm = PendingConfirm(
                                title = if (alreadyActive) "ОПАСНО: Повторно установить поверх живой системы?" else "Установить весь стек на $host?",
                                message = if (alreadyActive) {
                                    "⚠️ ВНИМАНИЕ: Службы (WebPanel / AdGuard) уже запущены! Повторная установка перезапишет init-скрипты, конфиг nginx, дёрнет `opkg dns-override` и перезапустит сервисы. Если вы просто проверяете интерфейс — жмите «Отмена»!"
                                } else {
                                    "На роутер будут установлены пакеты Entware, zapret2, WebPanel и выбранные службы. Процесс займёт 1–3 минуты."
                                },
                                detail = summary,
                                isDanger = alreadyActive,
                                confirmLabel = if (alreadyActive) "Да, переустановить" else "Да, установить всё"
                            ) {
                                prefs.webpanelPort = wpPort
                                prefs.adguardPort = aghPort
                                prefs.nginxPort = ngPort
                                prefs.keendnsProxy = keendnsProxy
                                prefs.deviceMac = deviceMac
                                prefs.deviceStaticIp = deviceStaticIp
                                prefs.optAdguard = optAdguard
                                prefs.optWarp = optWarp
                                prefs.optNginx = optNginx

                                val port = sshPortStr.toIntOrNull() ?: 222
                                prefs.sshPort = port
                                prefs.sshUser = sshUser
                                prefs.sshPass = sshPass

                                scope.launch {
                                    busy = true
                                    errorMsg = ""
                                    logOut = "Запуск установки программ на $host..."
                                    val script = GboxScripts.buildFullStackInstallScript(
                                        routerIp = host,
                                        webpanelPort = wpPort,
                                        adguardPort = aghPort,
                                        nginxPort = ngPort,
                                        keendnsProxy = keendnsProxy,
                                        deviceMac = deviceMac,
                                        deviceStaticIp = deviceStaticIp,
                                        installAdguard = optAdguard,
                                        enableWarp = optWarp,
                                        installNginx = optNginx
                                    )
                                    val res = withContext(Dispatchers.IO) {
                                        runCatching { Gboxcore.runRouterSSH(host, port, sshUser, sshPass, script) }
                                    }
                                    res.onSuccess { out ->
                                        logOut = out
                                        statusMsg = if (out.contains("STACK_INSTALL_DONE")) "Все программы установлены!" else "Завершено (смотрите лог)"
                                        probeRouter(false)
                                    }.onFailure {
                                        errorMsg = it.message ?: "Ошибка SSH при установке"
                                    }
                                    busy = false
                                }
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        if (busy) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("Устанавливаю (1–3 мин)...")
                        } else {
                            Icon(Icons.Outlined.RocketLaunch, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Установить всё прямо с APK")
                        }
                    }

                    HorizontalDivider(color = DeckColors.Border)
                    Text("Ручная строка (запустить любую команду прямо из APK):", color = DeckColors.Muted, fontSize = 12.sp)
                    OutlinedTextField(
                        value = customSshLine,
                        onValueChange = { customSshLine = it },
                        placeholder = { Text("Например: /opt/etc/init.d/S99zapret2 status") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                val cmd = customSshLine.trim()
                                if (cmd.isBlank()) return@OutlinedButton
                                pendingConfirm = PendingConfirm(
                                    title = "Выполнить команду по SSH?",
                                    message = "Команда будет запущена от имени '$sshUser' прямо на роутере $host. Проверьте строку перед подтверждением.",
                                    detail = cmd,
                                    isDanger = true,
                                    confirmLabel = "Выполнить"
                                ) {
                                    scope.launch {
                                        busy = true
                                        errorMsg = ""
                                        val port = sshPortStr.toIntOrNull() ?: 222
                                        val res = withContext(Dispatchers.IO) {
                                            runCatching { Gboxcore.runRouterSSH(host, port, sshUser, sshPass, cmd) }
                                        }
                                        res.onSuccess { out ->
                                            logOut = out.ifBlank { "(команда выполнена, вывод пуст)" }
                                            statusMsg = "Команда выполнена"
                                        }.onFailure { errorMsg = it.message ?: "Ошибка" }
                                        busy = false
                                    }
                                }
                            },
                            enabled = !busy && customSshLine.isNotBlank(),
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Выполнить строку по SSH")
                        }
                        Button(
                            onClick = { setStep(5) },
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = DeckColors.Sky)
                        ) {
                            Text("Шаг 6 -> IP 1.1")
                        }
                    }
                }
            }

            5 -> {
                val ngPort = nginxPortStr.toIntOrNull() ?: 11111
                val ipSwitchCmd = "interface Bridge0 ip address $targetLanIp 255.255.255.0 && ip dhcp pool _WEBADMIN range ${targetLanIp.substringBeforeLast('.')}.33 ${targetLanIp.substringBeforeLast('.')}.254"
                DeckCard(borderColor = DeckColors.Amber.copy(0.55f)) {
                    Text("Шаг 6. Смена точки входа -> $targetLanIp", color = DeckColors.Text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(
                        "Переводим адрес роутера с $host на $targetLanIp, обновляем DHCP-пул, lighttpd.conf веб-панели z2k и upstream KeenDNS.",
                        color = DeckColors.Muted,
                        fontSize = 12.5.sp
                    )

                    OutlinedTextField(
                        value = targetLanIp,
                        onValueChange = { targetLanIp = it },
                        label = { Text("Новая точка входа (IP роутера)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    CommandLineBox(
                        title = "Что выполнится на роутере:",
                        cmd = ipSwitchCmd,
                        onCopy = {
                            clipboard.setText(AnnotatedString(ipSwitchCmd))
                            statusMsg = "Команда скопирована"
                        }
                    )

                    Surface(color = DeckColors.Amber.copy(0.12f), shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, DeckColors.Amber.copy(0.45f))) {
                        Text(
                            "После нажатия кнопки выключите и снова включите Wi-Fi на телефоне (или переподключитесь к сети), чтобы получить адрес из подсети $targetLanIp!",
                            color = DeckColors.Amber,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(10.dp)
                        )
                    }

                    Button(
                        onClick = {
                            if (!isValidIpv4(targetLanIp)) {
                                errorMsg = "Некорректный IPv4-адрес: '$targetLanIp' (ожидается например 192.168.1.1)"
                                return@Button
                            }
                            val cleanNew = GboxScripts.sanitizeHost(targetLanIp)
                            val prefix = cleanNew.substringBeforeLast('.')
                            val sameIp = cleanNew == host
                            pendingConfirm = PendingConfirm(
                                title = "Перевести IP роутера на $cleanNew?",
                                message = if (sameIp) {
                                    "Роутер уже находится на $host. Будут повторно применены настройки DHCP-пула (${prefix}.33–254), lighttpd и KeenDNS."
                                } else {
                                    "⚠️ ВНИМАНИЕ: Адрес роутера сменится с $host на $cleanNew! Соединение Wi-Fi на телефоне кратковременно оборвётся, потребуется выключить и включить Wi-Fi."
                                },
                                detail = "Старый IP: $host -> Новый IP: $cleanNew\nDHCP пул: ${prefix}.33 .. ${prefix}.254\nKeenDNS ($keendnsProxy) -> $cleanNew:$ngPort",
                                isDanger = true,
                                confirmLabel = "Да, сменить IP"
                            ) {
                                prefs.targetLanIp = cleanNew
                                val port = sshPortStr.toIntOrNull() ?: 222
                                scope.launch {
                                    busy = true
                                    errorMsg = ""
                                    val script = GboxScripts.buildSwitchLanIpScript(
                                        oldIp = host,
                                        newIp = cleanNew,
                                        nginxPort = ngPort,
                                        keendnsProxy = keendnsProxy,
                                        deviceMac = deviceMac,
                                        deviceStaticIp = deviceStaticIp
                                    )
                                    val res = withContext(Dispatchers.IO) {
                                        runCatching { Gboxcore.runRouterSSH(host, port, sshUser, sshPass, script) }
                                    }
                                    res.onSuccess { out ->
                                        logOut = out
                                        host = cleanNew
                                        prefs.routerHost = cleanNew
                                        statusMsg = "IP переключён на $cleanNew! Переподключите Wi-Fi на телефоне и нажмите «Проверить вход»."
                                    }.onFailure { errorMsg = it.message ?: "Ошибка смены IP" }
                                    busy = false
                                }
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text("Перевести точку входа на $targetLanIp")
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { probeRouter(false) },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Проверить вход $host")
                        }
                        Button(
                            onClick = { setStep(6) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = DeckColors.Sky)
                        ) {
                            Text("Дальше -> Финал")
                        }
                    }
                }
            }

            6 -> {
                val wpPort = wpPortStr.toIntOrNull() ?: 8088
                val aghPort = aghPortStr.toIntOrNull() ?: 3000
                val ngPort = nginxPortStr.toIntOrNull() ?: 11111
                DeckCard(borderColor = DeckColors.Emerald.copy(0.6f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Outlined.CheckCircle, null, tint = DeckColors.Emerald)
                        Text("Система готова ($host)", color = DeckColors.Emerald, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    }
                    Text(
                        "Все шаги пройдены. Дальнейшее управление — через родные панели в браузере, а в приложении остался Read-Only Монитор для наблюдения.",
                        color = DeckColors.Muted,
                        fontSize = 12.5.sp
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { openUrl("http://$host:$wpPort") }, modifier = Modifier.weight(1f)) {
                            Text("z2k :$wpPort", fontSize = 12.sp)
                        }
                        OutlinedButton(onClick = { openUrl("http://$host:$aghPort") }, modifier = Modifier.weight(1f)) {
                            Text("AdGuard :$aghPort", fontSize = 12.sp)
                        }
                        OutlinedButton(onClick = { openUrl("http://$host:$ngPort") }, modifier = Modifier.weight(1f)) {
                            Text("Сайт :$ngPort", fontSize = 12.sp)
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    busy = true
                                    val port = sshPortStr.toIntOrNull() ?: 222
                                    val res = withContext(Dispatchers.IO) {
                                        runCatching { Gboxcore.runRouterSSH(host, port, sshUser, sshPass, GboxScripts.VERIFY_BYPASS_SCRIPT) }
                                    }
                                    logOut = res.getOrElse { "Ошибка проверки: ${it.message}" }
                                    busy = false
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Тест DNS & сайтов")
                        }
                        Button(
                            onClick = onOpenMonitor,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text("Открыть Монитор ->")
                        }
                    }
                }
            }
        }

        if (logOut.isNotBlank()) {
            DeckCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Вывод команд роутера", color = DeckColors.Sky, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    TextButton(onClick = { logOut = "" }) { Text("Очистить", fontSize = 11.sp) }
                }
                Surface(color = DeckColors.Bg, shape = RoundedCornerShape(8.dp)) {
                    SelectionContainer {
                        Text(
                            text = logOut.takeLast(6000),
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

    pendingConfirm?.let { req ->
        val accent = if (req.isDanger) DeckColors.Rose else DeckColors.Amber
        AlertDialog(
            onDismissRequest = { pendingConfirm = null },
            containerColor = DeckColors.Card,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = accent)
                    Text(req.title, color = DeckColors.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(req.message, color = DeckColors.Text, fontSize = 13.sp)
                    if (req.detail.isNotBlank()) {
                        Surface(
                            color = DeckColors.Bg,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, accent.copy(0.45f))
                        ) {
                            Text(
                                text = req.detail,
                                color = accent,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(10.dp).fillMaxWidth()
                            )
                        }
                    }
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { pendingConfirm = null },
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text("Отмена", color = DeckColors.Text)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val action = req.onConfirm
                        pendingConfirm = null
                        action()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(req.confirmLabel, color = DeckColors.Bg, fontWeight = FontWeight.Bold)
                }
            }
        )
    }

    if (showArpPicker) {
        AlertDialog(
            onDismissRequest = { showArpPicker = false },
            containerColor = DeckColors.Card,
            title = { Text("Устройства в сети (ARP)", color = DeckColors.Text, fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    arpDevices.forEach { (mac, desc) ->
                        Surface(
                            onClick = {
                                deviceMac = mac
                                showArpPicker = false
                                statusMsg = "Выбран MAC: $mac"
                            },
                            color = DeckColors.CardAlt,
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, DeckColors.Border)
                        ) {
                            Column(modifier = Modifier.fillMaxWidth().padding(10.dp)) {
                                Text(mac, color = DeckColors.Emerald, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                                Text(desc, color = DeckColors.Muted, fontSize = 11.5.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showArpPicker = false }) {
                    Text("Закрыть", color = DeckColors.Sky)
                }
            }
        )
    }
}

@Composable
private fun ComponentStatusRow(title: String, ok: Boolean) {
    Surface(
        color = DeckColors.CardAlt,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, if (ok) DeckColors.Emerald.copy(0.45f) else DeckColors.Border)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, color = DeckColors.Text, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
            StatusTag(if (ok) "ЕСТЬ" else "НЕТ", if (ok) DeckColors.Emerald else DeckColors.Amber)
        }
    }
}

@Composable
private fun CommandLineBox(title: String, cmd: String, onCopy: () -> Unit) {
    Surface(color = DeckColors.Bg, shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, DeckColors.Border)) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = DeckColors.Muted, fontSize = 11.sp, modifier = Modifier.weight(1f))
                IconButton(onClick = onCopy, modifier = Modifier.size(26.dp)) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = "Копировать", tint = DeckColors.Sky, modifier = Modifier.size(16.dp))
                }
            }
            SelectionContainer {
                Text(cmd, color = DeckColors.Sky, fontFamily = FontFamily.Monospace, fontSize = 11.5.sp)
            }
        }
    }
}
