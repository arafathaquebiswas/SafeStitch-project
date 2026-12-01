package com.safestitch.navigator

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
fun Choice(label: String, value: String, options: List<String>, onPick: (Int) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Column(modifier) {
        if (label.isNotEmpty()) Text(label, style = MaterialTheme.typography.labelMedium)
        Box {
            OutlinedButton(onClick = { open = true }, enabled = options.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
                Text(value + " ▾", maxLines = 2)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 320.dp)) {
                options.forEachIndexed { i, option ->
                    DropdownMenuItem(text = { Text(option) }, onClick = { open = false; onPick(i) })
                }
            }
        }
    }
}

@Composable
fun ImportDialog(pdf: Boolean, initialName: String, initialBuilding: String, busy: Boolean, onDismiss: () -> Unit,
                 onImport: (name: String, building: String, page: Int) -> Unit) {
    var name by rememberSaveable { mutableStateOf(initialName) }
    var building by rememberSaveable { mutableStateOf(initialBuilding) }
    var page by rememberSaveable { mutableStateOf("1") }
    AlertDialog(onDismissRequest = { if (!busy) onDismiss() }, title = { Text("Import a floor plan") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Choose a flat, overhead drawing. This copy stays on your device.")
                OutlinedTextField(building, { building = it.take(80) }, label = { Text("Building (optional)") }, singleLine = true)
                OutlinedTextField(name, { name = it.take(80) }, label = { Text("Floor name") }, singleLine = true)
                if (pdf) OutlinedTextField(page, { page = it.filter(Char::isDigit).take(5) }, label = { Text("PDF page number") }, singleLine = true)
            }
        }, confirmButton = {
            Button(enabled = !busy && name.isNotBlank() && (!pdf || (page.toIntOrNull() ?: 0) > 0),
                onClick = { onImport(name, building, page.toIntOrNull() ?: 1) }) { Text("Import") }
        }, dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") } })
}

@Composable
fun PlaceDialog(place: Place, existing: Boolean, onDismiss: () -> Unit, onSave: (Place) -> Unit, onDelete: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(place.name) }
    var kind by rememberSaveable { mutableStateOf(place.kind) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (deleting) "Remove this place?" else if (existing) "Edit place" else "Add place") },
        text = {
            if (deleting) Text("Its connected paths will also be removed.")
            else Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(60) }, label = { Text("Place name") }, singleLine = true,
                    modifier = Modifier.testTag("place-name"))
                Choice("Map symbol", kind.label, PlaceKind.entries.map { it.label }, { kind = PlaceKind.entries[it] })
                if (kind != PlaceKind.Landmark) Text("Use the designation on the current campus safety plan. This symbol is for reference only.")
                if (existing) TextButton(onClick = { deleting = true }) { Text("Remove place") }
            }
        }, confirmButton = {
            Button(onClick = { if (deleting) onDelete() else onSave(place.copy(name = name.trim(), kind = kind)) }, enabled = deleting || name.isNotBlank()) {
                Text(if (deleting) "Remove" else "Save place")
            }
        }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
fun AlignmentDialog(floor: FloorPlan, fix: PhoneFix?, onDismiss: () -> Unit, onSave: (Alignment) -> Unit) {
    val places = floor.landmarks
    var first by rememberSaveable { mutableIntStateOf(0) }
    var second by rememberSaveable { mutableIntStateOf(1) }
    var geo by rememberSaveable { mutableStateOf(true) }
    var geoA by rememberSaveable { mutableStateOf("") }
    var geoB by rememberSaveable { mutableStateOf("") }
    var distance by rememberSaveable { mutableStateOf("") }
    var heading by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf("") }
    fun coordinates(text: String): Coordinates {
        val parts = text.split(",").map { it.trim().toDoubleOrNull() }
        require(parts.size == 2 && parts.all { it != null }) { "Enter each location as latitude, longitude." }
        return Coordinates(parts[0]!!, parts[1]!!)
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Align the drawing") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Choose two widely spaced landmarks with known positions on this floor.")
            Choice("Method", if (geo) "Geographic coordinates" else "Distance and compass",
                listOf("Geographic coordinates", "Distance and compass"), { geo = it == 0; error = "" })
            Choice("First landmark", places[first].name, places.map { it.name }, { first = it })
            val current = fix?.coordinates?.let { it.latitude.toString() + ", " + it.longitude }
            if (geo) {
                OutlinedTextField(geoA, { geoA = it.take(80) }, label = { Text("First latitude, longitude") }, singleLine = true)
                if (current != null) TextButton(onClick = { geoA = current }) { Text("Use phone fix for first landmark") }
            }
            Choice("Second landmark", places[second].name, places.map { it.name }, { second = it })
            if (geo) {
                OutlinedTextField(geoB, { geoB = it.take(80) }, label = { Text("Second latitude, longitude") }, singleLine = true)
                if (current != null) TextButton(onClick = { geoB = current }) { Text("Use phone fix for second landmark") }
            } else {
                Text("Measure from the first landmark toward the second. This aligns indoor walking estimates.")
                OutlinedTextField(distance, { distance = it.take(16) }, label = { Text("Straight-line distance in metres") }, singleLine = true)
                OutlinedTextField(heading, { heading = it.take(16) }, label = { Text("Compass bearing in degrees (magnetic)") }, singleLine = true)
            }
            if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
        }
    }, confirmButton = {
        Button(onClick = {
            try {
                val a = places[first].point
                val b = places[second].point
                val calibration = if (geo) Alignment.geographic(a, b, coordinates(geoA), coordinates(geoB)) else {
                    Alignment.measured(a, b, distance.toDoubleOrNull() ?: Double.NaN, heading.toDoubleOrNull() ?: Double.NaN)
                }
                onSave(calibration)
            } catch (e: IllegalArgumentException) { error = e.message.orEmpty() }
        }, enabled = first != second) { Text("Save alignment") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
