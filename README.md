# FitsMate

<p align="center"><img src="docs/images/any-night-any-scope-one-stack.jpg" alt="FitsMate: any night, any scope, one stack. Several nights from a Seestar S50 and subs from DWARF telescopes align, calibrate and stack into one deeper image." width="900"></p>

FitsMate gets your subs off a DWARF mini or ZWO Seestar S50 smart telescope before its small disk
fills up. It copies them to your phone, a PC, or a USB-C NVMe drive over WiFi or a USB cable. It
then helps you find the bad subs and stack the rest. The same app runs on Android and Windows.

## Stack any night from any scope

FitsMate's standout feature: point it at a target's folder and it stacks **every night from every
telescope into one image**. A Seestar S50 night, a DWARF mini night and another S50 night a week
later all go into the same stack. FitsMate checks each set for bad subs on its own, aligns them on
the stars (whatever the pixel scale, rotation or sensor flip), and matches their brightness and
colour, so you can keep adding data to a target for as long as you like.

<p align="center"><img src="docs/images/stack-two-scopes.png" alt="The Stack screen with an S50 night and a DWARF mini night of M45 stacked together" width="820"><br>
<em>An S50 night and a DWARF mini night of M45 stacked together. Each set's bad subs are listed above the stack.</em></p>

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

### Library and clean archive (Windows)

For an archive that grew by hand over many nights. On the first screen, press **Open Library…** and
choose the archive folder. Next time, **Open Library: <folder>** goes straight back to it. With a folder
already open, **Library** is at the top right.

- Every object is listed with the telescopes that shot it and the nights under each one. Each
  night shows its sub count, sub length, filter and integration time.
- Tick an object, a telescope or single nights, then press **Stack selected**. Each ticked object
  gets one stack.
- Stacks from any app (`Stacked_*`, `DSO_Stacked_*`, `stacked-16_*`, `*wizardstack*`,
  `FitsMate_*`, AstroWizard `_AW` steps), DWARF `failed_` subs, and copies of the same sub in
  another folder are all left out. Darks kept in a `Darks` folder beside the lights are used.
- **Build clean archive…** shows **From** (the open folder, only read) and **To** (suggested:
  `Star Archive` next to it, for example `D:\Astronomy\Star Archive`), then a preview with an
  example source → archive path per object. It puts every raw sub, dark, flat and bias into
  `Object\Scope\Date\lights` (with `darks`, `flats` and `bias` beside it) in a new folder. On the
  same drive it uses hard links, so it needs no extra space. The old archive is only read: nothing
  in it is moved, renamed or deleted.
  - Wrong target names are fixed through `target-names.txt` in your `.fitsmate` folder, which
    starts with `NGC 7032 = NGC 7023`.
  - The plan is saved as `fitsmate-archive-plan.csv` in the new folder.
- **Stacks go to** a folder of your choice instead of each object's folder. **Copy for
  AstroWizard** also puts each finished stack's FITS in a folder AstroWizard can pick up from.
- Each object shows a picture (its newest stack, or a sub when there is none yet), its telescopes
  and nights, and its newest stack. It warns when newer subs aren't in that stack yet.
- **Ingest new subs…** goes to the telescope screen. Connect the S50 or DWARF over WiFi, or open its
  USB folder, tick the nights and press **Add to archive**. The subs and matching darks are filed
  straight into the archive's `Object\Scope\Date\lights`, joining the existing object folders.
- **Open in AstroWizard** starts AstroWizard with the stack, which works the same as dropping the
  file on `AstroWizard.exe`. FitsMate finds the program by itself in a folder with "wizard" in its
  name, for example `D:\Astronomy\Astro Wizard\AstroWizard.exe`. If it can't, press **Browse…**
  next to AstroWizard program and pick the .exe. With **Open each new stack in AstroWizard**
  ticked, a stack made from the Library opens there as soon as it's saved.
- Batch stacking over a whole folder makes one stack per object, with broadband (IRCUT, Astro) and
  dual-band (LP, duo-band) subs stacked apart. Nights, scopes and sub lengths still combine.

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
