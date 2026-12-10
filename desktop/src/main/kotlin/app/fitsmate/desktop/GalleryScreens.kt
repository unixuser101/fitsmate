package app.fitsmate.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FilterTiltShift
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fitsmate.core.ScopeIdentity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The Gallery section's icon: a picture frame on its hanging wire, with hills and a star in it. */
val PictureFrameIcon: ImageVector by lazy {
    ImageVector.Builder("PictureFrame", 24.dp, 24.dp, 24f, 24f).apply {
        // The frame: an outer edge with the picture's window cut out.
        path(fill = SolidColor(Color.Black), pathFillType = PathFillType.EvenOdd) {
            moveTo(2f, 4f); lineTo(22f, 4f); lineTo(22f, 22f); lineTo(2f, 22f); close()
            moveTo(5f, 7f); lineTo(19f, 7f); lineTo(19f, 19f); lineTo(5f, 19f); close()
        }
        path(fill = SolidColor(Color.Black), pathFillType = PathFillType.NonZero) {
            // The wire and its nail.
            moveTo(12f, 0.6f); lineTo(16.4f, 4f); lineTo(14.6f, 4f); lineTo(12f, 2f); lineTo(9.4f, 4f); lineTo(7.6f, 4f); close()
            // Hills, and a star above them.
            moveTo(6f, 18f); lineTo(9.8f, 12.2f); lineTo(12.6f, 15.6f); lineTo(14.6f, 13.4f); lineTo(18f, 18f); close()
            moveTo(15.2f, 8.2f); lineTo(15.75f, 9.65f); lineTo(17.2f, 10.2f); lineTo(15.75f, 10.75f); lineTo(15.2f, 12.2f)
            lineTo(14.65f, 10.75f); lineTo(13.2f, 10.2f); lineTo(14.65f, 9.65f); close()
        }
    }.build()
}

/** The Profile section's icon. */
val ProfileIcon: ImageVector get() = Icons.Filled.Person

