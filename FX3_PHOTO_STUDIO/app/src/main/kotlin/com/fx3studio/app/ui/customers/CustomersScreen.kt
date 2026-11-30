package com.fx3studio.app.ui.customers

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fx3studio.app.AppContainer
import com.fx3studio.app.R
import com.fx3studio.app.ui.Navigator
import com.fx3studio.app.ui.components.AdaptivePanes
import com.fx3studio.app.ui.components.ConfirmDialog
import com.fx3studio.app.ui.components.EmptyState
import com.fx3studio.app.ui.components.PhotoThumb
import com.fx3studio.app.ui.components.ScreenTitle
import com.fx3studio.app.ui.components.SectionCard
import com.fx3studio.app.ui.components.StatusPill
import com.fx3studio.app.ui.components.StatusTone
import com.fx3studio.domain.model.Customer
import com.fx3studio.domain.model.StudioSession
import com.fx3studio.domain.repository.PhotoQuery
import com.fx3studio.imaging.ExportOptions
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
fun CustomersScreen(c: AppContainer, nav: Navigator) {
    var search by remember { mutableStateOf("") }
    val list by remember(search) { c.customers.observeCustomers(search) }.collectAsStateWithLifecycle(emptyList())
    var edit by remember { mutableStateOf<Customer?>(null) }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().padding(24.dp)) {
        ScreenTitle(stringResource(R.string.nav_customers)) {
            Button(onClick = { edit = Customer(name = "", createdAt = System.currentTimeMillis()) }) { Text(stringResource(R.string.cust_new)) }
        }
        OutlinedTextField(search, { search = it }, label = { Text(stringResource(R.string.search)) }, singleLine = true, modifier = Modifier.width(400.dp))
        Spacer(Modifier.height(12.dp))
        if (list.isEmpty()) EmptyState("—")
        LazyColumn {
            items(list, key = { it.customer.id }) { cs ->
                Row(Modifier.fillMaxWidth().clickable { nav.customer(cs.customer.id) }.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(cs.customer.name, style = MaterialTheme.typography.titleMedium)
                        Text(listOf(cs.customer.phone, cs.customer.email).filter { it.isNotBlank() }.joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text("${cs.sessionCount} ${stringResource(R.string.cust_sessions)} · ${stringResource(R.string.cust_photos, cs.photoCount)}")
                }
                HorizontalDivider()
            }
        }
    }
    edit?.let { e -> CustomerDialog(e, onDismiss = { edit = null }) { saved -> scope.launch { val id = c.customers.upsertCustomer(saved); edit = null; nav.customer(id) } } }
}

@Composable
private fun CustomerDialog(initial: Customer, onDismiss: () -> Unit, onSave: (Customer) -> Unit) {
    var name by remember { mutableStateOf(initial.name) }
    var phone by remember { mutableStateOf(initial.phone) }
    var email by remember { mutableStateOf(initial.email) }
    var notes by remember { mutableStateOf(initial.notes) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(if (initial.id == 0L) R.string.cust_new else R.string.action_edit)) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.cust_name)) }, singleLine = true)
            OutlinedTextField(phone, { phone = it }, label = { Text(stringResource(R.string.cust_phone)) }, singleLine = true)
            OutlinedTextField(email, { email = it }, label = { Text(stringResource(R.string.cust_email)) }, singleLine = true)
            OutlinedTextField(notes, { notes = it }, label = { Text(stringResource(R.string.cust_notes)) }, minLines = 3)
        }
    }, confirmButton = { TextButton(onClick = { onSave(initial.copy(name = name, phone = phone, email = email, notes = notes)) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } })
}

