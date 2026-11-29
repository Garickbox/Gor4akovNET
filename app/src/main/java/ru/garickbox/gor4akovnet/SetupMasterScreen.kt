package ru.garickbox.gor4akovnet

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import gboxcore.Gboxcore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Мастер 1/2: Единая подготовка роутера после одного честного подтверждения.
 *
 * Последовательность при запуске «Начать подготовку роутера →»:
 *  1/5: Резервная копия (полный .tar.gz если :222 уже жив, либо RCI running-config).
 *  2/5: Компоненты прошивки (opkg, opkg-kmod-netfilter, webdav, ssh) + ожидание ребута (60-90с), если чего-то не хватает.
 *  3/5: Разметка флешки в swap + ext4 (media initialize ext4), если флешка ещё не ext4.
 *  4/5: Включение служб (WebDAV / SSH :22) и установка Entware (офлайн через WebDAV, иначе по URL).
 *  5/5: Ожидание SSH :222 и переход на Шаг 2/2 (установка SSID и обхода).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupMasterScreen(
    passport: RouterPassport,
    host: String,
    user: String,
    pass: String,
    prefs: Prefs,
    onBackupSaved: (BackupEntry) -> Unit = {},
    onFinished: (entwareOk: Boolean, adguardWasInstalled: Boolean) -> Unit,
    onCancel: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var curPassport by remember(passport) { mutableStateOf(passport) }

    // Выбор накопителя: USB (кроме swap) с приоритетом ext4/opkg, либо встроенная память (STORAGE:)
    val usbOnly = curPassport.mediaList.filter { it.isUsb && !it.fsType.equals("swap", ignoreCase = true) }
    val internalOnly = curPassport.mediaList.filter { it.isInternalStorage && !it.fsType.equals("swap", ignoreCase = true) }
    val candidateMedia = usbOnly.ifEmpty { internalOnly }.ifEmpty {
        curPassport.mediaList.filter { it.isUsb || it.isInternalStorage }
    }
    var selectedMedia by remember {
        mutableStateOf(
            candidateMedia.firstOrNull { it.usedBy.contains("opkg") || it.isExt4 }
                ?: candidateMedia.firstOrNull()
        )
    }
    // Готово если: ext4 ЛИБО used-by: opkg (раздел УЖЕ держит Entware,
    // NDMS сам блокирует initialize для него — мануал 3.105).
    var mediaReady by remember {
        mutableStateOf(
            selectedMedia?.isExt4 == true ||
            selectedMedia?.usedBy?.contains("opkg") == true
        )
    }

    // Прогресс
    var busy by remember { mutableStateOf(false) }
    var stage by remember { mutableStateOf(0) } // 0=ожидание, 1..5=этапы
    var errMsg by remember { mutableStateOf("") }
    var log by remember { mutableStateOf(listOf<String>()) }
    var showConfirmStart by remember { mutableStateOf(false) }
    var formatWord by remember { mutableStateOf("") }
    var ssh222PassInput by remember { mutableStateOf(prefs.sshPass) }
    var ssh222PassVisible by remember { mutableStateOf(false) }
    val adguardAlready = curPassport.agh3000Open || prefs.adguardInstalled
    var wantAdguard by remember { mutableStateOf(if (adguardAlready) false else prefs.optAdguard) }

    val missingReqComps = buildList {
        if (!curPassport.hasOpkgComp) add("opkg")
        if (!curPassport.hasNetfilterComp) add("opkg-kmod-netfilter")
    }
    val missingOptComps = buildList {
        if (!curPassport.hasWebdavComp) add("webdav")
        if (!curPassport.hasSshComp) add("ssh")
    }
    val allMissingComps = missingReqComps + missingOptComps

    fun addLog(s: String) {
        val ts = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
        log = log + "[$ts] $s"
    }

    fun applyPassport(np: RouterPassport, preferredName: String? = selectedMedia?.name) {
        curPassport = np
        val usb = np.mediaList.filter { it.isUsb && !it.fsType.equals("swap", ignoreCase = true) }
        val internal = np.mediaList.filter { it.isInternalStorage && !it.fsType.equals("swap", ignoreCase = true) }
        val cands = usb.ifEmpty { internal }.ifEmpty { np.mediaList.filter { it.isUsb || it.isInternalStorage } }
        val picked = cands.firstOrNull { it.name == preferredName && (it.usedBy.contains("opkg") || it.isExt4) }
            ?: cands.firstOrNull { it.usedBy.contains("opkg") || it.isExt4 }
            ?: cands.firstOrNull { it.name == preferredName }
            ?: cands.firstOrNull()
        selectedMedia = picked
        mediaReady = picked?.isExt4 == true || picked?.usedBy?.contains("opkg") == true
    }

    fun refreshPassportFromRouter() {
        scope.launch {
            busy = true
            errMsg = ""
            val res = withContext(Dispatchers.IO) { RciClient.probePassport(host, user, pass) }
            res.fold(
                onSuccess = { np ->
                    applyPassport(np)
                    addLog("✓ Статус роутера и накопителей обновлён (${np.mediaList.size} разд.)")
                },
                onFailure = { e ->
                    errMsg = "Не удалось обновить статус роутера: ${e.message}"
                    addLog("✗ ${e.message}")
                }
            )
            busy = false
        }
    }

    // Проверка: может ли выбранная (не-ext4) флешка вообще быть размечена роутером в ext4
    val selMediaNow = selectedMedia
    val mediaBlockedReason: String? = when {
        selMediaNow == null -> "Вставьте USB-флешку в роутер и нажмите «Проверить флешку заново»."
        mediaReady -> null
        selMediaNow.usedBy.contains("cifs") ->
            "Раздел ${selMediaNow.name} используется службой CIFS (общая папка). Отключите CIFS на роутере перед разметкой."
        !selMediaNow.initializeSupported.contains("ext4") ->
            "Накопитель ${selMediaNow.label} не поддерживает автоматическую разметку в ext4 через роутер (${
                if (selMediaNow.initializeSupported.isEmpty()) "initialize-supported пусто"
                else "доступно: ${selMediaNow.initializeSupported.joinToString(", ")}"
            }). Вставьте другую USB-флешку или отформатируйте её в ext4 заранее."
        else -> null
    }

    // ЗАМОРОЖЕННЫЕ ТУМБЛЕРЫ — вычисляются из паспорта и не меняются пользователем
    val webdavState = curPassport.webdavEnabled
    val ssh22State = curPassport.ssh22Open
    val ssh222State = curPassport.ssh222Open

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DeckColors.Bg)
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Заголовок
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Шаг 1/2", color = DeckColors.Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text("·", color = DeckColors.Muted, fontSize = 12.sp)
            Text("Подготовка роутера", color = DeckColors.Sky, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }

        // === КОМПОНЕНТЫ ПРОШИВКИ (только информационно — доустановятся сами после подтверждения) ===
        if (allMissingComps.isNotEmpty() && !ssh222State) {
            DeckCard(borderColor = if (missingReqComps.isNotEmpty()) DeckColors.Amber.copy(0.55f) else DeckColors.Sky.copy(0.4f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        Icons.Outlined.Inventory2,
                        null,
                        tint = if (missingReqComps.isNotEmpty()) DeckColors.Amber else DeckColors.Sky,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        "КОМПОНЕНТЫ ПРОШИВКИ",
                        color = if (missingReqComps.isNotEmpty()) DeckColors.Amber else DeckColors.Sky,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
                Text(
                    "Недостающие модули установятся автоматически после подтверждения (роутер сам скачает их и перезагрузится за ~60–90 сек).",
                    color = DeckColors.Muted, fontSize = 11.sp
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("OPKG (Entware)", color = DeckColors.Text, fontSize = 12.sp)
                    StatusTag(if (curPassport.hasOpkgComp) "ОК" else "УСТАНОВИТСЯ", if (curPassport.hasOpkgComp) DeckColors.Emerald else DeckColors.Sky)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Модули ядра Netfilter", color = DeckColors.Text, fontSize = 12.sp)
                    StatusTag(if (curPassport.hasNetfilterComp) "ОК" else "УСТАНОВИТСЯ", if (curPassport.hasNetfilterComp) DeckColors.Emerald else DeckColors.Sky)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Сервер WebDAV", color = DeckColors.Text, fontSize = 12.sp)
                    StatusTag(if (curPassport.hasWebdavComp) "ОК" else "ДОУСТАНОВИТСЯ", if (curPassport.hasWebdavComp) DeckColors.Emerald else DeckColors.Sky)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Сервер SSH :22", color = DeckColors.Text, fontSize = 12.sp)
                    StatusTag(if (curPassport.hasSshComp) "ОК" else "ДОУСТАНОВИТСЯ", if (curPassport.hasSshComp) DeckColors.Emerald else DeckColors.Sky)
                }
                OutlinedButton(
                    onClick = { refreshPassportFromRouter() },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Icon(Icons.Outlined.Refresh, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Проверить компоненты заново", fontSize = 12.sp)
                }
            }
        }

        // === ОБЯЗАТЕЛЬНЫЕ СЕРВИСЫ (информационно) ===
        DeckCard(borderColor = DeckColors.Emerald.copy(0.4f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.Lock, null, tint = DeckColors.Emerald, modifier = Modifier.size(18.dp))
                Text("СЕРВИСЫ РОУТЕРА", color = DeckColors.Emerald, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
            Text(
                "Перед любыми изменениями программа автоматически сохранит резервную копию (бэкап) роутера.",
                color = DeckColors.Muted, fontSize = 11.sp
            )
            FrozenToggle(
                title = "WebDAV :80/install",
                subtitle = "Файловый сервер для быстрой заливки Entware с телефона",
                currentlyOn = webdavState
            )
            FrozenToggle(
                title = "SSH :22",
                subtitle = "Системный SSH роутера (если установлен компонент)",
                currentlyOn = ssh22State
            )
            HorizontalDivider(color = DeckColors.Border)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(
                    if (ssh222State) Icons.Outlined.CheckCircle else Icons.Outlined.Schedule,
                    null, tint = if (ssh222State) DeckColors.Emerald else DeckColors.Sky,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    if (ssh222State) "Entware уже развёрнут (SSH :222 живой)"
                    else "Entware будет установлен автоматически (пароль SSH :222 — keenetic)",
                    color = if (ssh222State) DeckColors.Emerald else DeckColors.Sky,
                    fontSize = 11.sp
                )
            }
            if (ssh222State) {
                OutlinedTextField(
                    value = ssh222PassInput,
                    onValueChange = { ssh222PassInput = it },
                    label = { Text("Пароль root для SSH :222 (если меняли — введите свой)") },
                    placeholder = { Text("keenetic") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                    visualTransformation = if (ssh222PassVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { ssh222PassVisible = !ssh222PassVisible }) {
                            Icon(
                                if (ssh222PassVisible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                null, tint = DeckColors.Muted
                            )
                        }
                    }
                )
            }
        }

        // === AdGuard Home ===
        DeckCard(borderColor = if (adguardAlready || wantAdguard) DeckColors.Sky.copy(0.4f) else DeckColors.Border) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.Shield, null, tint = DeckColors.Sky, modifier = Modifier.size(18.dp))
                Text("AdGuard Home", color = DeckColors.Sky, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
            if (adguardAlready) {
                StatusTag("✓ УЖЕ УСТАНОВЛЕН", DeckColors.Emerald)
                Text(
                    "Настройки AdGuard (фильтры, DNS, правила) НЕ трогаются. " +
                    "Можно будет доустановить/обновить через меню «Сервис» в основной программе.",
                    color = DeckColors.Muted, fontSize = 11.sp
                )
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = wantAdguard,
                        onCheckedChange = { wantAdguard = it },
                        enabled = !busy,
                        colors = CheckboxDefaults.colors(checkedColor = DeckColors.Sky)
                    )
                    Text("Установить AdGuard Home на Шаге 2 (блокировщик рекламы)", color = DeckColors.Text, fontSize = 12.sp)
                }
                Text(
                    "Блокировщик рекламы и DNS-фильтр (панель :3000/:3080, DNS :53). " +
                    "Можно поставить позже через «Сервис».",
                    color = DeckColors.Muted, fontSize = 10.5.sp
                )
            }
        }

        // === НАКОПИТЕЛЬ (USB / Встроенная память) ===
        DeckCard(borderColor = if (mediaReady) DeckColors.Emerald.copy(0.4f) else DeckColors.Amber.copy(0.4f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.Storage, null, tint = DeckColors.Sky, modifier = Modifier.size(18.dp))
                Text(
                    if (usbOnly.isNotEmpty()) "USB-НАКОПИТЕЛЬ" else "НАКОПИТЕЛЬ ДЛЯ ENTWARE",
                    color = DeckColors.Sky, fontWeight = FontWeight.Bold, fontSize = 13.sp
                )
            }

            if (candidateMedia.isEmpty()) {
                StatusTag("НАКОПИТЕЛЬ НЕ НАЙДЕН", DeckColors.Rose)
                Text(
                    "Вставьте USB-флешку в роутер и нажмите «Проверить флешку заново» ниже.",
                    color = DeckColors.Text, fontSize = 12.sp
                )
            } else {
                candidateMedia.forEach { m ->
                    val readyItem = m.isExt4 || m.usedBy.contains("opkg")
                    val isSel = selectedMedia?.name == m.name && selectedMedia?.uuid == m.uuid
                    Surface(
                        color = DeckColors.CardAlt,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(
                            if (isSel) 1.5.dp else 1.dp,
                            if (readyItem) DeckColors.Emerald.copy(if (isSel) 0.8f else 0.4f)
                            else DeckColors.Amber.copy(if (isSel) 0.8f else 0.4f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !busy && candidateMedia.size > 1) {
                                selectedMedia = m
                                mediaReady = readyItem
                            }
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "${m.name} (${m.label})${if (m.isInternalStorage) " · Встроенная" else ""}",
                                    color = DeckColors.Text, fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp
                                )
                                Text(
                                    "ФС: ${m.fsType.ifBlank { "?" }} • ${m.freeMb}/${m.totalMb} МБ${if (m.usedBy.contains("opkg")) " · opkg" else ""}",
                                    color = DeckColors.Muted, fontSize = 10.5.sp
                                )
                            }
                            StatusTag(
                                if (readyItem) "EXT4 ГОТОВА" else "БУДЕТ EXT4",
                                if (readyItem) DeckColors.Emerald else DeckColors.Amber
                            )
                        }
                    }
                }

                if (mediaBlockedReason != null) {
                    Text("⚠️ $mediaBlockedReason", color = DeckColors.Rose, fontSize = 11.5.sp)
                } else if (!mediaReady) {
                    Text(
                        "⚠️ После подтверждения ниже флешка будет отформатирована в ext4 (все файлы на ней сотрутся).",
                        color = DeckColors.Amber, fontSize = 11.sp
                    )
                } else {
                    StatusTag("✓ УЖЕ ГОТОВА (ext4 — файлы не тронем)", DeckColors.Emerald)
                }
            }
            OutlinedButton(
                onClick = { refreshPassportFromRouter() },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp)
            ) {
                Icon(Icons.Outlined.Refresh, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Проверить флешку заново", fontSize = 12.sp)
            }
        }

        // === ЖУРНАЛ ===
        if (log.isNotEmpty() || busy) {
            DeckCard(borderColor = DeckColors.Border) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Outlined.Terminal, null, tint = DeckColors.Muted, modifier = Modifier.size(16.dp))
                    Text("ЖУРНАЛ УСТАНОВКИ", color = DeckColors.Muted, fontWeight = FontWeight.Bold, fontSize = 11.5.sp)
                }
                if (busy && stage in 1..5) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(4.dp),
                        color = DeckColors.Sky,
                        trackColor = DeckColors.CardAlt
                    )
                }
                Surface(
                    color = Color(0xFF020617),
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, DeckColors.Border),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(1.dp)
                    ) {
                        log.forEach { line ->
                            Text(line, color = Color(0xFF86EFAC), fontSize = 10.5.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        }

        // Ошибка
        if (errMsg.isNotBlank()) {
            Surface(
                color = Color(0xFF3B0F0F),
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, Color(0xFF7F1D1D)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("⚠️ $errMsg", color = Color(0xFFFCA5A5), fontSize = 12.sp, modifier = Modifier.padding(10.dp))
            }
        }

        // === КНОПКИ ===
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = onCancel,
                enabled = !busy,
                modifier = Modifier.weight(0.32f),
                shape = RoundedCornerShape(8.dp)
            ) { Text("Отмена", fontSize = 13.sp) }

            Button(
                onClick = {
                    if (mediaBlockedReason != null) {
                        errMsg = mediaBlockedReason
                        return@Button
                    }
                    errMsg = ""
                    formatWord = ""
                    showConfirmStart = true
                },
                enabled = !busy && selectedMedia != null && mediaBlockedReason == null,
                modifier = Modifier.weight(0.68f),
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = DeckColors.Sky)
            ) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    when {
                        busy && stage > 0 -> "Этап $stage/5…"
                        busy -> "Выполняю…"
                        selectedMedia == null -> "Вставьте USB-флешку ↑"
                        mediaBlockedReason != null -> "Смените флешку ↑"
                        ssh222State && mediaReady -> "Далее (бэкап и Шаг 2) →"
                        else -> "Начать подготовку роутера →"
                    },
                    fontSize = 13.sp, fontWeight = FontWeight.Bold
                )
            }
        }

        TextButton(
            onClick = onCancel,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Отменить мастер", color = DeckColors.Muted, fontSize = 11.sp)
        }
    }

    // === ЧЕСТНОЕ ПРЕДУПРЕЖДЕНИЕ И ПОДТВЕРЖДЕНИЕ ПЕРЕД СТАРТОМ ===
    if (showConfirmStart) {
        val targetMediaSnap = selectedMedia
        val willFormatUsb = !mediaReady && targetMediaSnap != null
        val willInstallComps = allMissingComps.isNotEmpty() && !ssh222State
        AlertDialog(
            onDismissRequest = { if (!busy) showConfirmStart = false },
            title = {
                Text("Подтвердите подготовку роутера", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "После подтверждения программа выполнит на роутере следующие действия:",
                        color = DeckColors.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold
                    )

                    Text(
                        if (ssh222State)
                            "1. Резервная копия: сохранит полный бэкап (/opt + конфиг роутера) или конфиг в память приложения для безопасного отката."
                        else
                            "1. Резервная копия: сохранит текущий конфиг роутера в память приложения ДО любых изменений.",
                        color = DeckColors.Emerald, fontSize = 11.5.sp
                    )

                    if (willInstallComps) {
                        Text(
                            "2. Компоненты и перезагрузка: установит ${allMissingComps.joinToString(", ")} и дождётся автоматической перезагрузки роутера (~60–90 сек). Не выключайте питание.",
                            color = DeckColors.Sky, fontSize = 11.5.sp
                        )
                    }

                    if (willFormatUsb) {
                        Surface(
                            color = Color(0xFF3B0F0F),
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, DeckColors.Rose.copy(0.7f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    "⚠️ ВСЯ ИНФОРМАЦИЯ НА USB-ФЛЕШКЕ БУДЕТ СТЁРТА!",
                                    color = DeckColors.Rose, fontWeight = FontWeight.Bold, fontSize = 12.sp
                                )
                                Text(
                                    "Накопитель «${targetMediaSnap?.label ?: targetMediaSnap?.name}» " +
                                        "(${targetMediaSnap?.totalMb ?: 0} МБ, ФС: ${targetMediaSnap?.fsType?.ifBlank { "?" }}) " +
                                        "будет переформатирован в swap + ext4. Если на флешке есть нужные файлы — сначала скопируйте их.",
                                    color = Color(0xFFFCA5A5), fontSize = 11.sp
                                )
                            }
                        }
                    } else {
                        Text(
                            "• USB-флешка «${targetMediaSnap?.label ?: targetMediaSnap?.name}» уже в ext4 — форматировать и стирать файлы НЕ будем.",
                            color = DeckColors.Emerald, fontSize = 11.5.sp
                        )
                    }

                    Text(
                        if (ssh222State)
                            "• Проверит службы (Entware :222 уже работает) и перейдёт к Шагу 2 (установка обхода и Wi-Fi)."
                        else
                            "• Включит нужные службы, установит Entware на флешку и дождётся запуска SSH :222.",
                        color = DeckColors.Text, fontSize = 11.5.sp
                    )

                    if (willFormatUsb) {
                        Text("Введите EXT4 для подтверждения:", color = DeckColors.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        OutlinedTextField(
                            value = formatWord,
                            onValueChange = { formatWord = it },
                            placeholder = { Text("EXT4") },
                            singleLine = true,
                            enabled = !busy
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !busy && (!willFormatUsb || formatWord.trim().equals("EXT4", true)),
                    colors = ButtonDefaults.buttonColors(containerColor = if (willFormatUsb) DeckColors.Rose else DeckColors.Emerald),
                    onClick = {
                        showConfirmStart = false
                        formatWord = ""
                        scope.launch {
                            busy = true
                            errMsg = ""
                            log = emptyList()
                            try {
                                // === ЭТАП 1/5: ЧЕСТНЫЙ БЭКАП ДО ИЗМЕНЕНИЙ ===
                                stage = 1
                                addLog("=== Этап 1/5: Создаю резервную копию до изменений ===")
                                var backupOk = false
                                if (ssh222State) {
                                    val tmpFile = prefs.allocateStreamBackupTempFile("Полный_до_мастера", "tar.gz")
                                    val streamedSize = withContext(Dispatchers.IO) {
                                        runCatching {
                                            Gboxcore.pullFileSSH(
                                                host, prefs.sshPort, prefs.sshUser,
                                                ssh222PassInput.ifBlank { prefs.sshPass },
                                                GboxScripts.FULL_BACKUP_TAR_CMD,
                                                tmpFile.absolutePath
                                            )
                                        }.getOrDefault(0L)
                                    }
                                    val crcOk = if (streamedSize > 50_000L) withContext(Dispatchers.IO) {
                                        prefs.verifyGzipArchive(tmpFile).isSuccess
                                    } else false
                                    if (streamedSize > 50_000L && crcOk) {
                                        val entry = prefs.commitStreamedBackupFile(
                                            tmpFile,
                                            "Полный до мастера",
                                            curPassport.model,
                                            format = "tar_v2",
                                            isProtected = true
                                        )
                                        onBackupSaved(entry)
                                        addLog("✓ Полный бэкап (.tar.gz) сохранён: ${entry.sizeBytes / 1024} КБ")
                                        backupOk = true
                                    } else {
                                        tmpFile.delete()
                                    }
                                }
                                if (!backupOk) {
                                    val cfgRes = RciClient.fetchRunningConfig(host, user, pass)
                                    cfgRes.fold(
                                        onSuccess = { cfg ->
                                            if (cfg.isNotBlank()) {
                                                val entry = prefs.saveBackup(
                                                    label = "Конфиг до мастера",
                                                    model = curPassport.model,
                                                    configText = cfg,
                                                    isProtected = true
                                                )
                                                onBackupSaved(entry)
                                                addLog("✓ Бэкап конфига роутера сохранён (${entry.sizeBytes / 1024} КБ)")
                                                backupOk = true
                                            }
                                        },
                                        onFailure = { e ->
                                            addLog("✗ Ошибка чтения конфига для бэкапа: ${e.message}")
                                        }
                                    )
                                }
                                if (!backupOk) {
                                    errMsg = "Не удалось создать резервную копию до изменений. Установка остановлена ради безопасности."
                                    busy = false; stage = 0; return@launch
                                }

                                // === ЭТАП 2/5: КОМПОНЕНТЫ ПРОШИВКИ + ОЖИДАНИЕ ПЕРЕЗАГРУЗКИ ===
                                stage = 2
                                val compsNeededNow = (buildList {
                                    if (!curPassport.hasOpkgComp) add("opkg")
                                    if (!curPassport.hasNetfilterComp) add("opkg-kmod-netfilter")
                                    if (!curPassport.hasWebdavComp) add("webdav")
                                    if (!curPassport.hasSshComp) add("ssh")
                                }).distinct()
                                val reqCompsNow = buildList {
                                    if (!curPassport.hasOpkgComp) add("opkg")
                                    if (!curPassport.hasNetfilterComp) add("opkg-kmod-netfilter")
                                }
                                if (compsNeededNow.isNotEmpty() && !curPassport.ssh222Open) {
                                    addLog("=== Этап 2/5: Устанавливаю компоненты (${compsNeededNow.joinToString(", ")}) ===")
                                    var reqRes = withContext(Dispatchers.IO) {
                                        RciClient.installComponents(host, user, pass, compsNeededNow)
                                    }
                                    if (reqRes.isFailure && reqCompsNow.isNotEmpty() && compsNeededNow.size > reqCompsNow.size) {
                                        addLog("[WARN] Полный набор отклонён (${reqRes.exceptionOrNull()?.message}), ставлю обязательные: ${reqCompsNow.joinToString(", ")}")
                                        reqRes = withContext(Dispatchers.IO) {
                                            RciClient.installComponents(host, user, pass, reqCompsNow)
                                        }
                                    }
                                    reqRes.fold(
                                        onSuccess = { msg -> addLog("✓ $msg") },
                                        onFailure = { e ->
                                            errMsg = "Не удалось установить компоненты: ${e.message}\nПроверьте интернет на роутере."
                                            addLog("✗ ${e.message}")
                                            busy = false; stage = 0; return@launch
                                        }
                                    )
                                    addLog("   Не выключайте роутер — жду скачивание и перезагрузку (~60-90 сек)…")
                                    delay(15000)
                                    var sawReboot = false
                                    var rebootOk = false
                                    for (attempt in 1..45) {
                                        val probe = withContext(Dispatchers.IO) { RciClient.probePassport(host, user, pass) }
                                        val np = probe.getOrNull()
                                        if (np == null) {
                                            sawReboot = true
                                            if (attempt % 2 == 1) addLog("   роутер перезагружается ($attempt/45)…")
                                        } else {
                                            val reqReady = np.hasOpkgComp && np.hasNetfilterComp
                                            val allReady = reqReady &&
                                                (!compsNeededNow.contains("webdav") || np.hasWebdavComp) &&
                                                (!compsNeededNow.contains("ssh") || np.hasSshComp)
                                            if (allReady || (sawReboot && reqReady)) {
                                                applyPassport(np)
                                                rebootOk = true
                                                addLog("✓ Роутер снова в сети! OPKG=${np.hasOpkgComp}, Netfilter=${np.hasNetfilterComp}")
                                                break
                                            }
                                            if (sawReboot && !reqReady) {
                                                applyPassport(np)
                                                errMsg = "Роутер перезагрузился, но OPKG или Netfilter ещё не активны. Проверьте интернет на роутере."
                                                addLog("✗ Обязательные компоненты не активны после перезагрузки")
                                                busy = false; stage = 0; return@launch
                                            }
                                            if (attempt % 3 == 0) addLog("   роутер ещё качает модули перед перезагрузкой ($attempt/45)…")
                                        }
                                        delay(4000)
                                    }
                                    if (!rebootOk) {
                                        errMsg = "Не дождался возврата роутера за 3 минуты. Когда Wi-Fi восстановится, нажмите «Проверить флешку заново»."
                                        addLog("✗ Таймаут ожидания перезагрузки")
                                        busy = false; stage = 0; return@launch
                                    }
                                    // После перезагрузки USB-диск может монтироваться на 3-6 секунд позже веб-интерфейса
                                    if (selectedMedia == null) {
                                        for (w in 1..4) {
                                            delay(3000)
                                            val p2 = withContext(Dispatchers.IO) { RciClient.probePassport(host, user, pass) }.getOrNull()
                                            if (p2 != null) {
                                                applyPassport(p2)
                                                if (selectedMedia != null) break
                                            }
                                        }
                                    }
                                } else {
                                    addLog("=== Этап 2/5: Компоненты прошивки уже готовы — пропускаю ===")
                                }

                                // === ЭТАП 3/5: РАЗМЕТКА USB В EXT4 (ЕСЛИ ЕЩЁ НЕ EXT4) ===
                                stage = 3
                                val curSel = selectedMedia
                                if (curSel == null) {
                                    errMsg = "Накопитель не найден после перезагрузки. Нажмите «Проверить флешку заново»."
                                    addLog("✗ Накопитель не найден")
                                    busy = false; stage = 0; return@launch
                                }
                                if (!mediaReady) {
                                    val mName = curSel.name
                                    addLog("=== Этап 3/5: Форматирую $mName (${curSel.label}) в swap + ext4 ===")
                                    val fmtRes = withContext(Dispatchers.IO) {
                                        RciClient.initializeMediaExt4(host, user, pass, mName)
                                    }
                                    fmtRes.fold(
                                        onSuccess = { addLog("✓ $it") },
                                        onFailure = { e ->
                                            errMsg = "Не удалось отформатировать флешку: ${e.message}"
                                            addLog("✗ ${e.message}")
                                            busy = false; stage = 0; return@launch
                                        }
                                    )
                                    addLog("   жду завершения разметки в ext4 (до 90 сек)…")
                                    var formattedOk = false
                                    for (attempt in 1..30) {
                                        delay(3000)
                                        val checkPassport = withContext(Dispatchers.IO) {
                                            RciClient.probePassport(host, user, pass)
                                        }.getOrNull()
                                        if (checkPassport != null) curPassport = checkPassport
                                        val list = checkPassport?.mediaList.orEmpty()
                                        val found = list.firstOrNull { it.name == mName && it.isExt4 }
                                            ?: list.firstOrNull { it.name == mName && !it.fsType.equals("swap", ignoreCase = true) }
                                            ?: list.firstOrNull { it.name == mName }
                                        if (found?.isExt4 == true) {
                                            addLog("✓ Флешка готова: ext4 (${found.freeMb}/${found.totalMb} МБ)")
                                            selectedMedia = found
                                            mediaReady = true
                                            formattedOk = true
                                            break
                                        }
                                        addLog("   попытка $attempt/30: ${found?.fsType ?: "?"}")
                                    }
                                    if (!formattedOk) {
                                        errMsg = "Роутер ещё не завершил разметку в ext4 за 90 сек. Подождите ~20 сек и нажмите «Проверить флешку заново»."
                                        addLog("✗ Таймаут разметки ext4")
                                        busy = false; stage = 0; return@launch
                                    }
                                } else {
                                    addLog("=== Этап 3/5: Накопитель уже в ext4 — форматирование не требуется ===")
                                }

                                // === ЭТАП 4/5: СЕРВИСЫ + УСТАНОВКА ENTWARE ===
                                stage = 4
                                val canSsh22 = curPassport.hasSshComp
                                val canWebdav = curPassport.hasWebdavComp
                                if (curPassport.ssh222Open) {
                                    if (!curPassport.webdavEnabled && canWebdav) {
                                        addLog("=== Этап 4/5: Включаю WebDAV (Entware :222 уже работает) ===")
                                        val r = withContext(Dispatchers.IO) {
                                            RciClient.enableServicesViaRci(host, user, pass, canSsh22, true, false)
                                        }
                                        r.fold(
                                            onSuccess = { addLog("✓ $it") },
                                            onFailure = {
                                                errMsg = "Не удалось включить сервисы: ${it.message}"
                                                addLog("✗ ${it.message}"); busy = false; stage = 0; return@launch
                                            }
                                        )
                                    } else {
                                        addLog("=== Этап 4/5: Entware :222 уже запущен ===")
                                    }
                                    stage = 5
                                    if (ssh222PassInput.isNotBlank()) prefs.sshPass = ssh222PassInput
                                    prefs.entwareInstalled = true
                                    prefs.adguardInstalled = adguardAlready
                                    prefs.optAdguard = if (adguardAlready) false else wantAdguard
                                    prefs.lastInstallTs = System.currentTimeMillis()
                                    busy = false
                                    onFinished(true, adguardAlready)
                                    return@launch
                                }

                                if (!canSsh22 && !canWebdav) {
                                    addLog("=== Этап 4/5: Компоненты WebDAV/SSH:22 не установлены — перехожу к онлайн-установке Entware ===")
                                } else {
                                    addLog("=== Этап 4/5: Включаю сервисы (WebDAV=$canWebdav, SSH:22=$canSsh22) и ставлю Entware ===")
                                    val svcRes = withContext(Dispatchers.IO) {
                                        RciClient.enableServicesViaRci(host, user, pass, enableSsh = canSsh22, enableWebdav = canWebdav, enableFtp = false)
                                    }
                                    svcRes.fold(
                                        onSuccess = { addLog("✓ $it") },
                                        onFailure = {
                                            errMsg = "Не удалось включить сервисы: ${it.message}"
                                            addLog("✗ ОШИБКА: ${it.message}")
                                            busy = false; stage = 0; return@launch
                                        }
                                    )
                                }

                                val selMedia = selectedMedia!!
                                val fallbackRef = when {
                                    selMedia.isInternalStorage && selMedia.uuid.isBlank() -> "storage:/"
                                    selMedia.uuid.isNotBlank() -> "${selMedia.uuid}:/"
                                    else -> "${selMedia.label}:/"
                                }
                                val diskRef = withContext(Dispatchers.IO) {
                                    RciClient.detectOpkgDiskRef(host, user, pass)
                                }.getOrElse { fallbackRef }
                                addLog("✓ diskRef: $diskRef")
                                curPassport = withContext(Dispatchers.IO) {
                                    RciClient.probePassport(host, user, pass).getOrDefault(curPassport)
                                }
                                val targetMedia = curPassport.mediaList.firstOrNull {
                                    it.name == selMedia.name && (it.isExt4 || it.usedBy.contains("opkg"))
                                } ?: selMedia

                                addLog("   заливка ${curPassport.entwareInstaller} + opkg disk + initrc…")
                                val webdavRes = if (canWebdav) {
                                    withContext(Dispatchers.IO) {
                                        OfflineAssets.uploadEntwareViaWebdavAndConfigure(
                                            context = ctx,
                                            passport = curPassport,
                                            user = user,
                                            pass = pass,
                                            targetMedia = targetMedia
                                        ) { msg -> addLog("   $msg") }
                                    }
                                } else {
                                    Result.failure(IllegalStateException("Компонент WebDAV не установлен"))
                                }
                                if (webdavRes.isSuccess) {
                                    addLog("✓ ${webdavRes.getOrNull()}")
                                } else {
                                    addLog("[WARN] WebDAV-заливка не удалась: ${webdavRes.exceptionOrNull()?.message}")
                                    addLog("   Пробую онлайн-установку NDMS по URL (${curPassport.entwareArch})…")
                                    val urls = RciClient.buildEntwareUrls(curPassport.entwareArch, curPassport.entwareInstaller)
                                    val installRes = withContext(Dispatchers.IO) {
                                        RciClient.installEntwareViaUrl(host, user, pass, diskRef, urls)
                                    }
                                    installRes.fold(
                                        onSuccess = { addLog("✓ $it") },
                                        onFailure = {
                                            errMsg = "Entware не установлен: ${it.message}"
                                            addLog("✗ ОШИБКА: ${it.message}")
                                            busy = false; stage = 0; return@launch
                                        }
                                    )
                                }

                                // === ЭТАП 5/5: ЖДЁМ SSH :222 ===
                                stage = 5
                                addLog("=== Этап 5/5: Жду запуск SSH :222 (60-90 сек) ===")
                                var sshUp = false
                                for (attempt in 1..40) {
                                    delay(3000)
                                    val ok = withContext(Dispatchers.IO) { Gboxcore.probeTCP(host, 222, 3000) }
                                    if (attempt % 3 == 0 || ok) {
                                        addLog("   попытка $attempt/40 → ${if (ok) "OK!" else "refused"}")
                                    }
                                    if (ok) { sshUp = true; break }
                                }
                                if (!sshUp) {
                                    errMsg = "SSH :222 не поднялся за 120 сек. NDMS может ещё разворачивать installer — подождите 30 сек и нажмите ещё раз."
                                    addLog("✗ ТАЙМАУТ :222")
                                    busy = false; stage = 0; return@launch
                                }

                                addLog("✓ SSH :222 доступен")
                                addLog("=== ПОДГОТОВКА РОУТЕРА ЗАВЕРШЕНА ===")
                                prefs.sshPass = "keenetic"
                                prefs.entwareInstalled = true
                                prefs.adguardInstalled = adguardAlready
                                prefs.optAdguard = if (adguardAlready) false else wantAdguard
                                prefs.lastInstallTs = System.currentTimeMillis()
                                busy = false
                                onFinished(true, adguardAlready)
                            } catch (e: Exception) {
                                errMsg = e.message ?: "Ошибка: ${e.javaClass.simpleName}"
                                addLog("✗ ИСКЛЮЧЕНИЕ: ${e.message}")
                                busy = false; stage = 0
                            }
                        }
                    }
                ) {
                    Text(
                        if (willFormatUsb) "Подтверждаю — стереть USB и начать" else "Подтвердить и начать",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmStart = false }, enabled = !busy) {
                    Text("Отмена")
                }
            }
        )
    }
}

/**
 * Информационный тумблер — показывает состояние, но НЕ реагирует на клик.
 * Голубой "ВКЛЮЧИТСЯ САМО" = сейчас выключено, включится автоматически при запуске.
 * Зелёный "ВКЛ" = уже включено.
 */
@Composable
private fun FrozenToggle(title: String, subtitle: String, currentlyOn: Boolean) {
    Surface(
        color = DeckColors.CardAlt,
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, if (currentlyOn) DeckColors.Emerald.copy(0.4f) else DeckColors.Sky.copy(0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                if (currentlyOn) Icons.Outlined.CheckCircle else Icons.Outlined.Schedule,
                null,
                tint = if (currentlyOn) DeckColors.Emerald else DeckColors.Sky,
                modifier = Modifier.size(16.dp)
            )
            Column(Modifier.weight(1f)) {
                Text(title, color = DeckColors.Text, fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp)
                Text(subtitle, color = DeckColors.Muted, fontSize = 10.5.sp)
            }
            StatusTag(
                if (currentlyOn) "ВКЛ" else "ВКЛЮЧИТСЯ САМО",
                if (currentlyOn) DeckColors.Emerald else DeckColors.Sky
            )
        }
    }
}
