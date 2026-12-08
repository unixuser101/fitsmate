package app.fitsmate.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.fitsmate.core.ArchiveBackup
import java.io.File
import java.time.format.DateTimeFormatter

private val setTime: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm")

/** Star Archive backup: where to, now or every day, full or differential, and restoring. */
@Composable
fun BackupPanel(state: AppState, b: BackupManager = state.backup, modifier: Modifier = Modifier) {
    LaunchedEffect(state.libraryRoot) { b.suggestArchive(state.libraryRoot) }
    Surface(modifier, color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Star Archive backup", style = MaterialTheme.typography.titleMedium)
            Text(
                "Copies the archive to another drive, or to Google Drive. The first backup is a full copy. After that a differential " +
                    "backup copies only files that are new or changed since the full one, so restoring needs just the full backup and the newest differential.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Back up:", Modifier.width(80.dp))
                Text(b.archive.ifEmpty { "(choose the archive)" }, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { pickFolder("The archive to back up (for example D:\\Astronomy\\Star Archive)", b.archiveDir ?: state.libraryRoot)?.let(b::chooseArchive) }, enabled = !b.running) { Text("Change…") }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("To:", Modifier.width(80.dp))
                Text(b.destination.ifEmpty { "(choose a drive or folder)" }, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { pickFolder("Where to put the backup (an external drive, for example E:\\)", b.destinationDir)?.let(b::chooseDestination) }, enabled = !b.running) { Text("Choose…") }
            }
            if (b.googleDrives.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                for (g in b.googleDrives) FilterChip(selected = b.destination.equals(g.path, true), onClick = { b.chooseDestination(g) }, label = { Text("Google Drive (${g.path})") }, enabled = !b.running)
            }
            Text(
                if (b.googleDrives.isEmpty()) "For Google Drive, install Google Drive for desktop: it adds a My Drive folder that FitsMate offers here, and uploads what is copied into it."
                else "Google Drive for desktop uploads the backup in the background. Make sure your Google storage has room for the archive.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val dest = b.destinationDir
            if (dest != null && !dest.isDirectory) Text("${dest.path} isn't there right now. Plug the drive in before the backup runs.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val ready = b.archive.isNotBlank() && b.destination.isNotBlank()
                if (b.running) OutlinedButton(onClick = { b.stop() }) { Text("Stop") }
                else {
                    val next = if (ready) b.nextKind else ArchiveBackup.Kind.FULL
                    Button(onClick = { b.startNow(state.scope, ArchiveBackup.Kind.DIFFERENTIAL) }, enabled = ready) {
                        Text(if (next == ArchiveBackup.Kind.FULL && b.sets.none { it.kind == ArchiveBackup.Kind.FULL }) "Back up now (first full backup)" else "Back up changes now")
                    }
                    OutlinedButton(onClick = { b.startNow(state.scope, ArchiveBackup.Kind.FULL) }, enabled = ready) { Text("New full backup") }
                }
                TextButton(onClick = { state.openFolder(b.logFile) }, enabled = b.logFile.isFile) { Text("Backup log") }
            }
            b.progress?.let { p ->
                val frac = if (p.bytes > 0) p.bytesDone.toFloat() / p.bytes else if (p.files > 0) p.filesDone.toFloat() / p.files else 0f
                LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                val secs = (System.currentTimeMillis() - p.startedAt) / 1000.0
                val speed = if (secs > 1) p.bytesDone / secs else 0.0
                val left = if (speed > 0) (p.bytes - p.bytesDone) / speed else null
                Text(
                    "File ${p.filesDone + 1} of ${p.files}, ${formatBytes(p.bytesDone)} of ${formatBytes(p.bytes)}" +
                        (if (speed > 0) ", ${formatBytes(speed.toLong())}/s" else "") + (left?.let { ", about ${duration(it)} left" } ?: "") +
                        (if (p.file.isNotEmpty()) "\n${p.file}" else ""),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            b.status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (b.statusIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) }

            // Schedule
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Switch(checked = b.daily, onCheckedChange = { b.chooseDaily(it) })
                Text("Back up changes every day at")
                var t by remember(b.time) { mutableStateOf(b.time) }
                OutlinedTextField(t, { t = it; b.chooseTime(it) }, singleLine = true, isError = BackupManager.parseTime(t) == null, modifier = Modifier.width(100.dp))
            }
            if (TaskScheduler.available) Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = b.whenClosed, onCheckedChange = { b.chooseWhenClosed(it) }, enabled = b.daily)
                Text("Also when FitsMate is closed (adds a \"${TaskScheduler.NAME}\" task to Windows Task Scheduler; if the PC is off then, it runs when the PC is next on)", style = MaterialTheme.typography.bodySmall)
            } else Text("The daily backup runs while FitsMate is open.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                var full by remember(b.fullEveryDays) { mutableStateOf(if (b.fullEveryDays == 0) "" else b.fullEveryDays.toString()) }
                Text("Start a new full backup every")
                OutlinedTextField(full, { v -> full = v.filter(Char::isDigit).take(4); b.chooseFullEveryDays(full.toIntOrNull() ?: 0) }, singleLine = true, placeholder = { Text("never") }, modifier = Modifier.width(90.dp))
                Text("days (blank: only when you press New full backup)", style = MaterialTheme.typography.bodySmall)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                var fulls by remember(b.keepFulls) { mutableStateOf(b.keepFulls.toString()) }
                var diffs by remember(b.keepDifferentials) { mutableStateOf(b.keepDifferentials.toString()) }
                Text("Keep")
                OutlinedTextField(fulls, { v -> fulls = v.filter(Char::isDigit).take(2); fulls.toIntOrNull()?.let { b.chooseKeep(it, b.keepDifferentials) } }, singleLine = true, modifier = Modifier.width(70.dp))
                Text("full backups and")
                OutlinedTextField(diffs, { v -> diffs = v.filter(Char::isDigit).take(3); diffs.toIntOrNull()?.let { b.chooseKeep(b.keepFulls, it) } }, singleLine = true, modifier = Modifier.width(80.dp))
                Text("differentials; older ones are deleted.", style = MaterialTheme.typography.bodySmall)
            }

            // Backup sets, newest first
            if (b.sets.isNotEmpty()) {
                Text("Backups in ${b.setsDir?.path}", style = MaterialTheme.typography.titleSmall)
                for (s in b.sets.reversed().take(8)) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        (if (s.kind == ArchiveBackup.Kind.FULL) "Full" else "Differential") + ", " + s.finished.format(setTime) +
                            ": ${s.copied} files copied (${formatBytes(s.copiedBytes)}), archive ${s.files.size} files (${formatBytes(s.totalBytes)})",
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { state.openFolder(s.dir) }) { Text("Open") }
                    TextButton(onClick = {
                        pickFolder("An empty folder to restore ${s.name} into", File(System.getProperty("user.home")))?.let { b.restore(state.scope, s, it) }
                    }, enabled = !b.running) { Text("Restore…") }
                }
            }
        }
    }
}
