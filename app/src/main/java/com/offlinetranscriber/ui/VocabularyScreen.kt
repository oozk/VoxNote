package com.offlinetranscriber.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.offlinetranscriber.data.Backup
import com.offlinetranscriber.data.DuplicateKeywordException
import com.offlinetranscriber.data.KeywordEntity
import com.offlinetranscriber.vocab.BuiltInCategories
import com.offlinetranscriber.vocab.CommonWords
import com.offlinetranscriber.vocab.ImportAction
import com.offlinetranscriber.vocab.ImportPreview
import com.offlinetranscriber.vocab.KeywordExport
import com.offlinetranscriber.vocab.KeywordImport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun VocabularyScreen() {
    val app = LocalApp.current
    val c = app.appVm.container
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    val keywords by remember(query) { c.vocabulary.search(query) }.collectAsStateWithLifecycle(emptyList())
    val total by c.vocabulary.count.collectAsStateWithLifecycle(0)
    val counts by c.vocabulary.categoryCounts.collectAsStateWithLifecycle(emptyList())
    var editing by remember { mutableStateOf<KeywordEntity?>(null) }
    var adding by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf(setOf<Long>()) }
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var manageCategories by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var tab by rememberSaveable { mutableStateOf(0) }

    BackHandler(selection.isNotEmpty()) { selection = emptySet() }
    val active by c.live.active.collectAsStateWithLifecycle()
    val some = total > active.ids.size && active.ids.isNotEmpty()
    val visible = keywords.filter { filter == null || it.category == filter }

    Column(Modifier.fillMaxSize()) {
        AppTopBar(if (selection.isEmpty()) "My Vocabulary" else "${selection.size} selected") {
            if (selection.isNotEmpty()) {
                IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, "Delete selected") }
            }
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem(text = { Text("Paste many keywords") }, onClick = { menu = false; app.go("vocabulary/bulk") })
                DropdownMenuItem(text = { Text("Import a word list or backup") }, onClick = { menu = false; app.go("vocabulary/bulk?pick=true") })
                DropdownMenuItem(text = { Text("Export or back up") }, onClick = { menu = false; exporting = true })
                DropdownMenuItem(text = { Text("Manage categories") }, onClick = { menu = false; manageCategories = true })
                if (visible.isNotEmpty()) DropdownMenuItem(text = { Text("Select all shown") }, onClick = { menu = false; selection = visible.map { it.id }.toSet() })
            }
        }
        androidx.compose.material3.TabRow(selectedTabIndex = tab) {
            androidx.compose.material3.Tab(tab == 0, { tab = 0 }, text = { Text("Keywords ($total)") })
            androidx.compose.material3.Tab(tab == 1, { tab = 1 }, text = { Text("Replacements") })
        }
        if (tab == 1) { ReplacementsPanel(); return@Column }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = { adding = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 72.dp)) {
                        Icon(Icons.Filled.Add, null, Modifier.padding(end = 10.dp))
                        Text("ADD KEYWORD", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    }
                    BigButton("Paste many at once", Icons.Filled.ContentPaste, { app.go("vocabulary/bulk") }, secondary = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        BigButton("Import", Icons.Filled.FileOpen, { app.go("vocabulary/bulk?pick=true") }, Modifier.weight(1f), secondary = true)
                        BigButton("Export", Icons.Filled.IosShare, { exporting = true }, Modifier.weight(1f), secondary = true)
                    }
                    if (total == 0) InfoBanner("Add names, companies, products, acronyms and technical words that you want spelled correctly. " +
                        "They help the transcriber spell them right, and the app will suggest corrections when it gets them wrong.")
                    if (some) InfoBanner("The recogniser listens for ${active.ids.size} of your $total keywords now, marked \"Listening for it\". The others correct the text after it is written. " +
                        "Keywords with a star and those heard in this conversation go first.")
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                        leadingIcon = { Icon(Icons.Filled.Search, null) }, placeholder = { Text("Search $total keywords") })
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { FilterChip(filter == null, { filter = null }, label = { Text("All ($total)") }) }
                        items(counts.sortedBy { it.category }) { cc ->
                            FilterChip(filter == cc.category, { filter = if (filter == cc.category) null else cc.category }, label = { Text("${cc.category} (${cc.count})") })
                        }
                    }
                }
            }
            var lastCategory: String? = null
            visible.forEach { k ->
                if (k.category != lastCategory) {
                    lastCategory = k.category
                    item(key = "h_${k.category}") {
                        Text(k.category, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 18.dp, bottom = 4.dp))
                    }
                }
                item(key = k.id) {
                    val selected = k.id in selection
                    Row(Modifier.fillMaxWidth().combinedClickable(
                        onClick = { if (selection.isNotEmpty()) selection = if (selected) selection - k.id else selection + k.id else editing = k },
                        onLongClick = { selection = selection + k.id },
                    ).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (selection.isNotEmpty()) Checkbox(selected, { selection = if (selected) selection - k.id else selection + k.id })
                        Column(Modifier.weight(1f)) {
                            Text(k.phrase, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                            if (some && k.id in active.ids) Text("Listening for it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                            val alts = k.alternativeList
                            if (alts.isNotEmpty()) Text("Also: " + alts.joinToString(", "), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(onClick = { scope.launch { c.vocabulary.setPriority(k, !k.priority) } }) {
                            Icon(if (k.priority) Icons.Filled.Star else Icons.Filled.StarBorder,
                                if (k.priority) "Important (goes first)" else "Mark as important",
                                tint = if (k.priority) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    HorizontalDivider()
                }
            }
            if (visible.isEmpty() && total > 0) item { Text("No keywords match.", Modifier.padding(16.dp)) }
        }
    }

    if (adding || editing != null) KeywordEditor(editing, onDismiss = { adding = false; editing = null })
    if (confirmDelete) ConfirmDialog("Delete ${selection.size} keywords?", "This cannot be undone.", "Delete",
        onConfirm = { scope.launch { c.vocabulary.delete(selection.toList()); selection = emptySet() } },
        onDismiss = { confirmDelete = false }, destructive = true)
    if (exporting) ExportVocabularyDialog(total) { exporting = false }
    if (manageCategories) CategoryManager { manageCategories = false }
}

/** A listed wrong spelling that is a word of its own would change what people really said. */
internal fun ordinaryWarning(phrase: String, alternatives: List<String>): String? {
    val risky = alternatives.map { it.trim() }.filter { it.isNotEmpty() && !it.equals(phrase.trim(), true) }.mapNotNull { a -> CommonWords.ordinaryIn(a).takeIf { it.isNotEmpty() }?.let { a to it } }
    if (risky.isEmpty()) return null
    return risky.joinToString(" ") { (a, l) -> "\"$a\" is an ordinary word in ${l.joinToString(" and ")}." } + " Every time somebody says it, it becomes \"${phrase.trim()}\". Leave it out unless you want that."
}

/** The simple "add / edit keyword" form. */
@Composable
fun KeywordEditor(existing: KeywordEntity?, onDismiss: () -> Unit) {
    val app = LocalApp.current
    val c = app.appVm.container
    val scope = rememberCoroutineScope()
    val categories by c.vocabulary.categoryList.collectAsStateWithLifecycle(emptyList())
    var phrase by remember { mutableStateOf(existing?.phrase ?: "") }
    var alternatives by remember { mutableStateOf(existing?.alternativeList?.joinToString("\n") ?: "") }
    var pronunciation by remember { mutableStateOf(existing?.pronunciation ?: "") }
    var category by remember { mutableStateOf(existing?.category ?: BuiltInCategories.CUSTOM) }
    var notes by remember { mutableStateOf(existing?.notes ?: "") }
    var priority by remember { mutableStateOf(existing?.priority ?: false) }
    var error by remember { mutableStateOf<String?>(null) }
    var duplicate by remember { mutableStateOf<KeywordEntity?>(null) }
    var newCategory by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var savedCount by remember { mutableStateOf(0) }

    LaunchedEffect(phrase) {
        duplicate = if (phrase.isBlank()) null else c.vocabulary.findDuplicate(phrase, existing?.id)
    }

    fun save(addAnother: Boolean) = scope.launch {
        try {
            c.vocabulary.save(existing?.id, phrase, KeywordImport.splitAlternatives(alternatives.replace('\n', ';')),
                category, pronunciation, notes, priority)
            if (addAnother) {
                savedCount++
                phrase = ""; alternatives = ""; pronunciation = ""; notes = ""; error = null
            } else onDismiss()
        } catch (e: DuplicateKeywordException) {
            error = e.message
        } catch (e: IllegalArgumentException) {
            error = e.message
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (existing == null) "Add keyword" else "Edit keyword", style = MaterialTheme.typography.headlineSmall)
                if (savedCount > 0) Text("$savedCount added. Type the next one.", color = MaterialTheme.colorScheme.primary)
                OutlinedTextField(phrase, { phrase = it; error = null }, Modifier.fillMaxWidth(), label = { Text("Keyword or phrase *") },
                    placeholder = { Text("e.g. Thermo Fisher") }, singleLine = true, isError = duplicate != null,
                    supportingText = { duplicate?.let { Text("Already in your vocabulary as \"${it.phrase}\" (${it.category})") } })
                OutlinedTextField(alternatives, { alternatives = it }, Modifier.fillMaxWidth().heightIn(min = 110.dp),
                    label = { Text("Alternative spellings (optional)") },
                    placeholder = { Text("One per line, e.g.\nThermofisher\nThermo fisher") },
                    supportingText = { Text("Ways the transcriber might write it wrongly. These are corrected to the keyword.") })
                val ordinary = remember(phrase, alternatives) { ordinaryWarning(phrase, alternatives.lines()) }
                ordinary?.let { InfoBanner(it, warning = true) }
                Chooser("Category", categories.map { it.name } + "＋ New category…", category, { it }, {
                    if (it.startsWith("＋")) newCategory = true else category = it
                })
                OutlinedTextField(pronunciation, { pronunciation = it }, Modifier.fillMaxWidth(), label = { Text("Pronunciation hint (optional)") },
                    placeholder = { Text("e.g. sounds like \"SHE-mad-zoo\"") }, singleLine = true,
                    supportingText = { Text("A reminder for you; it is not used by the speech model.") })
                OutlinedTextField(notes, { notes = it }, Modifier.fillMaxWidth(), label = { Text("Notes (optional)") })
                LabeledSwitch("Important", "The recogniser can listen for ${com.offlinetranscriber.live.TinyBoost.MAX_PHRASES} keywords at a time. Important ones go first; the others still correct the text.", priority, { priority = it })
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    Spacer(Modifier.weight(1f))
                    if (existing == null) TextButton(enabled = phrase.isNotBlank() && duplicate == null, onClick = { save(true) }) { Text("Save & add another") }
                    Button(enabled = phrase.isNotBlank() && duplicate == null, onClick = { save(false) }) { Text("Save") }
                }
                if (existing != null) TextButton(onClick = { confirmDelete = true }) { Text("Delete this keyword", color = MaterialTheme.colorScheme.error) }
            }
        }
    }
    if (newCategory) {
        var name by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { newCategory = false }, title = { Text("New category") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Name") }) },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { scope.launch { category = c.vocabulary.addCategory(name); newCategory = false } }) { Text("Create") } },
            dismissButton = { TextButton(onClick = { newCategory = false }) { Text("Cancel") } })
    }
    if (confirmDelete && existing != null) ConfirmDialog("Delete \"${existing.phrase}\"?", "This cannot be undone.", "Delete",
        onConfirm = { scope.launch { c.vocabulary.delete(listOf(existing.id)); onDismiss() } }, onDismiss = { confirmDelete = false }, destructive = true)
}