@Composable
private fun KitIcon(item: KitItem, size: androidx.compose.ui.unit.Dp = 28.dp) {
    when (item.kind) {
        KitKind.SMART_SCOPE -> ScopeIcon(item.scopeKind, size)
        KitKind.TELESCOPE -> ScopeIcon(ScopeIdentity.Kind.OTHER, size)
        else -> Icon(when (item.kind) {
            KitKind.CAMERA -> Icons.Filled.PhotoCamera
            KitKind.MOUNT -> MountIcon
            KitKind.FILTER -> Icons.Filled.FilterTiltShift
            KitKind.GUIDING -> Icons.Filled.GpsFixed
            KitKind.SOFTWARE -> Icons.Filled.Computer
            else -> Icons.Filled.Extension
        }, item.kind.label, Modifier.size(size), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A mount on its tripod, for the kit list. */
private val MountIcon: ImageVector by lazy {
    ImageVector.Builder("Mount", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(9f, 3f); lineTo(15f, 3f); lineTo(15f, 9f); lineTo(9f, 9f); close()
            moveTo(11f, 9f); lineTo(13f, 9f); lineTo(13f, 12f); lineTo(11f, 12f); close()
            moveTo(11f, 12f); lineTo(13f, 12f); lineTo(6.5f, 22f); lineTo(4.4f, 22f); close()
            moveTo(11f, 12f); lineTo(13f, 12f); lineTo(19.6f, 22f); lineTo(17.5f, 22f); close()
            moveTo(11.2f, 12f); lineTo(12.8f, 12f); lineTo(12.8f, 22f); lineTo(11.2f, 22f); close()
        }
    }.build()
}

@Composable
private fun ProfilePhoto(state: AppState, size: androidx.compose.ui.unit.Dp) {
    val img by produceState<ImageBitmap?>(null, state.profilePhotoStamp) {
        value = withContext(Dispatchers.IO) { runCatching { javax.imageio.ImageIO.read(state.profilePhotoFile)?.toComposeImageBitmap() }.getOrNull() }
    }
    Box(Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        val i = img
        if (i != null) Image(i, "Your photo", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Filled.Person, null, Modifier.size(size * 0.6f), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Profile: who you are, where you observe from and your kit, for the web gallery's About part. */
@Composable
fun ProfileScreen(state: AppState) {
    var p by remember { mutableStateOf(state.profile) }
    // Saved a moment after each change, so nothing is lost when you go to another page.
    LaunchedEffect(p) { delay(500); if (p != state.profile) state.saveProfile(p) }
    val scope = rememberCoroutineScope()
    var lookup by remember { mutableStateOf<String?>(null) }
    Page("Profile", state, back = false, actions = {
        TextButton(onClick = { state.goTo(Section.GALLERY) }) { Text("See it in the Gallery") }
    }) { mod ->
        Column(mod.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp).width(820.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("About you, for the web gallery: your name and photo at the top, then your story, where you observe from and the kit you use. Saved as you type.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ProfilePhoto(state, 140.dp)
                    TextButton(onClick = { pickFile("Your photo (JPG or PNG)", state.profilePhotoFile.parentFile)?.let { state.chooseProfilePhoto(it) } }) {
                        Text(if (state.profilePhotoStamp > 0) "Change photo…" else "Choose photo…")
                    }
                    if (state.profilePhotoStamp > 0) TextButton(onClick = { state.chooseProfilePhoto(null) }) { Text("Remove") }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(p.name, { p = p.copy(name = it) }, label = { Text("Your name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(p.headline, { p = p.copy(headline = it) }, label = { Text("One line about you") },
                        placeholder = { Text("Backyard astrophotographer under Bortle 5 skies") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(p.bio, { p = p.copy(bio = it) }, label = { Text("Your story") },
                        placeholder = { Text("How you got into astronomy, what you like to shoot… A blank line starts a new paragraph.") },
                        minLines = 5, modifier = Modifier.fillMaxWidth())
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(p.website, { p = p.copy(website = it) }, label = { Text("Website") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(p.astrobin, { p = p.copy(astrobin = it) }, label = { Text("AstroBin (name or link)") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(p.instagram, { p = p.copy(instagram = it) }, label = { Text("Instagram (name or link)") }, singleLine = true, modifier = Modifier.weight(1f))
            }

            HorizontalDivider()
            Text("Where you observe from", style = MaterialTheme.typography.titleMedium)
            var coords by remember { mutableStateOf(if (p.hasLocation) "%.5f, %.5f".format(java.util.Locale.ROOT, p.lat, p.lon) else "") }
            val parsed = remember(coords) { Profile.parseLatLon(coords) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                OutlinedTextField(p.place, { p = p.copy(place = it) }, label = { Text("Place") }, placeholder = { Text("Canterbury, England") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(coords, { v ->
                    coords = v
                    val ll = Profile.parseLatLon(v)
                    p = if (v.isBlank()) p.copy(lat = null, lon = null) else if (ll != null) p.copy(lat = ll.first, lon = ll.second) else p
                }, label = { Text("Latitude, longitude") }, placeholder = { Text("51.28, 1.08") }, singleLine = true, isError = coords.isNotBlank() && parsed == null,
                    supportingText = { Text(if (coords.isNotBlank() && parsed == null) "Type it as 51.28, 1.08 or paste a map link" else "Or paste a link from Google Maps or OpenStreetMap") },
                    modifier = Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = {
                    lookup = "Looking in your stacks…"
                    scope.launch {
                        val ll = state.siteFromStacks()
                        if (ll != null) { coords = "%.5f, %.5f".format(java.util.Locale.ROOT, ll.first, ll.second); p = p.copy(lat = ll.first, lon = ll.second); lookup = "Taken from your telescope's stacks." }
                        else lookup = if (state.libraryLoaded) "None of your stacks has the site in it. Type it, or paste a map link." else "Open your Library first: the site comes from your stacks."
                    }
                }) { Text("Use the place in my stacks") }
                if (p.hasLocation) TextButton(onClick = { state.browse("https://www.openstreetmap.org/?mlat=${p.lat}&mlon=${p.lon}#map=${p.mapDetail.zoom}/${p.lat}/${p.lon}") }) { Text("Check it on a map") }
                lookup?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(p.showMap, { p = p.copy(showMap = it) }, enabled = p.hasLocation)
                Text("Show a map in the gallery", Modifier.padding(end = 16.dp))
                for (d in MapDetail.entries) FilterChip(selected = p.mapDetail == d, onClick = { p = p.copy(mapDetail = d) }, enabled = p.showMap && p.hasLocation,
                    label = { Text(d.label, style = MaterialTheme.typography.bodySmall) }, modifier = Modifier.padding(end = 6.dp))
            }
            if (p.showMap && p.hasLocation) Text("The gallery shows " + (p.shownLatLon()?.let { (a, b) -> Profile.formatLatLon(a, b, p.mapDetail.decimals) } ?: "") +
                if (p.mapDetail == MapDetail.EXACT) ", your exact spot. Choose a wider circle if the gallery will be public." else ", rounded so your exact spot stays private.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Your kit", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                val known = state.libraryScopes().filter { s -> p.kit.none { it.name.trim().equals(s.label, true) } }
                if (known.isNotEmpty()) TextButton(onClick = {
                    p = p.copy(kit = p.kit + known.map { KitItem(if (it.kind == ScopeIdentity.Kind.OTHER) KitKind.TELESCOPE else KitKind.SMART_SCOPE, it.label) })
                }) { Text("Add my telescopes from the Library (${known.joinToString(", ") { it.label }})") }
            }
            Text("Telescopes, smart telescopes, cameras, mounts, filters… Each shows in the gallery with its little picture, grouped by kind.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            for ((i, item) in p.kit.withIndex()) {
                fun set(n: KitItem) { p = p.copy(kit = p.kit.toMutableList().also { it[i] = n }) }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) { KitIcon(item, 30.dp) }
                    var open by remember { mutableStateOf(false) }
                    Box {
                        OutlinedButton(onClick = { open = true }, modifier = Modifier.width(170.dp)) { Text(item.kind.label + " ▾", maxLines = 1) }
                        DropdownMenu(open, onDismissRequest = { open = false }) {
                            for (k in KitKind.entries) DropdownMenuItem(text = { Text(k.label) }, onClick = { open = false; set(item.copy(kind = k)) })
                        }
                    }
                    OutlinedTextField(item.name, { set(item.copy(name = it)) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(item.notes, { set(item.copy(notes = it)) }, label = { Text("Notes (optional)") },
                        placeholder = { Text(kitHint(item.kind)) }, singleLine = true, modifier = Modifier.weight(1f))
                    IconButton(onClick = { p = p.copy(kit = p.kit.toMutableList().also { it.removeAt(i) }) }) { Icon(Icons.Filled.Close, "Remove") }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (k in listOf(KitKind.SMART_SCOPE, KitKind.TELESCOPE, KitKind.CAMERA, KitKind.MOUNT, KitKind.FILTER))
                    OutlinedButton(onClick = { p = p.copy(kit = p.kit + KitItem(k, "")) }) { Text("+ ${k.label}") }
                var more by remember { mutableStateOf(false) }
                Box {
                    TextButton(onClick = { more = true }) { Text("+ Other ▾") }
                    DropdownMenu(more, onDismissRequest = { more = false }) {
                        for (k in listOf(KitKind.GUIDING, KitKind.ACCESSORY, KitKind.SOFTWARE)) DropdownMenuItem(text = { Text(k.label) }, onClick = { more = false; p = p.copy(kit = p.kit + KitItem(k, "")) })
                    }
                }
            }

            HorizontalDivider()
            Text("Signature and logo", style = MaterialTheme.typography.titleMedium)
            Text("The gallery uses the same signature and logo as Sign & info: " +
                listOfNotNull(
                    if (state.signatureImageFile.isFile) "your signature picture" else state.signature.takeIf { it.isNotBlank() }?.let { "your signature \"$it\"" },
                    "your logo".takeIf { state.logoImageFile.isFile },
                ).ifEmpty { listOf("none set yet") }.joinToString(" and ") + ".",
                style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { state.openPictureSettings() }) { Text("Signature picture & logo settings…") }
        }
    }
}

private fun kitHint(k: KitKind) = when (k) {
    KitKind.SMART_SCOPE -> "e.g. 30 mm, f/4.3"
    KitKind.TELESCOPE -> "e.g. 72 mm f/6 refractor"
    KitKind.CAMERA -> "e.g. cooled colour, IMX585"
    KitKind.MOUNT -> "e.g. harmonic drive"
    KitKind.FILTER -> "e.g. dual-band Ha/OIII"
    KitKind.GUIDING -> "e.g. 30 mm guide scope"
    KitKind.ACCESSORY -> "e.g. dew heater"
    KitKind.SOFTWARE -> "e.g. for stretching"
}

/** Gallery: chooses the pictures and what goes with them, and builds the web page. */
@Composable
fun GalleryScreen(state: AppState) {
    val built = remember(state.galleryIndex, state.galleryWorking, state.galleryFolder, state.libraryRoot) { state.galleryBuilt() }
    Page("Gallery", state, back = false, actions = {
        if (built != null) TextButton(onClick = { state.browse(built.toURI().toString()) }) { Text("Open the gallery") }
    }) { mod ->
        if (!state.libraryLoaded) {
            Column(mod.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("A web page of your Final pictures, with their info boxes, your telescopes, signature and profile.", style = MaterialTheme.typography.titleMedium)
                Text("Open your Library to choose the pictures.", style = MaterialTheme.typography.bodyMedium)
                Button(onClick = { state.goTo(Section.LIBRARY) }, enabled = !state.busy) { Text("Open the Library") }
            }
            return@Page
        }
        val all = remember(state.libraryTree, state.thumbnailPicks.toMap()) { state.galleryCandidates() }
        val o = state.galleryOptions
        Row(mod.fillMaxSize()) {
            Column(Modifier.width(400.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Makes a web page of your Final pictures: a click shows one large with its info box. It opens from the folder in any browser, and the whole folder can go on any web host.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val who = state.profile.name.trim()
                OutlinedTextField(o.title, { state.chooseGalleryOptions(o.copy(title = it)) }, label = { Text("Title") },
                    placeholder = { Text(if (who.isNotEmpty()) "$who · Astrophotography" else "Astrophotography") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(o.subtitle, { state.chooseGalleryOptions(o.copy(subtitle = it)) }, label = { Text("Line under the title") },
                    placeholder = { Text(state.profile.headline.ifBlank { "Deep sky from my back garden" }) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Tick(o.showInfo, "Info box beside each large picture") { state.chooseGalleryOptions(o.copy(showInfo = it)) }
                Tick(o.showScopes, "Telescope pictures and filters by telescope") { state.chooseGalleryOptions(o.copy(showScopes = it)) }
                Tick(o.showProfile, "About me and my kit, from the Profile") { state.chooseGalleryOptions(o.copy(showProfile = it)) }
                Tick(o.showMap, "Map of where I observe from", enabled = o.showProfile && state.profile.showMap && state.profile.hasLocation) { state.chooseGalleryOptions(o.copy(showMap = it)) }
                val sigWhat = if (state.cardFlag("sigImage", false) && state.signatureImageFile.isFile) "signature picture" else state.signature.takeIf { it.isNotBlank() }?.let { "signature \"$it\"" }
                Tick(o.sign, "Sign pictures that aren't signed yet" + (sigWhat?.let { " (your $it" + (if (state.logoImageFile.isFile) " and logo)" else ")") } ?: ""),
                    enabled = sigWhat != null || state.logoImageFile.isFile) { state.chooseGalleryOptions(o.copy(sign = it)) }
                if (o.sign) Text("Only the gallery's copies are signed; your Final pictures stay as they are.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                // The profile, in short, with a way to fill it in.
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth().clickable { state.goTo(Section.PROFILE) }) {
                    Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        ProfilePhoto(state, 52.dp)
                        Column(Modifier.weight(1f)) {
                            val pr = state.profile
                            if (pr.isEmpty) {
                                Text("Add your profile", fontWeight = FontWeight.SemiBold)
                                Text("Your name, photo, story and kit for the gallery's About part.", style = MaterialTheme.typography.bodySmall)
                            } else {
                                Text(pr.name.ifBlank { "Your profile" }, fontWeight = FontWeight.SemiBold)
                                Text(listOfNotNull(pr.place.takeIf { it.isNotBlank() }, pr.kit.count { it.name.isNotBlank() }.takeIf { it > 0 }?.let { "$it in the kit list" })
                                    .joinToString(" · ").ifEmpty { "Edit your profile" }, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Text("Edit ›", color = MaterialTheme.colorScheme.primary)
                    }
                }

                HorizontalDivider()
                Text("Folder", style = MaterialTheme.typography.titleSmall)
                Text(state.galleryOut?.path ?: "—", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { pickFolder("Folder for the web gallery", state.galleryOut?.parentFile)?.let(state::chooseGalleryFolder) }) { Text("Change…") }
                    state.galleryOut?.takeIf { it.isDirectory }?.let { f -> TextButton(onClick = { state.openFolder(f) }) { Text("Show folder") } }
                }
                val n = all.count { it.second.path !in state.galleryLeftOut }
                Button(onClick = { state.buildGallery() }, enabled = state.galleryWorking == null && n > 0, modifier = Modifier.fillMaxWidth()) {
                    Text(if (built != null) "Build the gallery again ($n pictures)" else "Build the gallery ($n pictures)")
                }
                state.galleryWorking?.let { w ->
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(w, style = MaterialTheme.typography.bodySmall)
                }
                if (built != null && state.galleryWorking == null)
                    Text("Last built ${java.text.SimpleDateFormat("d MMM yyyy, HH:mm").format(java.util.Date(built.lastModified()))}. Build again after new pictures or profile changes.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Column(Modifier.weight(1f).fillMaxHeight().padding(top = 16.dp, end = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${all.count { it.second.path !in state.galleryLeftOut }} of ${all.size} pictures in the gallery: one per object, the picture chosen for it in the Library. Click to leave one out.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    TextButton(onClick = { all.forEach { state.setInGallery(it.second, true) } }) { Text("All") }
                    TextButton(onClick = { all.forEach { state.setInGallery(it.second, false) } }) { Text("None") }
                }
                if (all.isEmpty()) Text("No Final pictures yet (JPG, PNG or TIFF). Put your finished pictures in each object's Final folder, e.g. M 31\\Final.", Modifier.padding(top = 12.dp))
                LazyVerticalGrid(GridCells.Adaptive(210.dp), Modifier.weight(1f).padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(all, key = { it.second.path }) { (t, f) ->
                        val on = f.path !in state.galleryLeftOut
                        val img by produceState<ImageBitmap?>(null, f.path, f.lastModified()) { value = state.fileThumbnail(f) }
                        Column(Modifier.clickable { state.setInGallery(f, !on) }.padding(4.dp)) {
                            Box(Modifier.fillMaxWidth().aspectRatio(1.4f).background(Color(0xFF0B1020), MaterialTheme.shapes.small)
                                .then(if (on) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, MaterialTheme.shapes.small) else Modifier)) {
                                img?.let { Image(it, f.name, Modifier.fillMaxSize().clip(MaterialTheme.shapes.small), contentScale = ContentScale.Crop, alpha = if (on) 1f else 0.3f) }
                                Checkbox(on, { state.setInGallery(f, it) }, Modifier.align(Alignment.TopStart))
                                Row(Modifier.align(Alignment.BottomEnd).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    for (s in t.scopes.filter { it.subs > 0 }.distinctBy { it.kind }) Box(Modifier.background(Color(0xCC000000), CircleShape).padding(3.dp)) { ScopeIcon(s.kind, 20.dp) }
                                }
                            }
                            Text(app.fitsmate.core.PictureInfo.title(t.name), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(f.name, if (t.seconds > 0) app.fitsmate.core.LibraryTree.minutes(t.seconds) else null).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Tick(on: Boolean, label: String, enabled: Boolean = true, set: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable(enabled = enabled) { set(!on) }) {
        Checkbox(on && enabled, set, enabled = enabled)
        Text(label, style = MaterialTheme.typography.bodyMedium, color = if (enabled) Color.Unspecified else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
