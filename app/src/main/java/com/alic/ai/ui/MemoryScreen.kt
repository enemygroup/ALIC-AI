package com.alic.ai.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.alic.ai.data.MemItem
import com.alic.ai.data.MemoryItems

private fun iconFor(folder: String) = when (folder.lowercase()) {
    "study" -> "📚"
    "work" -> "💼"
    "task" -> "✅"
    "rule" -> "📜"
    "alic" -> "🤖"
    else -> "📁"
}

/** Folder memory. Items stay until the user deletes them. ALIC never adds items on its own. */
@Composable
fun MemoryScreen(vm: AlicViewModel, nav: NavController) {
    val s = vm.settings
    val folders = MemoryItems.folders(s.memoryFolders)
    val items = MemoryItems.list(s.memoryItemsJson)
    var open by remember { mutableStateOf<String?>(null) }
    var newFolder by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }

    fun saveItems(list: List<MemItem>) {
        vm.updateSettings { it.copy(memoryItemsJson = MemoryItems.toJson(list)) }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Memory", onBack = { if (open != null) open = null else nav.popBackStack() }) {}
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            val current = open
            if (current == null) {
                Text(
                    "Say \"memory me study folder me save karo: ...\" and ALIC will save it here. It stays until you delete it.",
                    color = C.Sub, fontSize = 12.sp, modifier = Modifier.padding(bottom = 10.dp)
                )
                folders.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                        pair.forEach { f ->
                            val count = items.count { it.folder.equals(f, ignoreCase = true) }
                            NeoCard(Modifier.weight(1f).clickable2 { open = f }) {
                                Text(iconFor(f), fontSize = 30.sp)
                                Text(f, color = C.Text, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                                Text("$count saved", color = C.Sub, fontSize = 12.sp)
                            }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
                NeoCard(Modifier.fillMaxWidth()) {
                    Text("Add folder", color = C.Text, fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(newFolder, { if (it.length <= 20) newFolder = it }, label = { Text("Folder name") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(), colors = fieldColors(), shape = RoundedCornerShape(14.dp))
                    Spacer(Modifier.height(8.dp))
                    RedButton("Create folder", {
                        val name = newFolder.trim()
                        when {
                            name.isBlank() -> msg = "Type a folder name."
                            folders.any { it.equals(name, ignoreCase = true) } -> msg = "This folder already exists."
                            else -> {
                                vm.updateSettings { it.copy(memoryFolders = MemoryItems.joinFolders(folders + name)) }
                                newFolder = ""; msg = "Folder \"$name\" created."
                            }
                        }
                    }, Modifier.fillMaxWidth())
                }
            } else {
                val folderItems = items.withIndex().filter { it.value.folder.equals(current, ignoreCase = true) }
                Text("${iconFor(current)}  $current", color = C.Text, fontWeight = FontWeight.Bold, fontSize = 20.sp, modifier = Modifier.padding(bottom = 10.dp))
                NeoCard(Modifier.fillMaxWidth()) {
                    OutlinedTextField(note, { note = it }, label = { Text("Write a note") },
                        modifier = Modifier.fillMaxWidth(), colors = fieldColors(), shape = RoundedCornerShape(14.dp))
                    Spacer(Modifier.height(8.dp))
                    RedButton("Save to $current", {
                        if (note.isBlank()) msg = "Write something first."
                        else {
                            saveItems(items + MemItem(current, note.trim(), System.currentTimeMillis()))
                            note = ""; msg = "Saved to $current."
                        }
                    }, Modifier.fillMaxWidth())
                }
                Spacer(Modifier.height(12.dp))
                if (folderItems.isEmpty()) Text("Nothing saved here yet.", color = C.Sub, fontSize = 13.sp)
                folderItems.forEach { (index, it) ->
                    NeoCard(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                        Text(it.text, color = C.Text, fontSize = 14.sp)
                        Spacer(Modifier.height(6.dp))
                        GhostButton("Delete", { saveItems(items.filterIndexed { i, _ -> i != index }) }, Modifier.fillMaxWidth())
                    }
                }
            }
            if (msg.isNotBlank()) Text(msg, color = C.Sub, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

private fun Modifier.clickable2(onClick: () -> Unit): Modifier = this.then(Modifier.clickable(onClick = onClick))
