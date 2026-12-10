# FitsMate

**Your data. Your nights. One universe.**

**Any Night. Any Scope. One Stack.**

<p align="center"><img src="docs/images/star-archive-and-fits-management.jpg" alt="FitsMate: Star Archive and FITS management. Organise imaging data by object, scope and date, analyse and manage FITS subs, and import, organise, review and stack on Android and Windows." width="900"></p>

FitsMate is an astrophotography data management and image stacking application designed to bring your entire imaging journey together.

Whether you're capturing deep-sky objects with a Seestar S50 or DWARF smart telescope, FitsMate helps you manage, organise, analyse and combine your imaging data into a growing library of astronomical observations.

More than just a stacking application, FitsMate provides a complete workflow for managing your astrophotography data across multiple devices, observing sessions and telescopes.

## The Star Archive – Your personal universe

Build a permanent, organised library of everything you've photographed.

The Star Archive organises your imaging history into a simple hierarchy:

**Celestial Object → Telescope → Observing Night → Imaging Files**

- Organise years of existing astrophotography folders.
- Import new imaging sessions directly from supported telescopes.
- Keep lights, darks, flats and bias frames organised.
- Track exposure counts and total integration time.
- View existing stacks and identify newer data waiting to be processed.
- Build a clean archive without disturbing your original files.
- Group objects into sections (Messier, NGC, IC, Caldwell, Sharpless, Comets and your own) and
  rename them, with a name guessed from the FITS files or from the stars in the picture.
- Keep finished pictures in each object's Final folder, and use the best one as its picture.

Your astrophotography collection becomes one structured library.

<p align="center"><img src="docs/images/library.png" alt="The Library screen: each object with a picture, its telescopes and nights, sub counts and minutes, tick boxes and Stack selected" width="900"></p>

See the [Star Archive guide](docs/star-archive.md) for a step-by-step walk-through.

## FITS File Management – Take control of your data

FitsMate provides tools to browse, preview and manage your astronomical image files.

- Browse FITS files and view automatically stretched previews.
- Inspect complete FITS headers and imaging metadata.
- Navigate between images and observing sessions.
- Analyse individual subframes for image quality.
- Measure FWHM, roundness, background and star counts.
- Identify questionable exposures and exclude them from stacking.
- Copy, move and back up your imaging data.
- Preserve original files during analysis and stacking.

<p align="center"><img src="docs/images/fits-viewer.png" alt="A single FITS sub, auto-stretched, with Analyse all subs in this folder" width="640"> <img src="docs/images/find-bad-subs.png" alt="The reviewer with the sortable table of FWHM, roundness, stars, sky and noise for every sub" width="640"></p>

## Any Night. Any Scope. One Stack.

Your imaging journey doesn't have to end when the observing session finishes.

FitsMate allows you to combine compatible imaging data captured on different nights and with different telescopes.

- Combine multiple nights from the same telescope.
- Combine compatible data from different telescopes.
- Automatically align images despite differences in rotation, pixel scale and sensor orientation.
- Match brightness and colour between imaging sessions.
- Reject poor-quality exposures.
- Continue adding new observations to an existing celestial target.

Build deeper images over time, rather than treating every observing night as a separate project.

<p align="center"><img src="docs/images/any-night-any-scope-one-stack.jpg" alt="FitsMate: any night, any scope, one stack. Several nights from a Seestar S50 and subs from DWARF telescopes align, calibrate and stack into one deeper image." width="900"></p>

<p align="center"><img src="docs/images/stack-two-scopes.png" alt="The Stack screen with an S50 night and a DWARF mini night of M45 stacked together" width="820"><br>
<em>An S50 night and a DWARF mini night of M45 stacked together. Each set's bad subs are listed above the stack.</em></p>

## Advanced Image Stacking

FitsMate includes an integrated stacking engine with:

- Star alignment and field rotation handling.
- Dark subtraction (scaled to the lights), flat-field correction (flats and bias found beside each night), and full-resolution debayering or Bayer drizzle ×2.
- Hot and dead pixel repair in every sub, and lens distortion correction when aligning.
- Sigma clipping and outlier rejection.
- Gradient removal and a neutral sky, and colour calibrated on the real colours of the catalogue stars.
- Comet stacking (sharp stars and a sharp comet in one picture), and planetary (lucky imaging) stacking of SER and AVI videos.
- Automatic quality assessment.
- Multi-night and multi-telescope stacking.
- Mosaic support, with the panels straightened for the lens, and automatic cropping.
- Plate solving of every stack (offline, with a bundled Gaia and Tycho-2 star catalogue to magnitude 12.5): WCS in the FITS and the objects in the field named.
- FITS and JPEG output.
- Fast: subs are checked, calibrated and aligned on every CPU core and kept in memory between steps.
- A live view of the stack building up, and how long each stack took ("Stacked in 21 s").
- A details window with every sub's measurements and why any sub was left out.
- A performance log of every stack, to see where the time goes.

