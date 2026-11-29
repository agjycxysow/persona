package persona.feature.assistant.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import persona.core.contracts.api.MemoryEdit
import persona.core.designsystem.*
import persona.core.designsystem.icons.PhIcons
import persona.feature.assistant.R
import persona.feature.assistant.conversationTime
import kotlinx.coroutines.launch

@Composable
internal fun MemoryFilePart(
    state: AssistantSettingsUiState, name: String?, preview: String?, onBack: () -> Unit,
    onSave: suspend (String, MemoryEdit) -> Boolean, onDelete: suspend (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val entry = state.memory.entries?.firstOrNull { it.file.name == name }
    val revision = entry?.file?.card?.revision
    var editing by rememberSaveable { mutableStateOf(preview == "memory-edit") }
    var deleting by rememberSaveable { mutableStateOf(preview == "memory-delete") }
    JListPage(
        title = entry?.title ?: stringResource(R.string.assistant_settings_memory), onBack = onBack,
        actions = {
            if (revision != null) {
                JIconButton(PhIcons.PencilSimple, stringResource(R.string.assistant_settings_edit), { editing = true }, enabled = !state.busy)
            }
            if (entry != null) {
                JIconButton(PhIcons.Trash, stringResource(R.string.assistant_settings_delete), { deleting = true }, enabled = !state.busy, tint = PersonaTheme.palette.danger.text)
            }
        },
    ) {
        if (entry == null) {
            item("missing") { JEmptyState(stringResource(R.string.assistant_settings_memory_missing_title), stringResource(R.string.assistant_settings_memory_missing_text), icon = PhIcons.Brain) }
            return@JListPage
        }
        if (!editing) state.notice?.takeIf { it.error }?.let { notice ->
            item("error") { JNotice(notice.text.resolve(resources), status = Status.NeedsYou) }
        }
        item("meta") {
            Row(Modifier.padding(vertical = Tokens.Space.s), horizontalArrangement = Arrangement.spacedBy(Tokens.Space.s),
                verticalAlignment = Alignment.CenterVertically) {
                JTag(entry.typeLabel(resources))
                conversationTime(entry.updated, currentLocale)?.let {
                    Text(stringResource(R.string.assistant_settings_memory_updated, it), style = PersonaTheme.type.caption, color = PersonaTheme.palette.ink3)
                }
            }
        }
        entry.description?.let { description ->
            item("description") { Text(description, Modifier.padding(bottom = Tokens.Space.m), style = PersonaTheme.type.callout, color = PersonaTheme.palette.ink2) }
        }
        item("body") {
            JCard {
                SelectionContainer {
                    Text(entry.body.ifBlank { stringResource(R.string.assistant_settings_memory_blank) }, style = PersonaTheme.type.body, color = PersonaTheme.palette.ink)
                }
            }
        }
        if (revision == null) item("read-only") { Caption(stringResource(R.string.assistant_settings_memory_read_only)) }
    }
    if (editing && entry != null && revision != null) {
        MemoryEditor(entry, revision, state, onDismiss = { editing = false }) { edit ->
            if (onSave(entry.file.name, edit)) editing = false
        }
    }
    if (deleting && entry != null) JDialog(
        onDismiss = { deleting = false }, title = stringResource(R.string.assistant_settings_memory_delete_title),
        text = stringResource(R.string.assistant_settings_memory_delete_text, entry.title),
        destructive = true, confirmEnabled = !state.busy,
        confirm = stringResource(R.string.assistant_settings_delete) to { deleting = false; scope.launch { onDelete(entry.file.name) }; Unit },
        dismiss = stringResource(R.string.assistant_settings_cancel) to { deleting = false },
    )
}

@Composable
private fun MemoryEditor(
    entry: MemoryEntry, revision: String, state: AssistantSettingsUiState, onDismiss: () -> Unit,
    onSave: suspend (MemoryEdit) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val name = entry.file.name
    val originalCategory = rememberSaveable(name) { entry.type.orEmpty() }
    val originalTitle = rememberSaveable(name) { entry.title }
    val originalBody = rememberSaveable(name) { entry.body }
    val originalRevision = rememberSaveable(name) { revision }
    val editMetadata = entry.file.card?.editMetadata == true
    var title by rememberSaveable(name) { mutableStateOf(originalTitle) }
    var category by rememberSaveable(name) { mutableStateOf(originalCategory) }
    var body by rememberSaveable(name) { mutableStateOf(originalBody) }
    var choosing by rememberSaveable { mutableStateOf(false) }
    val edit = MemoryEdit(
        originalRevision,
        title = title.trim().takeIf { it != originalTitle },
        category = category.takeIf { it != originalCategory },
        body = body.takeIf { it != originalBody },
    )
    val changed = edit.title != null || edit.category != null || edit.body != null
    val categoryLabel = stringResource(R.string.assistant_settings_memory_category)
    JSheet(onDismiss = { if (!state.busy) onDismiss() }, title = stringResource(R.string.assistant_settings_memory_edit_title, originalTitle), dismissible = !state.busy) {
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), contentPadding = PaddingValues(bottom = Tokens.Space.l),
            verticalArrangement = Arrangement.spacedBy(Tokens.Space.m)) {
            state.notice?.takeIf { it.error }?.let { notice -> item { JNotice(notice.text.resolve(resources), status = Status.NeedsYou) } }
            item {
                JTextField(title, { title = it }, Modifier.fillMaxWidth(), label = stringResource(R.string.assistant_settings_memory_title),
                    singleLine = true, enabled = editMetadata && !state.busy)
            }
            item {
                JRow(categoryLabel, value = stringResource(memoryCategoryLabel(category)), onClick = { choosing = true }, enabled = editMetadata && !state.busy)
            }
            item {
                JTextField(body, { body = it }, Modifier.fillMaxWidth(), label = stringResource(R.string.assistant_settings_memory_content),
                    enabled = !state.busy, minLines = 8, maxLines = Int.MAX_VALUE)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Tokens.Space.s)) {
            JButton(stringResource(R.string.assistant_settings_cancel), onDismiss, Modifier.weight(1f), kind = JButtonKind.Secondary, enabled = !state.busy)
            JButton(stringResource(R.string.assistant_settings_save), { scope.launch { onSave(edit) } }, Modifier.weight(1f),
                enabled = !state.busy && title.isNotBlank() && changed, loading = state.busy)
        }
    }
    if (choosing) {
        val choices = if (originalCategory in memoryCategories) memoryCategories else listOf(originalCategory) + memoryCategories
        JActionSheet(choices.map { choice ->
            JAction(stringResource(memoryCategoryLabel(choice)), checked = choice == category, onClick = { category = choice; choosing = false })
        }, { choosing = false }, title = categoryLabel)
    }
}
