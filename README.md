# FitsMate

<p align="center"><img src="docs/images/star-archive-and-fits-management.jpg" alt="FitsMate: Star Archive and FITS management. Organise imaging data by object, scope and date, analyse and manage FITS subs, and import, organise, review and stack on Android and Windows." width="900"></p>

FitsMate gets your subs off a DWARF mini or ZWO Seestar S50 smart telescope before its small disk
fills up. It copies them to your phone, a PC, or a USB-C NVMe drive over WiFi or a USB cable. It
keeps every night in a tidy **Star Archive**, helps you find the bad subs, and stacks the rest. The
same app runs on Android and Windows.

## Star Archive: every object, every scope, every night

<p align="center"><img src="docs/images/library.png" alt="The Library screen: each object with a picture, its telescopes and nights, sub counts and minutes, tick boxes and Stack selected" width="900"></p>

The **Library** (Windows) turns years of hand-made folders into one place to manage your data. Every
object is listed with a picture, then the telescopes that shot it, then each night, with sub counts
and minutes of integration at every level. Tick any mix of objects, telescopes and nights and press
**Stack selected**.

- **Build clean archive…** reads your old folders (for example `D:\Astronomy\Star Data`) without
  changing anything in them, and files every raw sub into a new `Star Archive` as
  `Object\Scope\Date\lights`, with darks and flats beside them. Mislabelled targets are fixed,
  stacks, failed subs and duplicate copies are skipped, and on the same drive it uses hard links,
  so it takes no extra space. A preview shows the **From** and **To** paths before anything is made.
- **Ingest new subs…** connects to an S50 or DWARF over WiFi or USB and files the new nights
  straight into the archive, next to the nights you already have.
- Each object card shows its newest stack and warns when **newer subs aren't in that stack yet**.
- **Open in AstroWizard** hands a finished stack to AstroWizard for processing. FitsMate finds
  `AstroWizard.exe` by itself, or you can pick it with **Browse…**.

See the [Star Archive guide](docs/star-archive.md) for a walk-through.

## Stack any night from any scope

<p align="center"><img src="docs/images/any-night-any-scope-one-stack.jpg" alt="FitsMate: any night, any scope, one stack. Several nights from a Seestar S50 and subs from DWARF telescopes align, calibrate and stack into one deeper image." width="900"></p>

Point FitsMate at a target and it stacks **every night from every telescope into one image**. A
Seestar S50 night, a DWARF mini night and another S50 night a week later all go into the same
stack. FitsMate checks each set for bad subs on its own, aligns them on the stars (whatever the
pixel scale, rotation or sensor flip), and matches their brightness and colour, so you can keep
adding data to a target for as long as you like.

<p align="center"><img src="docs/images/stack-two-scopes.png" alt="The Stack screen with an S50 night and a DWARF mini night of M45 stacked together" width="820"><br>
<em>An S50 night and a DWARF mini night of M45 stacked together. Each set's bad subs are listed above the stack.</em></p>

## What's new