Windows users can also batch-process multiple targets and combine previously completed stacks.

## Finish in Seti Astro Suite Pro – From stack to finished picture

With [Seti Astro Suite Pro](https://www.setiastro.com) (SASpro) on the PC, one click turns a stack
into a finished picture. FitsMate runs SASpro and RC Astro's BlurXTerminator, NoiseXTerminator and
StarXTerminator for you, step by step, and saves the result in the object's Final folder.

- Ready-made workflows, from **Beginner OSC with RC Astro** (about 15 steps: edge crop, gradients,
  colour, sharpen, denoise, stretch, star removal, contrast, colour, star reduction) to a quick
  finish that needs no AI or GPU.
- No double processing: when FitsMate has already removed gradients and calibrated colour, SASpro
  doesn't do it again.
- See every step in its own box, with its settings and a picture of the result. Open a step large
  and flip **Before** to see exactly what it changed.
- Sliders on every step. Change one and **Re-run from here**: only the steps after it run again.
- Starting values chosen for the kind of object (galaxy, nebula by filter, reflection nebula, star
  cluster), which learn from the values you settle on.
- **Make it pop**, **Make it warmer** and **Make it cooler** looks, each saved as a new picture.
- **Web gallery and profile**: the Gallery page makes a polished web page of your Final pictures
  with their info boxes, telescope pictures, signature and your profile (photo, story, map and kit
  list), ready to open in a browser or put on any web host.
- **Build your own workflows** on the Workflows page: drag tools from SASpro, RC Astro, Siril,
  GraXpert, StarNet2 and FitsMate onto a page and join them with pipes, Visio style. Saved
  workflows join the processing menus beside the ready-made ones.
- A step bar and a clock while it works, on the PC and on the phone.
- Sign a picture with your own signature and logo, and add an info box with the object, kit,
  exposures and integration read from the stack.

<p align="center"><img src="docs/images/saspro-looks.jpg" alt="M 1 finished in SASpro, then with Make it pop, Make it warmer and Make it cooler, side by side" width="900"><br>
<em>M 1 finished with Beginner OSC with RC Astro, then Make it pop, warmer and cooler.</em></p>

## Android and Windows

FitsMate brings your astrophotography workflow together across mobile and desktop.

### Android

- Connect to supported smart telescopes.
- Browse and transfer imaging sessions.
- Manage files on your phone or USB-C storage.
- Preview and inspect FITS images.
- Analyse subs, find poor-quality exposures and leave them out.
- Stack multiple nights and telescopes on the phone.
- Send new nights straight into the Star Archive on your PC, and stack there from the phone.
- Back up a night in the field; it goes to the PC by itself when you are home.
- Finish in SASpro from the phone, see the steps, move the sliders and re-run.
- Open, crop, sign, share and delete Final pictures.

### Windows

<img src="docs/images/start.png" alt="Windows start screen with the suggested folder layout" width="640">

- Manage your complete Star Archive.
- Organise existing imaging collections.
- Ingest new telescope sessions.
- Batch-stack multiple targets.
- Manage and combine completed stacks, and see the nights each stack came from.
- Plate solve every stack, even with no coordinates in the FITS, and name what is in the field.
- Hand stacks to Seti Astro Suite Pro (or AstroWizard), including older stacks whose subs are gone,
  and finish them in SASpro step by step, with sliders, from FitsMate.
- Serve the Star Archive to your phone or a browser, at home or over Tailscale, and update the PC
  from there.
- Back up the Star Archive to another drive or Google Drive, with scheduled daily differential
  backups and restore.

## FitsMate – Your data. Your nights. One universe.

From the first exposure to a lifetime of astronomical discoveries, FitsMate helps keep every observation organised, accessible and ready to become part of something bigger.

## Download

The [latest release](../../releases/latest) is rebuilt on every change.

- **Android:** open that page on your phone, tap `fitsmate-debug.apk`, and open the download (allow
  installs from your browser when Android asks). After that, use **Check for update** in the app.
- **Windows:** install `FitsMate-windows.msi`, or unzip `FitsMate-windows.zip` and run
  `FitsMate.exe` (no install needed). When a newer build is out, the app offers **Update now**.

## More detail

- [Star Archive guide](docs/star-archive.md): the Library, building a clean archive, ingesting new nights, stacking,
  Finish in SASpro step by step, the Star Archive server and backups.
- [What's new](docs/whats-new.md): every change, grouped by feature.
- [Google Drive setup](docs/google-drive-setup.md): optional uploads to Google Drive.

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

## Data

FitsMate bundles Gaia DR3 stars (ESA/Gaia/DPAC, CC BY-SA 3.0 IGO), Tycho-2 stars from AT-HYG
(astronexus, CC BY-SA 4.0) and OpenNGC deep-sky objects
(Mattia Verga, CC BY-SA 4.0). See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
