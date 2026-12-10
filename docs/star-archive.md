# Star Archive and the Library

<p align="center"><img src="images/star-archive-and-fits-management.jpg" alt="FitsMate: Star Archive and FITS management. Organise imaging data by object, scope and date, analyse and manage FITS subs, and import, organise, review and stack on Android and Windows." width="900"></p>

The Library (FitsMate for Windows) is where you manage all your data from all your telescopes. It
reads an archive that grew by hand over many nights, builds a clean **Star Archive** from it without
touching the original, keeps that archive topped up straight from the telescope, and stacks any mix
of objects, scopes and nights from it.

[Back to the README](../README.md)

## 1. Open the Library

On FitsMate's first screen, under **Library**, press **Open Library…** and choose your archive
folder, for example `D:\Astronomy\Star Data`. FitsMate remembers it, so next time the button reads
**Open Library: D:\Astronomy\Star Data** and goes straight back. **Another archive…** opens a
different one. With a folder already open, **Library** is also at the top right of that page.

The menu on the left goes to each part of FitsMate: **Library**, **Telescope** (connect a telescope),
**Stacking** (open a folder or FITS files, combine stacks), **Pictures** (all Final pictures),
**Gallery** (a web page of your pictures), **Workflows** (build your own processing workflows),
**Archive tools** (clean archive, check, old stacks, backups), **Profile** (about you, for the gallery) and
**Settings** (the **Star Archive server**, stacking options and updates).

## 2. Find your way around

<img src="images/library.png" alt="The Library: object cards with thumbnails, telescopes and nights" width="900">

The Library lists **object → telescope → night**:

| Level | What it shows |
| --- | --- |
| Object | A thumbnail, the telescopes that shot it, the number of nights, subs and minutes, and its newest stack |
| Telescope | Nights, subs and minutes from that scope (for example `DwarfMini` or `S50`) |
| Night | Sub count, sub length, filter and minutes, for example `13 subs · 15s · ASTRO · 3 min` |

The line at the top adds up the whole archive, for example `3 objects · 5 nights · 36 subs · 8 min`.

What is counted, and what is left out:

- Only raw subs count. Stacks from any app (`Stacked_*`, `DSO_Stacked_*`, `stacked-16_*`,
  `*wizardstack*`, `FitsMate_*`, AstroWizard `_AW` steps) and DWARF `failed_` subs are left out.