@Composable
private fun CategoryManager(onDismiss: () -> Unit) {
    val c = LocalApp.current.appVm.container
    val scope = rememberCoroutineScope()
    val cats by c.vocabulary.categoryList.collectAsStateWithLifecycle(emptyList())
    var name by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Categories") },
        text = {
            LazyColumn {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(name, { name = it }, Modifier.weight(1f), singleLine = true, label = { Text("New category") })
                        IconButton(enabled = name.isNotBlank(), onClick = { scope.launch { c.vocabulary.addCategory(name); name = "" } }) { Icon(Icons.Filled.Add, "Add") }
                    }
                }
                items(cats, key = { it.name }) { cat ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(cat.name, Modifier.weight(1f).padding(vertical = 12.dp))
                        if (!cat.builtIn) IconButton(onClick = { scope.launch { c.vocabulary.deleteCategory(cat.name) } }) {
                            Icon(Icons.Filled.Delete, "Delete category (keywords move to Custom)")
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } })
}

/** Paste many keywords at once, or import a TXT/CSV file; shows a preview with duplicate detection before adding. */
@Composable
fun BulkAddScreen(pickFile: Boolean = false) {
    val app = LocalApp.current
    val c = app.appVm.container
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val categories by c.vocabulary.categoryList.collectAsStateWithLifecycle(emptyList())
    var text by rememberSaveable { mutableStateOf("") }
    var fileName by rememberSaveable { mutableStateOf<String?>(null) }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<ImportPreview?>(null) }
    var working by remember { mutableStateOf(false) }
    var backup by remember { mutableStateOf<Backup.Content?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val bytes = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                    require(!(bytes.size > 3 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte())) { "this is an Excel or Word file. Save it as CSV or TXT first." }
                    decodeText(bytes)
                }
            }.mapCatching { it to if (Backup.isBackup(it)) Backup.read(it) else null }.onSuccess { (it, whole) ->
                if (whole != null) { backup = whole; return@onSuccess }
                text = it; fileName = c.storage.displayName(uri)
                preview = c.vocabulary.preview(withContext(Dispatchers.Default) { KeywordImport.parseAuto(it, fileName) })
            }
                .onFailure { app.snackbar.showSnackbar("Could not read file: ${it.message}") }
        }
    }

    fun pick() = picker.launch(arrayOf("text/*", "application/json", "application/csv", "application/vnd.ms-excel", "application/octet-stream"))
    var picked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (pickFile && !picked) { picked = true; pick() } }

    fun check() = scope.launch {
        working = true
        val parsed = withContext(Dispatchers.Default) { KeywordImport.parseAuto(text, fileName) }
        preview = c.vocabulary.preview(parsed)
        working = false
    }

    Column(Modifier.fillMaxSize()) {
        AppTopBar("Add many keywords", showBack = true)
        val scroll = rememberScrollState()
        // bring the result and its Add button into view
        LaunchedEffect(preview, scroll.maxValue) { if (preview != null) scroll.animateScrollTo(scroll.maxValue) }
        Column(Modifier.verticalScroll(scroll).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Type or paste one keyword per line.", style = MaterialTheme.typography.bodyLarge)
            OutlinedTextField(text, { text = it; preview = null; if (it.isEmpty()) fileName = null }, Modifier.fillMaxWidth().heightIn(min = 220.dp),
                placeholder = { Text("Thermo Fisher\nMass Spectrometry\nChromatography\nHPLC\nGC-MS\nAgilent Technologies") },
                label = { Text(fileName?.let { "From file: $it" } ?: "Keywords") })
            BigButton("Import a word list or a VoxNote backup", Icons.Filled.FileOpen, { pick() }, secondary = true)
            Chooser("Category for new keywords", listOf<String?>(null) + categories.map { it.name }, category,
                { it ?: "Choose automatically (acronyms, companies, otherwise Custom)" }, { category = it })
            Text("Optional extras on a line: Keyword | alternative; alternative | Category. CSV columns: keyword, alternatives, category, pronunciation, notes, important. " +
                "Lines starting with # are ignored.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            val p = preview
            if (p == null) {
                BigButton(if (working) "Checking…" else "Check list", null, { check() }, enabled = text.isNotBlank() && !working)
            } else {
                SectionCard("Ready to add") {
                    Text("${p.toAdd} new keywords", fontWeight = FontWeight.SemiBold)
                    if (p.toMerge > 0) Text("${p.toMerge} existing keywords get new alternative spellings")
                    if (p.duplicates > 0) Text("${p.duplicates} duplicates will be skipped")
                    if (p.invalid > 0) Text("${p.invalid} empty or invalid lines will be skipped")
                    val risky = remember(p) { p.items.filter { it.action == ImportAction.ADD || it.action == ImportAction.MERGE_ALTERNATIVES }.mapNotNull { ordinaryWarning(it.keyword.phrase, it.keyword.alternatives) } }
                    if (risky.isNotEmpty()) InfoBanner(risky.take(3).joinToString("\n") + if (risky.size > 3) "\nAnd ${risky.size - 3} more like this." else "", warning = true)
                    p.items.filter { it.action != ImportAction.ADD }.take(8).forEach {
                        Text("• ${it.keyword.phrase}: ${it.reason}", style = MaterialTheme.typography.bodySmall)
                    }
                    p.items.filter { it.action == ImportAction.ADD }.take(12).let { list ->
                        if (list.isNotEmpty()) Text("New: " + list.joinToString(", ") { it.keyword.phrase } + if (p.toAdd > 12) ", …" else "",
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                BigButton(if (working) "Adding…" else "Add ${p.toAdd + p.toMerge} keywords", Icons.Filled.Add, {
                    scope.launch {
                        working = true
                        val r = c.vocabulary.commit(p, category)
                        working = false
                        app.snackbar.showSnackbar("Added ${r.added} keywords" + (if (r.merged > 0) ", updated ${r.merged}" else "") + (if (r.skipped > 0) ", skipped ${r.skipped}" else ""))
                        app.nav.popBackStack()
                    }
                }, enabled = !working && (p.toAdd + p.toMerge) > 0)
            }
        }
    }
    backup?.let { b ->
        ConfirmDialog("Restore this backup?", "It holds $b. Only what is missing here is added; nothing you have is changed or deleted.", "Restore", onConfirm = {
            app.appVm.viewModelScope.launch {
                runCatching { c.backup.restore(b) }.onSuccess { app.snackbar.showSnackbar("$it") }.onFailure { app.snackbar.showSnackbar("Could not restore: ${it.message}") }
            }
            app.nav.popBackStack()
        }, onDismiss = { backup = null })
    }
}

/** Saves the word list, or everything the app was taught, as a file or hands it to another app. Importing the file brings everything back. */
@Composable
private fun ExportVocabularyDialog(total: Int, onDismiss: () -> Unit) {
    val app = LocalApp.current
    val c = app.appVm.container
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var kind by remember { mutableStateOf("json") }
    var withVoices by remember { mutableStateOf(true) }
    val voices by c.voices.all.collectAsStateWithLifecycle(emptyList())
    val csv = kind == "csv"
    val mime = when (kind) { "json" -> "application/json"; "csv" -> "text/csv"; else -> "text/plain" }
    val name = (if (kind == "json") "VoxNote backup " else "VoxNote words ") + java.time.LocalDate.now() + "." + kind
    suspend fun bytes(): ByteArray {
        if (kind == "json") return c.backup.write(withVoices).toByteArray()
        val rows = c.vocabulary.exportRows()
        // the byte-order mark makes Excel read ş, ğ and é correctly; import skips it
        return (if (csv) "\uFEFF" + KeywordExport.toCsv(rows) else KeywordExport.toTxt(rows)).toByteArray()
    }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri: Uri? ->
        if (uri != null) scope.launch {
            runCatching { val b = bytes(); withContext(Dispatchers.IO) { ctx.contentResolver.openOutputStream(uri)!!.use { it.write(b) } } }
                .onSuccess { app.snackbar.showSnackbar(if (kind == "json") "Backup saved" else "Saved $total words") }.onFailure { app.snackbar.showSnackbar("Export failed: ${it.message}") }
            onDismiss()
        }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Export or back up") },
        text = {
            Column {
                listOf("json" to "Full backup: keywords, replacements and names", "csv" to "Table for Excel or Google Sheets (.csv)", "txt" to "Plain list (.txt)").forEach { (v, label) ->
                    Row(Modifier.fillMaxWidth().clickable { kind = v }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.RadioButton(kind == v, { kind = v }); Text(label)
                    }
                }
                if (kind == "json" && voices.isNotEmpty()) LabeledSwitch("Include the ${voices.size} people of the voice register", "Voiceprints, not sound. Leave it out when you give the file to somebody else.", withVoices, { withVoices = it })
                Text(if (kind == "json") "To restore it, use Import on this screen." else "Replacements and people are not included.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            Button(onClick = {
                scope.launch {
                    runCatching {
                        val f = java.io.File(c.storage.exportDir, name)
                        val b = bytes()
                        withContext(Dispatchers.IO) { f.writeBytes(b) }
                        ctx.startActivity(android.content.Intent.createChooser(ShareFiles.intent(ctx, listOf(f), mime), null))
                    }.onFailure { app.snackbar.showSnackbar("Sharing failed: ${it.message}") }
                    onDismiss()
                }
            }) { Text("Share…") }
        },
        dismissButton = { TextButton(onClick = { saver.launch(name) }) { Text("Save to phone") } })
}

/** UTF-8 or UTF-16 with a byte-order mark; otherwise the Windows encoding that Excel's plain "CSV" uses. */
internal fun decodeText(bytes: ByteArray, turkish: Boolean = java.util.Locale.getDefault().language == "tr"): String = when {
    bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
    bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
    else -> try {
        Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
    } catch (_: java.nio.charset.CharacterCodingException) {
        String(bytes, charset(if (turkish) "windows-1254" else "windows-1252"))
    }
}

/** Exact "find -> replace" rules applied after every transcription and dictation. */
@Composable
private fun ReplacementsPanel() {
    val c = LocalApp.current.appVm.container
    val scope = rememberCoroutineScope()
    val rules by c.vocabulary.replacements.collectAsStateWithLifecycle(emptyList())
    var editing by remember { mutableStateOf<com.offlinetranscriber.data.WordReplacementEntity?>(null) }
    var adding by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                InfoBanner("Replacements change exact words or phrases automatically, e.g. \"acme corp\" → \"ACME Corp.\" " +
                    "or \"new paragraph\" → a line break. Use keywords (other tab) for fuzzy spelling help.")
                Button(onClick = { adding = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
                    Icon(Icons.Filled.Add, null, Modifier.padding(end = 10.dp)); Text("ADD REPLACEMENT", fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        items(rules, key = { it.id }) { r ->
            Row(Modifier.fillMaxWidth().clickable { editing = r }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("\"${r.find}\"  →  \"${r.replace.replace("\n", "⏎")}\"", fontWeight = FontWeight.Medium)
                    Text(listOfNotNull(if (r.wholeWord) "whole words" else "anywhere", if (r.matchCase) "match case" else null).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                androidx.compose.material3.Switch(r.enabled, { v -> scope.launch { c.vocabulary.setReplacementEnabled(r, v) } })
            }
            HorizontalDivider()
        }
        if (rules.isEmpty()) item { Text("No replacements yet.", Modifier.padding(8.dp)) }
    }
    if (adding || editing != null) ReplacementEditor(editing) { adding = false; editing = null }
}

@Composable
private fun ReplacementEditor(existing: com.offlinetranscriber.data.WordReplacementEntity?, onDismiss: () -> Unit) {
    val c = LocalApp.current.appVm.container
    val scope = rememberCoroutineScope()
    var find by remember { mutableStateOf(existing?.find ?: "") }
    var replace by remember { mutableStateOf(existing?.replace ?: "") }
    var whole by remember { mutableStateOf(existing?.wholeWord ?: true) }
    var matchCase by remember { mutableStateOf(existing?.matchCase ?: false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (existing == null) "Add replacement" else "Edit replacement") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(find, { find = it }, label = { Text("When the text says") }, singleLine = true)
                OutlinedTextField(replace, { replace = it }, label = { Text("Write instead") }, singleLine = true,
                    supportingText = { Text("Type \\n for a line break. Leave empty to delete the words.") })
                Row { TextButton(onClick = { replace = "\\n" }) { Text("Line break") }; TextButton(onClick = { replace = "\\n\\n" }) { Text("New paragraph") } }
                LabeledSwitch("Whole words only", null, whole, { whole = it })
                LabeledSwitch("Match capitals", null, matchCase, { matchCase = it })
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = find.isNotBlank(), onClick = {
                scope.launch {
                    runCatching { c.vocabulary.saveReplacement(existing?.id, find, replace, whole, matchCase) }
                        .onSuccess { onDismiss() }.onFailure { error = it.message }
                }
            }) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (existing != null) TextButton(onClick = { scope.launch { c.vocabulary.deleteReplacement(existing.id); onDismiss() } }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        })
}