@Composable
fun CustomerDetailScreen(c: AppContainer, nav: Navigator, id: Long) {
    val scope = rememberCoroutineScope()
    var customer by remember { mutableStateOf<Customer?>(null) }
    val sessions by remember(id) { c.customers.observeSessions(id) }.collectAsStateWithLifecycle(emptyList())
    var sessionFilter by remember { mutableStateOf<Long?>(null) }
    val photos by remember(id, sessionFilter) { c.photos.observe(PhotoQuery(customerId = id, sessionId = sessionFilter)) }.collectAsStateWithLifecycle(emptyList())
    val settings by c.settings.collectAsStateWithLifecycle()
    var editCustomer by remember { mutableStateOf(false) }
    var editSession by remember { mutableStateOf<StudioSession?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(id) { customer = c.customers.getCustomer(id) }
    val cust = customer ?: return

    AdaptivePanes(Modifier.fillMaxSize().padding(24.dp), 380.dp, paneStart = true, pane = { pm ->
        Column(pm.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ScreenTitle(cust.name)
            SectionCard {
                if (cust.phone.isNotBlank()) Text("☎ ${cust.phone}")
                if (cust.email.isNotBlank()) Text("✉ ${cust.email}")
                if (cust.notes.isNotBlank()) Text(cust.notes, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(8.dp))
                if (settings.activeCustomerId == cust.id) StatusPill(stringResource(R.string.cust_active), StatusTone.OK)
                else OutlinedButton(onClick = { scope.launch { c.settingsRepository.update { it.copy(activeCustomerId = cust.id, activeSessionId = sessions.firstOrNull()?.id) } } }) { Text(stringResource(R.string.cust_set_active)) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { editCustomer = true }) { Text(stringResource(R.string.action_edit)) }
                    OutlinedButton(onClick = {
                        scope.launch {
                            val s = c.settings.value; var n = 0
                            photos.forEach { p -> runCatching { c.exporter.exportRendered(p, c.effectiveParams(p), ExportOptions(s.exportJpegQuality, s.stripLocationOnExport), cust.name); n++ } }
                            message = "✓ $n → Pictures/FX3 Studio/${cust.name}"
                        }
                    }) { Text(stringResource(R.string.cust_export)) }
                }
                OutlinedButton(onClick = { nav.share(photos.map { it.id }) }, enabled = photos.isNotEmpty()) { Text(stringResource(R.string.nav_share)) }
                TextButton(onClick = { confirmDelete = true }) { Text(stringResource(R.string.cust_delete), color = MaterialTheme.colorScheme.error) }
                message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            }
            SectionCard(stringResource(R.string.cust_sessions)) {
                Button(onClick = { editSession = StudioSession(customerId = cust.id, title = "", date = System.currentTimeMillis()) }) { Text(stringResource(R.string.cust_new_session)) }
                Text(stringResource(R.string.gal_all), Modifier.fillMaxWidth().clickable { sessionFilter = null }.padding(vertical = 10.dp),
                    color = if (sessionFilter == null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                sessions.forEach { s ->
                    Row(Modifier.fillMaxWidth().clickable { sessionFilter = s.id }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(s.title.ifBlank { "—" }, color = if (sessionFilter == s.id) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleMedium)
                            Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(s.date)), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (s.notes.isNotBlank()) Text(s.notes, style = MaterialTheme.typography.bodyMedium)
                        }
                        TextButton(onClick = { editSession = s }) { Text(stringResource(R.string.action_edit)) }
                    }
                }
            }
        } }, main = { mm ->
        Column(mm) {
            Text(stringResource(R.string.cust_photos, photos.size), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 8.dp))
            if (photos.isEmpty()) EmptyState(stringResource(R.string.no_photos))
            LazyVerticalGrid(GridCells.Adaptive(160.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(photos, key = { it.id }) { p -> PhotoThumb(p, onClick = { nav.editor(p.id) }) }
            }
        } })

    if (editCustomer) CustomerDialog(cust, { editCustomer = false }) { u -> scope.launch { c.customers.upsertCustomer(u); customer = u; editCustomer = false } }
    editSession?.let { s ->
        var title by remember(s) { mutableStateOf(s.title) }
        var notes by remember(s) { mutableStateOf(s.notes) }
        AlertDialog(onDismissRequest = { editSession = null }, title = { Text(stringResource(R.string.cust_new_session)) }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text(stringResource(R.string.cust_session_title)) }, singleLine = true)
                OutlinedTextField(notes, { notes = it }, label = { Text(stringResource(R.string.cust_session_notes)) }, minLines = 3)
            }
        }, confirmButton = {
            TextButton(onClick = { scope.launch { val sid = c.customers.upsertSession(s.copy(title = title, notes = notes)); c.settingsRepository.update { it.copy(activeCustomerId = cust.id, activeSessionId = sid) }; editSession = null } }) { Text(stringResource(R.string.action_save)) }
        }, dismissButton = {
            Row {
                if (s.id != 0L) TextButton(onClick = { scope.launch { c.customers.deleteSession(s.id); editSession = null } }) { Text(stringResource(R.string.action_delete)) }
                TextButton(onClick = { editSession = null }) { Text(stringResource(R.string.action_cancel)) }
            }
        })
    }
    if (confirmDelete) ConfirmDialog(stringResource(R.string.confirm_delete_title), stringResource(R.string.confirm_delete_body), {
        scope.launch {
            c.customers.deleteCustomerSecurely(cust.id)
            if (c.settings.value.activeCustomerId == cust.id) c.settingsRepository.update { it.copy(activeCustomerId = null, activeSessionId = null) }
            nav.back()
        }
    }, { confirmDelete = false })
}