See [what's new](docs/whats-new.md), covering everything up to Build 79: the Star Archive, the
Library, batch stacking, combining stacks and everything since the first release.

## Download

The [latest release](../../releases/latest) is rebuilt on every change.

- **Android:** open that page on your phone, tap `fitsmate-debug.apk`, and open the download (allow
  installs from your browser when Android asks). After that, use **Check for update** in the app.
- **Windows:** install `FitsMate-windows.msi`, or unzip `FitsMate-windows.zip` and run
  `FitsMate.exe` (no install needed). When a newer build is out, the app offers **Update now**.

## Features

### Get files off the telescope

- **DWARF mini** over FTP and **Seestar S50** over its SMB share, detected automatically.
  **Find my telescope** also searches your home WiFi and the phone's hotspot.
- Captures are listed as sessions (target, date, exposure, gain, temperature, size) with
  thumbnails and filters.
- **Copy** or **Move** sessions to the phone, a PC folder, or a USB-C NVMe drive. Files already
  copied are skipped. Move deletes from the scope only after each copy is checked, and never deletes
  the dark library.
- Over a **USB cable**, open the telescope as a folder on the phone or PC.
- On Windows, **Ingest new subs…** from the Library files new nights straight into your
  [Star Archive](#library-and-star-archive-windows).
- Matching master darks (same exposure, gain and camera, closest temperature) are copied with each
  session.
- Optional **Google Drive** upload, straight from the scope or later from phone or USB copies once
  you are online. This needs a one-time setup: see
  [docs/google-drive-setup.md](docs/google-drive-setup.md).

### Suggested folder layout

<img src="docs/images/start.png" alt="Windows start screen with the suggested folder layout" width="640">

Copies go into `Target\Scope\Date\lights` by default, for example `M31\S50\2026-12-02\lights` and
`M31\DwarfMini\2026-12-03\lights`. Every night and scope of a target then groups together and can be
stacked as one.

- Dates can be year first (`2026-12-02`, `20261202`) or day first (`02-12-2026`, `02.12.2026`).
- The `lights` folder is optional: subs can sit straight in the date folder.
- `darks` and `flats` go in their own folders beside `lights`.
- A night is the evening it started, so subs taken after midnight keep that evening's date.
- Folders you named yourself (such as `M31\night1`) also work.

### Library and Star Archive (Windows)

The full walk-through, with pictures, is in [docs/star-archive.md](docs/star-archive.md).

- **Open Library…** on the first screen picks your archive folder. Next time, **Open Library:
  <folder>** goes straight back to it. With a folder already open, **Library** is at the top right.
- The Library lists **object → telescope → night**. Each night shows its sub count, sub length,
  filter and minutes, and each object and telescope adds them up.
- Tick any mix of objects, telescopes and single nights, then press **Stack selected**. Each ticked
  object gets one stack.
- **Object cards** show a thumbnail (the newest stack, or a sub when there is none yet), the
  telescopes and nights, and the newest stack. A warning shows when subs from a newer night aren't
  in that stack yet.
- Stacks from any app (`Stacked_*`, `DSO_Stacked_*`, `stacked-16_*`, `*wizardstack*`,
  `FitsMate_*`, AstroWizard `_AW` steps), DWARF `failed_` subs, and copies of the same sub in
  another folder are left out. Darks kept in a `Darks` folder beside the lights are used.
- **Build clean archive…** makes a new, tidy archive from the one you have:
  - **From** is the folder you opened (for example `D:\Astronomy\Star Data`). It is only read:
    nothing in it is moved, renamed or deleted.
  - **To** is suggested as `Star Archive` next to it, for example `D:\Astronomy\Star Archive`.
  - A preview shows how many files, objects and nights go in, what is left out, which targets are
    renamed, and an example **From → To** path for each object.
  - Every raw sub goes into `Object\Scope\Date\lights`, with `darks`, `flats` and `bias` beside
    it. On the same drive files are hard-linked, so the archive needs no extra space.
  - Mislabelled targets are fixed through `target-names.txt` in your `.fitsmate` folder, which
    starts with `NGC 7032 = NGC 7023`. Each object gets one spelling (`M45` and `M 45` become one).
  - The plan is saved as `fitsmate-archive-plan.csv` in the new folder.
- **Ingest new subs…** goes to the telescope screen. Connect the S50 or DWARF over WiFi, or open its
  USB folder, tick the nights and press **Add to archive**. Subs and matching darks are filed
  straight into `Object\Scope\Date\lights`, joining the object folders already there. Stacks and
  failed subs on the scope are skipped.
- **Output:** **Stacks go to** each object's own folder, or a folder of your choice. **Also copy
  each stack's FITS to a folder** is optional, for any program that watches a folder.
- **Open in AstroWizard** starts AstroWizard with the stack, the same as dropping the file on
  `AstroWizard.exe`. FitsMate finds the program by itself in a folder with "wizard" in its name,
  for example `D:\Astronomy\Astro Wizard\AstroWizard.exe`. If it can't, press **Browse…** next to
  AstroWizard program and pick the .exe. With **Open each new stack in AstroWizard** ticked, a
  stack made from the Library opens there as soon as it's saved.

### View FITS files

<img src="docs/images/fits-viewer.png" alt="A single FITS sub, auto-stretched, with Analyse all subs in this folder" width="640">

- Auto-stretched preview with zoom, the full FITS header, and Prev / Next.
- Open single files: the file picker or **Open with** / Share on Android, **Open FITS files…** or
  double-click on Windows (the MSI registers `.fits`, `.fit` and `.fts`).
- Night mode with an all-red theme on Android.

### Find bad subs

<img src="docs/images/find-bad-subs.png" alt="The reviewer with the sortable table of FWHM, roundness, stars, sky and noise for every sub" width="640">

- **Analyse all** measures every sub's FWHM, roundness, background and star count, on every CPU
  core.
- Subs are flagged when they stand out from the night's median (median/MAD outlier scores), with the
  reason shown.
- **Gentle / Medium / Ruthless** set how strict the flagging is, and switching re-flags at once.
- A sortable table with tooltips on every column, and **CSV export**.
- Flagged subs are **left out of the stack**, and files are never touched. **Put all back** undoes
  it.
- To really remove subs, use the ⋮ menu: on a PC they go to the Recycle Bin.
- Results are saved in `fitsmate-analysis.txt` beside the subs, so a folder is only measured once.
  New or changed subs are measured again, and the file is safe to delete.

### Stack

- Rejection with **Winsorized sigma clipping** or **Generalized ESD**, and **Auto** test-stacks both
  and picks the better one.
- Dark subtraction, debayering, and star alignment that handles field rotation.
- **Mosaics, multiple nights and multiple telescopes** in one stack (see
  [above](#stack-any-night-from-any-scope)).
- **Batch stacking** (Windows) stacks every target in a folder in turn, with no questions: subs
  are checked, darks are used, and the stack is auto-cropped and saved as FITS, JPG and log. Nights,
  scopes and sub lengths of a target go into one stack, while broadband (IRCUT, Astro) and
  dual-band (LP, duo-band) subs are stacked apart. A queue shows each target's progress, with
  Cancel, Open folder and Open in AstroWizard.
- **Combine stacked images…** (Windows, on the first screen) merges finished stacks, whether from
  FitsMate, the telescope or another app. They are aligned on the stars, matched in brightness and
  colour, and averaged with deeper stacks counting for more.
- **Start over** goes back to the first screen to open another folder.
- The Stack screen checks every set going in for bad subs automatically and lists what was left out.
- **Auto crop** trims ragged mosaic edges. You can also drag your own crop box, or choose **No crop**.
- A **Save** dialog writes a 32-bit FITS and a JPG.
- A **progress window** shows the stage, time and a full log, which is saved next to the FITS.

## Build locally

Needs JDK 17+, and the Android SDK (API 35) for the Android app.

```
./gradlew :app:assembleDebug                 # Android APK in app/build/outputs/apk/debug/
FITSMATE_DESKTOP_ONLY=1 ./gradlew :desktop:run   # Windows / desktop app, no Android SDK needed
FITSMATE_CORE_ONLY=1 ./gradlew :core:test    # core logic only, no Android SDK needed
```

## Layout

- `core/`: plain Kotlin shared by both apps. Telescope clients (FTP, SMB), folder parsing, FITS
  decoding, sub analysis and stacking.
- `app/`: the Android app (Jetpack Compose).
- `desktop/`: the Windows app (Compose for Desktop), packaged as an MSI and a portable zip.
