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
 * Мастер 1/2: Сервисы + подготовка флешки + установка Entware.
 *
 * Логика:
 *  - Тумблеры WebDAV и SSH — ЗАМОРОЖЕНЫ (обязательны, переключить нельзя).
 *    Показывают текущее состояние ИЛИ "БУДЕТ ВКЛЮЧЕНО" красным.
 *  - AdGuard — опционален. Если уже установлен — показываем "✓ УЖЕ ЕСТЬ",
 *    настройки не трогаем (пользователь подтвердил — хорошо настроен).
 *  - Кнопка "Подготовить флешку" — media initialize ext4 (п. 3.105).
 *  - Кнопка "Далее" → каскад:
 *      Этап 1: enableServicesViaRci(ssh+webdav)          ← тумблеры вкл
 *      Этап 2: detectOpkgDiskRef                         ← UUID флешки
 *      Этап 3: installEntwareViaUrl(opkg disk + initrc)  ← NDMS качает+разворачивает
 *      Этап 4: ждём :222 (dropbear)                      ← Entware готов
 *      Этап 5: опционально AdGuard — оставляем как есть или ставим
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupMasterScreen(
    passport: RouterPassport,
    host: String,
    user: String,
    pass: String,
    prefs: Prefs,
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
    var stage by remember { mutableStateOf(0) }              // 0=ожидание, 1-5=этапы
    var errMsg by remember { mutableStateOf("") }
    var log by remember { mutableStateOf(listOf<String>()) }
    var showConfirmFormat by remember { mutableStateOf(false) }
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
            Text("Подготовка", color = DeckColors.Sky, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }

        // === КОМПОНЕНТЫ ПРОШИВКИ (если на роутере не хватает OPKG / Netfilter / WebDAV) ===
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
                        if (missingReqComps.isNotEmpty()) "НУЖНЫ КОМПОНЕНТЫ ПРОШИВКИ" else "ДОП. КОМПОНЕНТЫ ПРОШИВКИ",
                        color = if (missingReqComps.isNotEmpty()) DeckColors.Amber else DeckColors.Sky,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
                Text(
                    "На чистом роутере эти модули обычно выключены. Программа сама установит их через роутер и дождётся его автоматической перезагрузки (60–90 сек).",
                    color = DeckColors.Muted, fontSize = 11.sp
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("OPKG (Entware)", color = DeckColors.Text, fontSize = 12.sp)
                    StatusTag(if (curPassport.hasOpkgComp) "ОК" else "НУЖЕН", if (curPassport.hasOpkgComp) DeckColors.Emerald else DeckColors.Amber)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Модули ядра Netfilter", color = DeckColors.Text, fontSize = 12.sp)
                    StatusTag(if (curPassport.hasNetfilterComp) "ОК" else "НУЖЕН", if (curPassport.hasNetfilterComp) DeckColors.Emerald else DeckColors.Amber)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Сервер WebDAV (быстрая заливка)", color = DeckColors.Text, fontSize = 12.sp)
                    StatusTag(if (curPassport.hasWebdavComp) "ОК" else "ДОУСТАНОВИТСЯ", if (curPassport.hasWebdavComp) DeckColors.Emerald else DeckColors.Sky)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Сервер SSH :22", color = DeckColors.Text, fontSize = 12.sp)
                    StatusTag(if (curPassport.hasSshComp) "ОК" else "ДОУСТАНОВИТСЯ", if (curPassport.hasSshComp) DeckColors.Emerald else DeckColors.Sky)
                }
                Button(
                    onClick = {
                        scope.launch {
                            busy = true
                            errMsg = ""
                            log = emptyList()
                            val toInstall = allMissingComps.distinct()
                            addLog("=== Установка компонентов: ${toInstall.joinToString(", ")} ===")
                            var reqRes = withContext(Dispatchers.IO) {
                                RciClient.installComponents(host, user, pass, toInstall)
                            }
                            if (reqRes.isFailure && missingReqComps.isNotEmpty() && toInstall.size > missingReqComps.size) {
                                addLog("[WARN] Полный набор отклонён (${reqRes.exceptionOrNull()?.message}), пробую только обязательные: ${missingReqComps.joinToString(", ")}")
                                reqRes = withContext(Dispatchers.IO) {
                                    RciClient.installComponents(host, user, pass, missingReqComps)
                                }
                            }
                            reqRes.fold(
                                onSuccess = { msg ->
                                    addLog("✓ $msg")
                                    addLog("   Не выключайте роутер — жду скачивание и перезагрузку (~60-90 сек)…")
                                    delay(15000)
                                    var sawReboot = false
                                    var updated = false
                                    for (attempt in 1..45) {
                                        val probe = withContext(Dispatchers.IO) {
                                            RciClient.probePassport(host, user, pass)
                                        }
                                        val np = probe.getOrNull()
                                        if (np == null) {
                                            sawReboot = true
                                            if (attempt % 2 == 1) addLog("   роутер перезагружается ($attempt/45)…")
                                        } else {
                                            val reqReady = np.hasOpkgComp && np.hasNetfilterComp
                                            val allReady = reqReady &&
                                                (!toInstall.contains("webdav") || np.hasWebdavComp) &&
                                                (!toInstall.contains("ssh") || np.hasSshComp)
                                            if (allReady || (sawReboot && reqReady)) {
                                                applyPassport(np)
                                                updated = true
                                                addLog("✓ Роутер снова в сети! OPKG=${np.hasOpkgComp}, Netfilter=${np.hasNetfilterComp}")
                                                break
                                            }
                                            if (sawReboot && !reqReady) {
                                                applyPassport(np)
                                                updated = true
                                                errMsg = "Роутер перезагрузился, но OPKG или Netfilter ещё не активны. Проверьте интернет на роутере и нажмите «Проверить заново»."
                                                addLog("⚠️ Роутер вернулся в сеть, но обязательные компоненты не активны")
                                                break
                                            }
                                            if (attempt % 3 == 0) addLog("   роутер скачивает модули перед перезагрузкой ($attempt/45)…")
                                        }
                                        delay(4000)
                                    }
                                    if (!updated) {
                                        errMsg = "Роутер обновляется дольше 3 минут. Как только Wi-Fi появится снова, нажмите «Проверить заново»."
                                        addLog("✗ Таймаут ожидания перезагрузки")
                                    }
                                    busy = false
                                },
                                onFailure = { e ->
                                    errMsg = "Не удалось установить компоненты: ${e.message}\nПроверьте, что у роутера есть интернет, или установите «OPKG» и «Модули ядра Netfilter» в веб-интерфейсе роутера."
                                    addLog("✗ ${e.message}")
                                    busy = false
                                }
                            )
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = if (missingReqComps.isNotEmpty()) DeckColors.Amber.copy(0.9f) else DeckColors.Sky)
                ) {
                    Icon(Icons.Outlined.Inventory2, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Установить компоненты и дождаться перезагрузки", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = { refreshPassportFromRouter() },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Icon(Icons.Outlined.Refresh, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Проверить заново", fontSize = 12.sp)
                }
            }
        }

        // === ОБЯЗАТЕЛЬНЫЕ СЕРВИСЫ (заморожены) ===
        DeckCard(borderColor = DeckColors.Emerald.copy(0.4f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.Lock, null, tint = DeckColors.Emerald, modifier = Modifier.size(18.dp))
                Text("ОБЯЗАТЕЛЬНЫЕ СЕРВИСЫ", color = DeckColors.Emerald, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
            Text(
                "Эти сервисы нужны для заливки архива и управления. Включатся автоматически при нажатии «Далее».",
                color = DeckColors.Muted, fontSize = 11.sp
            )
            FrozenToggle(
                title = "WebDAV :80/install",
                subtitle = "Файловый сервер для заливки архива Entware с телефона",
                currentlyOn = webdavState
            )
            FrozenToggle(
                title = "SSH :22",
                subtitle = "Системный SSH роутера (опционально, если установлен компонент)",
                currentlyOn = ssh22State
            )
            HorizontalDivider(color = DeckColors.Border)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(
                    if (ssh222State) Icons.Outlined.CheckCircle else Icons.Outlined.Schedule,
                    null, tint = if (ssh222State) DeckColors.Emerald else DeckColors.Amber,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    if (ssh222State) "Entware уже развёрнут (SSH :222 живой)"
                    else "Entware ещё не развёрнут (SSH :222 поднимется сам на «Далее», пароль будет keenetic)",
                    color = if (ssh222State) DeckColors.Emerald else DeckColors.Amber,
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
                                if (readyItem) "EXT4" else "НУЖНА ПОДГОТОВКА",
                                if (readyItem) DeckColors.Emerald else DeckColors.Amber
                            )
                        }
                    }
                }

                if (!mediaReady) {
                    Text(
                        "⚠️ Подготовка ПЕРЕФОРМАТИРУЕТ флешку: удалит все файлы, создаст swap + ext4. " +
                        "Это уничтожит старые данные — если там что-то важное, сначала сохраните.",
                        color = DeckColors.Amber, fontSize = 11.sp
                    )
                    Button(
                        onClick = { formatWord = ""; showConfirmFormat = true },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = DeckColors.Amber.copy(0.85f))
                    ) {
                        Icon(Icons.Outlined.Storage, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Подготовить флешку (ext4)", fontSize = 13.sp)
                    }
                } else {
                    StatusTag("✓ УЖЕ ГОТОВА (ext4)", DeckColors.Emerald)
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
                modifier = Modifier.weight(0.35f),
                shape = RoundedCornerShape(8.dp)
            ) { Text("Отмена", fontSize = 13.sp) }

            Button(
                onClick = {
                    if (missingReqComps.isNotEmpty() && !ssh222State) {
                        errMsg = "Сначала установите обязательные компоненты прошивки (OPKG и Netfilter)"
                        return@Button
                    }
                    if (selectedMedia == null) {
                        errMsg = "Флешка не выбрана"
                        return@Button
                    }
                    if (!mediaReady) {
                        errMsg = "Сначала подготовьте флешку (ext4)"
                        return@Button
                    }
                    if (ssh222State) {
                        // Entware уже жив → только добить WebDAV если надо, и на Шаг 2/2.
                        scope.launch {
                            busy = true; errMsg = ""; log = emptyList()
                            try {
                                if (!webdavState && curPassport.hasWebdavComp) {
                                    stage = 1
                                    addLog("=== Этап 1/4: Включаю обязательные сервисы (WebDAV) ===")
                                    val r = withContext(Dispatchers.IO) {
                                        RciClient.enableServicesViaRci(host, user, pass, curPassport.hasSshComp, true)
                                    }
                                    r.fold(
                                        onSuccess = { addLog("✓ $it") },
                                        onFailure = {
                                            errMsg = "Не удалось включить сервисы: ${it.message}"
                                            addLog("✗ ${it.message}"); busy = false; stage = 0; return@launch
                                        }
                                    )
                                } else {
                                    addLog("=== Entware :222 уже запущен ===")
                                }
                                addLog("✓ Entware уже установлен — пропускаю Этапы 2-4")
                                if (ssh222PassInput.isNotBlank()) prefs.sshPass = ssh222PassInput
                                prefs.entwareInstalled = true
                                prefs.adguardInstalled = adguardAlready
                                prefs.optAdguard = if (adguardAlready) false else wantAdguard
                                prefs.lastInstallTs = System.currentTimeMillis()
                                busy = false
                                onFinished(true, adguardAlready)
                            } catch (e: Exception) {
                                errMsg = e.message ?: "Ошибка: ${e.javaClass.simpleName}"
                                addLog("✗ ИСКЛЮЧЕНИЕ: ${e.message}"); busy = false; stage = 0
                            }
                        }
                        return@Button
                    }
                    scope.launch {
                        busy = true
                        errMsg = ""
                        log = emptyList()
                        try {
                            // ЭТАП 1: включить обязательные сервисы (если компоненты установлены)
                            stage = 1
                            val canSsh22 = curPassport.hasSshComp
                            val canWebdav = curPassport.hasWebdavComp
                            if (!canSsh22 && !canWebdav) {
                                addLog("=== Этап 1/4: Компоненты WebDAV/SSH:22 не стоят — сразу перехожу к онлайн-установке Entware ===")
                            } else {
                                addLog("=== Этап 1/4: Включаю сервисы (WebDAV=$canWebdav, SSH:22=$canSsh22) ===")
                                val svcRes = withContext(Dispatchers.IO) {
                                    RciClient.enableServicesViaRci(
                                        host, user, pass,
                                        enableSsh = canSsh22,
                                        enableWebdav = canWebdav,
                                        enableFtp = false
                                    )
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

                            // ЭТАП 2: определить UUID флешки / storage
                            stage = 2
                            addLog("=== Этап 2/4: Определяю диск и архив Entware (${curPassport.entwareArch}) ===")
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

                            // ЭТАП 3: Сначала офлайн-установка через WebDAV с телефона (если есть WebDAV), иначе по URL под архитектуру роутера
                            stage = 3
                            addLog("=== Этап 3/4: Заливка ${curPassport.entwareInstaller} + opkg disk + initrc ===")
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
                                addLog("   Пробую онлайн-установку NDMS по URL (${curPassport.entwareArch})...")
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

                            // ЭТАП 4: ждать :222
                            stage = 4
                            addLog("=== Этап 4/4: Жду SSH :222 (60-90 сек) ===")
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
                                errMsg = "SSH :222 не поднялся за 120 сек. NDMS может ещё разворачивать installer. Проверьте через 30 сек."
                                addLog("✗ ТАЙМАУТ :222")
                                busy = false; stage = 0; return@launch
                            }

                            // УСПЕХ
                            stage = 5
                            addLog("✓ SSH :222 доступен")
                            addLog("=== УСТАНОВКА ЗАВЕРШЕНА ===")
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
                },
                enabled = !busy && (ssh222State || missingReqComps.isEmpty()) && mediaReady && selectedMedia != null,
                modifier = Modifier.weight(0.65f),
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(containerColor = DeckColors.Sky)
            ) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    when {
                        busy && stage > 0 -> "Этап $stage/4…"
                        busy -> "Выполняю…"
                        missingReqComps.isNotEmpty() && !ssh222State -> "Сначала установите компоненты ↑"
                        mediaReady -> "Далее →"
                        else -> "Сначала подготовьте флешку ↑"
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

    // === ДИАЛОГ ПОДГОТОВКИ ФЛЕШКИ ===
    if (showConfirmFormat) {
        val mediaName = selectedMedia?.name.orEmpty()
        AlertDialog(
            onDismissRequest = { if (!busy) showConfirmFormat = false },
            title = { Text("Подготовить флешку в ext4?", fontWeight = FontWeight.Bold, fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "ВСЕ ДАННЫЕ на ${selectedMedia?.label ?: "флешке"} будут безвозвратно удалены! " +
                        "Будет создана новая разметка: swap + ext4 (Справочник NDMS 5.1, п. 3.105).",
                        color = DeckColors.Rose, fontSize = 12.sp
                    )
                    Text("Введите EXT4 для подтверждения:", color = DeckColors.Text, fontSize = 12.sp)
                    OutlinedTextField(
                        value = formatWord,
                        onValueChange = { formatWord = it },
                        placeholder = { Text("EXT4") },
                        singleLine = true,
                        enabled = !busy
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !busy && formatWord.trim().equals("EXT4", true) && mediaName.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = DeckColors.Rose),
                    onClick = {
                        showConfirmFormat = false
                        formatWord = ""
                        scope.launch {
                            busy = true
                            errMsg = ""
                            log = emptyList()
                            addLog("=== media $mediaName initialize ext4 ===")
                            val res = withContext(Dispatchers.IO) {
                                RciClient.initializeMediaExt4(host, user, pass, mediaName)
                            }
                            res.fold(
                                onSuccess = {
                                    addLog("✓ $it")
                                    addLog("   ждём 10-30 сек, NDMS размечает в фоне…")
                                    var formattedOk = false
                                    for (attempt in 1..30) {
                                        delay(3000)
                                        val check = withContext(Dispatchers.IO) {
                                            RciClient.probePassport(host, user, pass)
                                        }
                                        val checkPassport = check.getOrNull()
                                        if (checkPassport != null) curPassport = checkPassport
                                        val list = checkPassport?.mediaList.orEmpty()
                                        val found = list.firstOrNull { it.name == mediaName && it.isExt4 }
                                            ?: list.firstOrNull { it.name == mediaName && !it.fsType.equals("swap", ignoreCase = true) }
                                            ?: list.firstOrNull { it.name == mediaName }
                                        if (found?.isExt4 == true) {
                                            addLog("✓ флешка готова: ext4 (${found.freeMb}/${found.totalMb} МБ)")
                                            selectedMedia = found
                                            mediaReady = true
                                            formattedOk = true
                                            break
                                        }
                                        addLog("   попытка $attempt/30: ${found?.fsType ?: "?"}")
                                    }
                                    if (!formattedOk) {
                                        errMsg = "Роутер ещё не завершил разметку в ext4 за 90 сек. Подождите ~20 сек и нажмите «Проверить флешку заново»."
                                        addLog("⚠️ Разметка в ext4 ещё идёт — проверьте флешку через 20 сек")
                                    }
                                    busy = false
                                },
                                onFailure = {
                                    addLog("✗ ${it.message}")
                                    errMsg = "Не удалось переформатировать: ${it.message}"
                                    busy = false
                                }
                            )
                        }
                    }
                ) { Text("Подготовить", fontSize = 13.sp, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmFormat = false }, enabled = !busy) { Text("Отмена") }
            }
        )
    }
}

/**
 * Информационный тумблер — показывает состояние, но НЕ реагирует на клик.
 * Голубой "ВКЛЮЧИТСЯ САМО" = сейчас выключено, включится автоматически на «Далее».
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