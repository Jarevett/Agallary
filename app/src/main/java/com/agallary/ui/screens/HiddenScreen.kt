package com.agallary.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agallary.data.MediaItem
import com.agallary.ui.GalleryViewModel
import com.agallary.ui.SelectionController
import com.agallary.ui.components.EmptyState
import com.agallary.ui.components.MediaCell
import com.agallary.ui.hashPin
import kotlinx.coroutines.launch

/**
 * 隐藏相册（加密入口）。
 *
 * 设计取舍：不做文件级加密/搬家。
 * 把用户的照片移动到应用私有目录，一旦应用被卸载或数据被清，文件就永久丢失；
 * 而且别的 App 仍然能在文件管理器里看到。这里采用「从所有列表屏蔽 + 入口验证」：
 * · 隐藏项写入本地表，MediaStore 查询结果里统一剔除；
 * · 进入本页需要 4–6 位 PIN（只存 SHA-256 哈希）。
 * 局限会在设置页与验收报告里写清楚，不假装是加密容器。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HiddenScreen(
    vm: GalleryViewModel,
    onBack: () -> Unit,
    onOpen: (List<MediaItem>, Int) -> Unit
) {
    val scope = rememberCoroutineScope()
    var pinHash by remember { mutableStateOf<String?>(null) }
    var ready by remember { mutableStateOf(false) }
    var unlocked by remember { mutableStateOf(false) }
    var settingPin by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var items by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    val selection = remember { SelectionController() }

    LaunchedEffect(Unit) {
        pinHash = vm.hiddenPinHash()
        ready = true
        if (pinHash == null) settingPin = true
    }

    fun reload() {
        scope.launch {
            loading = true
            items = vm.hiddenItems()
            loading = false
        }
    }

    LaunchedEffect(unlocked) { if (unlocked) reload() }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "返回") } },
                title = { Text("隐藏相册") },
                actions = {
                    if (unlocked) {
                        TextButton(onClick = { settingPin = true; input = "" }) { Text("修改 PIN") }
                    }
                }
            )
        },
        bottomBar = {
            if (unlocked && selection.active) {
                Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 3.dp) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            IconButton(
                                onClick = {
                                    vm.unhideItems(selection.items)
                                    selection.clear()
                                    reload()
                                },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(Icons.Default.VisibilityOff, "取消隐藏", modifier = Modifier.size(20.dp))
                            }
                            Text("取消隐藏", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when {
                !ready -> CircularProgressIndicator(Modifier.align(Alignment.Center).size(26.dp), strokeWidth = 2.dp)
                !unlocked -> Column(
                    Modifier.fillMaxSize().padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(Icons.Default.Lock, null, modifier = Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(14.dp))
                    Text("隐藏相册已加密", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "输入 PIN 解锁",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(16.dp))
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it.filter { c -> c.isDigit() }.take(6); error = null },
                        label = { Text("PIN") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (error != null) {
                        Text(error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                    }
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = {
                            if (hashPin(input) == pinHash) {
                                unlocked = true
                                input = ""
                            } else {
                                error = "PIN 不正确"
                            }
                        },
                        enabled = input.length >= 4
                    ) { Text("解锁") }
                }
                loading -> CircularProgressIndicator(Modifier.align(Alignment.Center).size(26.dp), strokeWidth = 2.dp)
                items.isEmpty() -> EmptyState(
                    title = "没有隐藏的媒体",
                    subtitle = "在时间流里长按选择，点「隐藏」即可。"
                )
                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(2.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(items, key = { _, it -> it.key }) { index, item ->
                        MediaCell(
                            item = item,
                            selection = selection,
                            onClick = {
                                if (selection.active) selection.toggle(item)
                                else onOpen(items, index)
                            },
                            onLongClick = { selection.enter(item) }
                        )
                    }
                }
            }
        }
    }

    if (settingPin) {
        PinDialog(
            firstTime = pinHash == null,
            onConfirm = { pin ->
                val hash = hashPin(pin)
                if (pinHash == null) {
                    // 首次设置：直接解锁，少一次输入
                    scope.launch {
                        vm.setHiddenPin(pin)
                        pinHash = hash
                        unlocked = true
                    }
                    settingPin = false
                } else {
                    scope.launch {
                        vm.setHiddenPin(pin)
                        pinHash = hash
                    }
                    settingPin = false
                }
            },
            onDismiss = { settingPin = false; if (pinHash == null) onBack() }
        )
    }
}

@Composable
private fun PinDialog(firstTime: Boolean, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var pin by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (firstTime) "设置隐藏相册 PIN" else "修改 PIN") },
        text = {
            Column {
                Text(
                    "4–6 位数字。忘记后无法进入隐藏相册，只能清除 PIN（设置页）。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = pin,
                    onValueChange = { pin = it.filter { c -> c.isDigit() }.take(6) },
                    label = { Text("新 PIN") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = confirm,
                    onValueChange = { confirm = it.filter { c -> c.isDigit() }.take(6) },
                    label = { Text("确认 PIN") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = pin.length >= 4 && pin == confirm,
                onClick = { onConfirm(pin) }
            ) { Text("确定") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}