- A sub copied into two folders counts once.
- Darks kept in a `Darks` folder beside the lights are found and used.
- A night is the evening it started, so subs taken after midnight keep that evening's date.
- Flats and bias are found too: DWARF `flat_…` and `bias_…` files, and anything in a `flats` or `bias`
  folder beside the lights. They are used when stacking that night (see [Flats](#flats)).

### Object cards

Each object card shows a picture: its newest stack, or a sub when there is no stack yet. Under the
name it lists the telescopes and nights and the newest stack. When a night is newer than that stack,
the card says so, for example **Subs from 2026-12-08 are newer than this stack: stack again to
include them.** **Show stack** opens the stack, and **Open in SASpro** hands it on (or **Open in AstroWizard** when
SASpro isn't on the PC). **Finish in SASpro ▾** turns the newest stack into a finished picture (see
[Finish in SASpro, step by step](#finish-in-saspro-step-by-step)).

The Library is one list that scrolls as a whole. **Ingest new subs…**, **Stack** and **☄ Stack
comet** stay pinned at the top. The objects are grouped into sections (Messier, NGC, IC, Caldwell,
Sharpless, Barnard, Comets, Solar system, Other, and your own), which open and close with a click.
Right-click an object to move it to another section or to rename it.

## 3. Build a clean archive

<img src="images/build-clean-archive.png" alt="The Build a clean archive preview with From, To, counts, renamed targets and example paths" width="520">

**Build clean archive…** makes a new, tidy archive from the one you have:

1. **From** is the folder that is open. It is only read: nothing in it is moved, renamed or deleted.
2. **To** is suggested as `Star Archive` next to it, for example `D:\Astronomy\Star Archive`. You
   can choose another folder.
3. The preview shows:
   - how many files, objects and nights go in;
   - what is left out (copies of the same sub, stacks and failed subs);
   - which targets are renamed, for example `NGC 7032 → NGC 7023`;
   - for each object, an example of a file's **From** path and its new **To** path.
4. Press **Link N files** (or **Copy N files**). With **Link instead of copying** ticked, files on the
   same drive are hard-linked, so the archive takes no extra space. Where linking isn't possible,
   files are copied.

The new archive looks like this:

```
Star Archive\
  M 45\
    DwarfMini\
      2026-11-30\
        lights\     raw subs
        darks\
        flats\
    S50\
      2025-11-18\
        lights\
  NGC 7023\
    S50\
      2026-10-13\
        lights\
```

- Each object gets one spelling, so `M45` and `M 45` end up in one folder.
- Wrong target names are fixed with `target-names.txt` in your `.fitsmate` folder (the preview
  shows where). It starts with `NGC 7032 = NGC 7023`. Add one line per fix, then build again.
- The plan is saved as `fitsmate-archive-plan.csv` in the new folder, listing every file's source
  and destination.

When it is built, the Library opens the new archive.

## 4. Add new nights from the telescope

Press **Ingest new subs…**. FitsMate goes to the telescope screen with a banner saying which archive
the subs go to.

- Connect a **Seestar S50** or **DWARF** over WiFi (**Find my telescope**, or type its address),
  or open its folder over a **USB cable**.
- Tick the nights to add and press **Add to archive**.
- Subs and matching darks are filed as `Object\Scope\Date\lights`, joining the object folders that
  are already there. Stacks and failed subs on the scope are skipped.
- **Cancel, back to Library** leaves without adding anything.

Back in the Library, the new night appears under its object, and the object card warns that its
stack is older than the new subs.

## 5. Stack

Tick any mix of objects, telescopes and nights, and the button shows what will be stacked, for
example **Stack M 45 (27 subs)**. **Clear** unticks everything. Each ticked object gets one stack.

The stacks run as a batch:

- Subs are checked for bad frames first (saved results are reused), and darks are used.
- Nights, telescopes and sub lengths of an object go into one stack. Broadband subs (IRCUT, Astro)
  and dual-band subs (LP, duo-band) are stacked apart.
- Each stack is auto-cropped and saved as a 32-bit FITS, a JPG and a log.
- **Stack at:** (in **Settings**) sets the resolution: **Auto** (full resolution where there
  is room), **Half size** (fastest, one pixel per 2×2 colour cell), **Full resolution** (every sensor
  pixel, as Siril and DeepSkyStacker do) or **Drizzle ×2** (twice the sensor's resolution, for 50+
  subs). The log says which was used, and why if it had to step down.

While it runs:

- **Live view**: about once a second the picture shows the sub being prepared, then the stack
  building up as each sub is added.
- **Show details** lists each sub as it is checked (stars, FWHM, roundness, sky and noise), each sub
  left out and why (for example `left out, FWHM 4.1 (z 3.6)`, or "left out by hand"), and a summary
  such as `Kept 379 of 515 subs; 136 left out.` The stacking log follows in the same window, with a
  line like `Checking subs took 4.2 s … reading 310 ms per sub (13 MB/s), measuring 60 ms per sub.`
- When it finishes, each object says how long it took, for example `Done: 600 subs, 200 min, in 35 s`,
  and the stacking window says `Finished: 600 subs stacked in 21 s (plus 4 s checking subs first).`

Subs are read one at a time in name order, which suits hard drives, and measured and stacked on all
cores. FitsMate uses at most half of the PC's memory and gives it back to Windows after each stack.

### Flats

When a night has flats, every sub of that night is divided by them after its dark is subtracted,
which evens out vignetting and removes dust shadows. FitsMate looks for them only with that night:

- in the lights' own folder (DWARF puts `flat_gain_2_bin_1_ir_1.fits` there; `ir_1` is the Astro
  filter and `ir_2` duo-band, and only the one for the lights' filter is used),
- in a `Flats` folder inside it or beside it, such as `M 45\S50\2025-11-18\flats` next to `lights`.

The bias comes from a `Bias` folder in the same places. Several flats are combined into one master
flat (the median of each pixel, with the bias taken off). Without a bias, the dark's level stands in.
The master is scaled per Bayer colour, so flats taken with a coloured panel don't tint the stack.

The stacking window shows **Flats applied: …**, the log says how much vignetting the master flat
corrects, and the stack's `_sources.csv` lists the flats and bias. A night with no flats is stacked as
before.

### Plate solving

When a stack is finished, FitsMate finds where it is on the sky. It starts from where the subs say
the telescope pointed and matches the stack's stars to a star catalogue that comes with FitsMate
(Gaia DR3 to magnitude 10 and Tycho-2 on to 12.5), so it works offline, even on the sparse
fields around galaxies. The stack's FITS then holds its exact centre, scale
and rotation as a standard WCS, which Siril, PixInsight and ASTAP use for annotation and photometric
colour calibration. The result shows what is in the field, for example **On the sky: M 31, M 110,
M 32**, and the log has the details. A very sparse field (fewer than six catalogue stars) may not
solve; the stack is saved either way.

### Performance log

Every stack, comet stack and combine adds one line to `FitsMate performance log.csv`, in a
`FitsMate logs` folder next to the archive (for example `D:\Astronomy\FitsMate logs\`). Each line has
the object, the subs in and stacked, cores and memory used, how fast the files were read, the seconds
spent checking subs and on each stacking step, and the CPU use. **Performance log** in the stacking
window opens the folder. Open the file in Excel to compare stacks or to see where the time goes.

### Earlier stacks (when the original subs are gone)

Put any older stacked FITS of an object in a **Stacked** folder inside that object's folder, for
example `Star Archive\M 1\Stacked\`. Click **Refresh** and the Library lists them under the
object as **Earlier stacks**, each with its own tick box. The folder names Stacks and Old stacks work too.

- Tick nights and earlier stacks together: the subs are stacked first, then the new stack is aligned
  with the ticked earlier stacks and they are averaged, each weighted by its noise so the deeper
  stacks count for more. The result is saved as `FitsMate_<object>_<subs>x_plus_<n>_stacks.fits`.
- An object with no subs left (only earlier stacks) still appears; tick two or more of its stacks
  to combine them into `FitsMate_<object>_combined_<n>_stacks.fits` in the object's folder.
- Files in a Stacked folder are never treated as subs, and Build clean archive leaves them out.

**Copy old stacks in…** looks through another folder (such as your old `Star Data`, only read)
for stacks: Seestar `Stacked_*`, DWARF `stacked*`, AstroWizard `*wizardstack*`, Siril-style and
FitsMate's own. It shows where each goes (`<object>\Stacked\`), then links or copies them. Edit
steps (`_AW3_`), failed subs and stacks already in the archive are left out.

### What made each stack

Every stack FitsMate saves gets a `<stack>_sources.csv` beside it: each sub, dark and earlier stack
that went in, with its full path and size, and the subs left out with the reason. **Stacked (n)** on
an object's row lists all its stacks with the date each was made and what it was made from;
**Show files** lists every source file by folder. Stacks made before Build 96 or by other apps say
"not recorded".

Each stack also shows its **Nights**: the telescope and date of every night of subs in it, with the
number of subs, such as "S50 2025-11-18 (8), DwarfMini 2026-11-30 (13)". For a stack that combined
earlier stacks, their nights are counted in too. The same nights show beside each stack under
**Earlier stacks** in the Library.

### Opening earlier stacks in SASpro (or AstroWizard)

Every stack in **Stacked (n)** and every row under **Earlier stacks** has a **SASpro** button (or
**AstroWizard** when SASpro isn't on the PC), and a **SASpro workflow ▾** menu. On an object with no
subs, only stacks you copied in (like M1), **Open in SASpro** on the object row opens its newest stack.

### Combining saved stacks

In **Stacked (n)**, tick two or more stacks and press **Combine N stacks**. FitsMate aligns them and
makes a weighted average, saved in the object's Stacked folder as
`FitsMate_<object>_combined_<n>_stacks.fits`. If the ticked stacks were made from some of the same subs,
it warns you first, because those subs would count twice.

### Deleting old stacks and bad subs

In **Stacked (n)**, the 🗑 beside a stack moves it, with its JPG, log and sources file, to the
Recycle Bin after you confirm. **Bad subs…** on an object's row checks all its nights (saved results
are reused), lists the subs marked bad by night, and after you confirm moves them to the Recycle Bin.
Where there is no Recycle Bin, deleted files go to a `_trash` folder in the archive instead, which the
Library ignores. Only the archive's copy is removed: originals elsewhere (your old Star Data) stay.

### Check archive

**Check archive…** reads the header of every sub in `Object\Scope\Date\lights` (and darks, flats,
bias) and lists any in the wrong object folder (by the sub's name, else the OBJECT card, with your
renames applied) or the wrong telescope folder (by INSTRUME/TELESCOP, else the kind of name). It
also looks at where each sub pointed (RA/DEC in its header): a sub more than about 2° from its
folder's object is listed with what is there instead, and subs in an `Unknown` folder are given the
name of the object they pointed at, such as `IC 1396`. Names that mean the same object, such as
`C 4` and `NGC 7023`, count as one. Each
shows where it belongs; tick the ones to move and click **Move**. Files are only moved inside the
archive, never overwritten, and each move is listed in `fitsmate-check-<time>.csv`.

### Standard folders and Final

Every object folder in a clean archive has a **Stacked** folder and a **Final** folder, made when the
archive is built or opened. Keep your finished, edited versions (from SASpro, AstroWizard or any editor) in **Final**,
as many as you like; name your signed ones with `_signed`. The object card shows how many Final
versions there are and uses the newest as the object's picture: a new edit saved in Final shows
within a few seconds. Click the picture to choose a different Final version (or go back to
Automatic). **Final (n)** on the row opens a window with all the Final pictures; click one to see it
large, or **Use as picture**. Zoom with the mouse wheel or **− Fit +**, and drag to move around.
**Crop…** lets you drag a box over the part to keep; **Save crop** saves it as a new picture in Final
(`name_crop.jpg`, `name_crop2.jpg`, …) at full resolution, and the original stays as it is. JPG,
PNG, TIFF and FITS work; a FITS crop stays FITS. **← Back to the Library** (or Esc) closes the window.

A Finish in SASpro result shows once, as its JPG; its full-quality FITS is kept beside it.
**✍ Sign & info…** adds your signature, logo and an info box (object, kit, exposures, integration,
read from the stack) as a new picture beside the original, and that becomes the object's picture.
Your signature picture, logo and info box choices are in **⚙ Picture settings**.

**🗑 Delete…** in the same window moves that one picture to the Recycle Bin after you confirm. Its
own working files go too: its FITS or JPG of the same name, its SASpro log, and its starless and
stars-only images in **Final\Parts**. Signed and cropped versions have their own names, so they stay.
On the phone, open a Final picture and press **🗑 Delete**; it goes to the PC's Recycle Bin the same way.

In a clean archive, new stacks from the Library are saved in the object's **Stacked** folder. They
are listed there with the earlier stacks, but ticking the object doesn't tick FitsMate's own stacks,
since they hold the same subs again.

## 6. Output, SASpro and AstroWizard

These settings are in **Settings** (the menu on the left), and decide where stacks go and what
happens to them:

- **SASpro folder:** FitsMate finds Seti Astro Suite Pro by itself, for example in
  `D:\Astronomy\code\setiastrosuitepro` (a source copy set up with `.venv`), and shows **Found: …**.
  If it says **Not found**, press **Browse…** and pick SASpro's folder. FitsMate runs SASpro as its
  own program, through its command line.
- **When FitsMate can't plate solve a new stack, ask SASpro:** SASpro tries its Gaia library, ASTAP
  and Astrometry.net, as set up in SASpro's Preferences, and can solve blind. To solve offline, download
  the Gaia library and build the blind solve index once in SASpro (Gaia Local Library).
- **RC Astro (rc-astro.exe):** RC Astro's command-line tools, found in `D:\Astronomy\RC-Astro\CLI`
  or picked with **Browse…**. The workflows run BlurXTerminator, NoiseXTerminator and StarXTerminator
  with it. Each tool needs its RC Astro licence activated on the PC.
- **After each new stack, run SASpro's…:** Nothing, **Beginner OSC with RC Astro**, **RC Astro
  Cleanup**, **Beginner OSC (Cosmic Clarity)**, **Cosmic Clarity Cleanup** or **Quick finish (no AI)**.
  Beginner OSC with RC Astro also keeps the starless and stars-only images (`_starless`, `_stars`)
  in **Final\Parts**, out of the way of your pictures. The same workflows are in **Finish in SASpro ▾** on each object and
  **SASpro workflow ▾** beside each stack. Results go in the object's **Final** folder
  (`<stack>_SASpro_<workflow>.fits` and `.jpg`, with `_log.txt`). Each step starts SASpro afresh,
  so a workflow takes a minute or more, and longer with Cosmic Clarity.
- **Stacks go to:** each object's own folder, or a folder you choose. **Reset** goes back to each
  object's folder.
- **Also copy each stack's FITS to a folder** (optional): for a program that picks files up from a
  folder, such as PixInsight.
- **Open each new stack in SASpro:** when ticked, each stack made from the Library opens in SASpro
  as soon as it is saved. **Open in SASpro** on an object card or in the batch list does the same
  by hand. An open SASpro gets the file straight away.
- **AstroWizard program** shows only when SASpro isn't found. FitsMate finds `AstroWizard.exe` in a
  folder with "wizard" in its name; if it says **Not found**, press **Browse…** and pick the .exe.
- **Leave gradients and colour to SASpro** (stacking options, on by default when SASpro is found):
  the stacker skips its own gradient removal and colour calibration, so the stack isn't processed
  twice. A stack that already had them done skips SASpro's own.

### Finish in SASpro, step by step

<p align="center"><img src="images/saspro-looks.jpg" alt="M 1 finished in SASpro, then with Make it pop, Make it warmer and Make it cooler, side by side" width="900"><br>
<em>M 1 finished with Beginner OSC with RC Astro, then Make it pop, warmer and cooler.</em></p>

**Finish in SASpro ▾** on an object runs a whole workflow on its newest stack with no clicking, and
puts the result in the object's **Final** folder. **Beginner OSC with RC Astro** is the fullest: crop
the noisy edges, remove gradients, calibrate colour, sharpen and denoise with BlurXTerminator and
NoiseXTerminator, stretch, remove green, take the stars off with StarXTerminator, add contrast and
colour to the object, shrink the stars and put them back.

1. **Watch it work.** A thick bar on the picture fills green step by step, with **Step n of N** and a
   running clock, in the Library, in the Final pictures window and on the phone.
2. **See every step.** Open the picture from **Final (n)** and press **Steps & sliders**. One coloured
   box per step shows who did it (FitsMate, SASpro, RC Astro, Cosmic Clarity, or Skipped and why),
   its exact settings and a small picture of the image after it. So if a result looks wrong, you can
   see which step did it.
3. **Open a step large.** **🔍 Open large and adjust** fills the window with that step's picture.
   Press **Before** to flip to the step before and back. **Previous**, **Next** and **All steps** move
   around.
4. **Adjust it.** Each step has sliders (stretch brightness, sky darkness, green removal, contrast,
   colour, star size and brightness, star amount, and RC Astro's own settings, with **Light /
   Standard / Heavy** buttons). Each slider says what it does and which way to move it. Move one and
   press **▶ Re-run from here**: only that step and the ones after it run again, so a star change
   takes seconds.
5. **Defaults learn from you.** FitsMate picks a starting profile from the kind of object and the
   filter: **Galaxy**, **Nebula (broadband)**, **Nebula (dual-band filter)**, **Reflection nebula**,
   **Star cluster** or **Other**. The values you re-run with become the new defaults for that kind of
   object, or for that one object if you tick **only M 1** (or whichever object it is).
6. **Pick a look.** **Adjust ▾** on a finished picture gives **Make it pop**, **Make it warmer** and
   **Make it cooler**. Each saves a new picture beside the old one, with its own step box.

The other workflows are **RC Astro Cleanup**, **Beginner OSC (Cosmic Clarity)**, **Cosmic Clarity
Cleanup** and **Quick finish (no AI)**, for a PC without RC Astro or a GPU.

### Build your own workflows

<p align="center"><img src="images/workflows.png" alt="The Workflows page: tools by program on the left, boxes joined by pipes in the middle, the selected box's settings on the right" width="900"></p>

**Workflows** in the left menu (the pipe icon) is a page where you draw your own workflow.

1. **New ▾** starts a blank workflow, or one of the ready-made ones laid out as boxes to change.
2. Drag a tool from the list on the left onto the page (or click it to drop it in the middle). The
   tools are grouped by program: FitsMate, SASpro, RC Astro, Siril, GraXpert and StarNet2. A program
   that isn't found says **not found**; **Locate…** points to it.
3. Drag from a box's right-hand dot to the next box's left-hand dot to join them with a pipe. Star
   removal has two outputs, the starless image and the stars, so they can be processed apart and
   joined again with **Put stars back**.
4. Click a box to set it on the right. Each setting says what it does. A box can be switched off,
   and the image then passes straight through.
5. **Save**. The workflow is now under **My workflows** in **Finish in SASpro ▾**, **SASpro workflow ▾**,
   the after-each-stack setting and on the phone. **▶ Run on a stack…** runs it from the page.

The result goes in Final with its step boxes and sliders, like any other finish.

## 7. Gallery and Profile

<p align="center"><img src="images/gallery-screen.png" alt="The Gallery page: title, options, the profile card and the pictures to include" width="440"> <img src="images/gallery-web.jpg" alt="The finished web gallery" width="440"></p>

**Gallery** (the picture-frame icon) makes a web page of your work, one picture per object: the
picture chosen for it in the Library. Click a picture to leave it out, give the page a title, choose
what it shows (info boxes, telescopes, About me and kit, map), and press **Build the gallery**. It is
saved as a folder (in the Library's **Gallery** folder unless you pick another) that opens in any
browser and needs nothing from the internet, so you can copy it to any web host. Tick **Sign
pictures that aren't signed yet** to sign the gallery's copies; your own pictures stay as they are.

**Profile** is the About part of the gallery: your name, photo, a line about you, your story, links
(website, AstroBin, Instagram), where you observe from and your kit. **Use the place in my stacks**
fills in your site, and the map can show the exact spot or round it to about 1 or 10 km. **Add my
telescopes from the Library** starts your kit list. It saves as you type.

## Use the archive from your phone (Star Archive server)

<img src="images/phone-steps.jpg" alt="The phone's step boxes with their pictures and sliders" width="270" align="right">

FitsMate on the PC can act as a server, so the phone app can send subs into the archive and stack
there, at home or away over Tailscale.

1. On the PC, open your archive in the Library once (for example `D:\Astronomy\Star Data`).
2. On FitsMate's first screen, turn on **Star Archive server**. Note the address (such as
   `http://192.168.1.20:8642`, or the one marked Tailscale) and the pass code. If Windows asks whether
   FitsMate may use the network, allow **Private networks**.
3. On the phone, on FitsMate's first screen under **Star Archive on PC**, type the address and pass
   code and tap **Open Star Archive**: the Library opens, where you can tick nights, press **Stack** and
   see or download the results.
4. To send new subs, connect the telescope (or open a phone or USB folder), select the nights and
   choose **Star Archive on PC** (Copy or Move). The PC receives them in `FitsMate Incoming` beside the
   archive and files them as `Object\Scope\Date\lights` with their darks. Stacks and pictures from the
   telescope stay in `FitsMate Incoming`.

The server speaks plain HTTP on one port (8642 unless you change it). On your home WiFi that stays in
your home; away from home, use Tailscale, which encrypts the connection. **Listen on** can limit the
server to one network, such as the PC's Tailscale address. Any browser works too, at the same address.

- **The pass code is remembered.** The browser offers to save it like a password and logs in again by
  itself. The PC's server panel also shows a link with the pass code in it; bookmark it on the phone
  to go straight in.
- **Update the PC from the phone.** When a newer build is out, the Star Archive page offers **Update
  the PC now**. FitsMate on the PC downloads and installs it, restarts with the server still on, and
  the page reconnects by itself. It won't start while a stack, copy or archive build is running.
- **Live view**: a stack started from the phone shows the same live picture on the page as it builds.
- **Finish in SASpro from the phone.** Each object has **✨ Finish in SASpro…**. It runs on the PC from
  the newest stack, and the banner shows the step bar and clock. In the picture viewer, **📝 Steps**
  shows the step boxes; tap one to open it full width, with its sliders, **Before**, and **Re-run from
  here**. **✨ Adjust…** gives Make it pop, warmer and cooler.
- **Finish pictures from the phone.** Open a Final picture to **Download** or **Share** it, **✂ Crop**
  it by dragging a box, **Sign & info** it with your signature and an info box, or **🗑 Delete** it (to
  the PC's Recycle Bin). A signed version becomes the object's picture.
- **Stacked FITS on the phone.** Under each object's **Stacks**, **Download FITS** saves the stack to the
  phone's **Downloads/FitsMate** folder, and **Open in…** (in the FitsMate app) hands it straight to
  another app on the phone, such as a FITS viewer or processing app.


## Back up the archive

**Star Archive backup** on the first screen copies the archive to another drive, a network share,
or Google Drive.

1. **Back up** is the archive the Library has open (for example `D:\Astronomy\Star Archive`).
   **Change…** picks another.
2. **To**: **Choose…** an external drive or folder. For Google Drive, install
   [Google Drive for desktop](https://www.google.com/drive/download/); FitsMate then offers
   **Google Drive (G:\My Drive)**, and Drive uploads the backup in the background. Check your Google
   storage has room for the whole archive.
3. Press **Back up now**. The first backup is a full copy, kept in
   `FitsMate Backup\Star Archive\Full 2026-12-08 0200`. A full backup that is stopped or interrupted
   carries on where it left off next time.
4. After that, **Back up changes now** (or the daily run) makes a differential backup: only the files
   new or changed since the full backup, in `Differential 2026-12-09 0200`. Each differential holds
   everything changed since the full backup, so a restore needs only the full backup and the newest
   differential. Files that the previous differential already holds are copied from the backup drive,
   so the archive's own drive is read only for what is really new.
5. Turn on **Back up changes every day at 02:00**. It runs while FitsMate is open. Tick **Also when
   FitsMate is closed** to add a *FitsMate Backup* task to Windows Task Scheduler, which runs
   `FitsMate.exe --backup`; if the PC is off at that time, it runs when the PC is next on.
6. **Start a new full backup every N days** (blank: only when you press **New full backup**) and
   **Keep 2 full backups and 7 differentials** decide when old sets are deleted.

Each set lists every archive file in `_fitsmate_backup.tsv`. **Restore…** beside a set rebuilds the
archive as it was then into an empty folder you choose; it never writes into the archive itself.
**Backup log** opens the record of every run.
