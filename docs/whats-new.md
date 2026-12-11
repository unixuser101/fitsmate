# What's new in FitsMate

Every change to `main` publishes a new build on the [latest release](https://github.com/unixuser101/fitsmate/releases/latest).
This page groups the changes by feature, newest first, up to the latest build.

[Back to the README](../README.md)

## Star Archive on the phone: never stuck when the PC can't be reached

- Tapping **Star Archive** opens it at once with *Connecting…* and a Cancel button, instead of waiting on
  a blank screen. If the PC doesn't answer, the page says why and what to check, with **Retry** and
  **Connection settings** (the PC's address and pass code). The ⚙ button at the top goes there too.
- The reason is specific: the phone can't find the name (Tailscale off?), nothing is listening on the port
  (Star Archive server off), no answer at all (FitsMate closed, PC asleep, firewall, or the server
  listening on one network only), or FitsMate took the connection but didn't reply (stuck or busy).
- On the PC, a Star Archive server set to one address (such as Tailscale's 100.x) that isn't up yet when
  FitsMate opens, as after a restart or an update, keeps trying every 10 seconds instead of staying off.
- The phone's pass code check no longer waits on FitsMate's window, so a busy PC still lets the phone in.

## Neutral sky: no more teal or navy background (Finish in SASpro)

- A new **Neutral sky** step, just before the stretch, evens out the sky's colour while the picture
  is still linear. Before, the stretch could crush one colour of the sky to black: on M 16 shot with the
  LP filter, red was 0 across the whole sky, so it came out navy and the faint red nebula went with it.
  Now the sky comes out grey and the outer nebula keeps its red. Its slider goes from 0 (off) to 1.
- Picked blind: of four M 16 versions (the old one and three new recipes), David chose this one.
- Bright nebulae take out less green (Remove Green 0.4 instead of 0.8): with the sky even, there's
  much less green to remove.

## Training mode: 4 versions, you pick the best (PC and phone)

- **Finish in SASpro ▾ → 🎓 Training mode** on the PC, or **✨ Process… → 🎓 Training** on the phone,
  makes 4 versions of a stack: **A** as now, **B** softer with the core held back, **C** punchier
  (more contrast and colour), and **D** with a darker sky and fewer stars. The steps up to the stretch
  run once and are shared, so the 4 versions take about as long as 2 runs. Each version shows FitsMate's grade.
- **Pick this one** saves that version in Final as the object's picture, keeps your pick (and the
  versions you passed over) in your grades, and makes its settings the starting point for that
  kind of object.
- **✗ All bad** when none of the 4 is any good: they're kept in your grades as bad and no settings are
  saved. If FitsMate graded all 4 Poor too, it says so: the stack itself (often a mosaic) is the likely
  problem, and a single stack is worth trying. **Try bolder versions** makes 4 that are twice as far apart.
- **Click or tap a version to see it full size.** On the PC, ◀ Previous and Next ▶ step through
  the versions and Pick works from the big view; on the phone the viewer has ◀ Pick this one ▶.
- **Another round around my pick** makes 4 new versions closer together around your pick, so a few
  rounds home in on the settings you like.

## Results graded by FitsMate and by you (Finish in SASpro, PC and phone)

- **FitsMate's grade.** After every Finish in SASpro, FitsMate looks at the finished picture and grades
  it **Good**, **Check** or **Poor**. It checks for a colour cast in the sky, one colour taking over the
  picture, a core burnt out to white, a sky that is washed out or crushed to black, and a grainy sky.
  Each problem names the slider to try. The grade is in the log, in the Final pictures window on the
  PC, and under the picture on the phone. Results made before this are graded the first time you
  open them.
- **Your grade.** Press 👍 Good, 👌 OK or 👎 Poor under any result. Your grade is kept with that
  picture's settings and FitsMate's grade, in `ratings.jsonl` in FitsMate's folder. The line under the
  buttons shows how often FitsMate's grade agreed with yours, so the grader can be tuned against your
  eye. Grading the Messier objects first gives a good mix.
- **Learn from a good one.** Once you grade a result Good, **Use these settings as the starting point
  for this kind of object** makes its slider values the defaults for its profile (for example Bright
  nebula or Galaxy).

## Bright nebulae keep their core (Finish in SASpro)

- **Core protection for bright nebulae.** M 42, M 43, M 8, M 16, M 17, M 20, Carina (NGC 3372), the Tarantula
  (NGC 2070) and a few others now get the **Bright nebula** profile. A new **Core protection (HDR)** step
  runs SASpro's WaveScale HDR on the starless image, so the core keeps its detail instead of burning
  out to white. The profile also protects highlights more in the stretch (0.55) and uses gentler
  contrast (0.3) and colour (1.5). On David's M 42 stack, the area above 92% brightness dropped from
  0.32% of the picture to 0.02%.
- For other objects the step is off. Its box still has the slider, so raise **Core protection** to
  switch it on for any picture.

## One picture per result, Sign & info and Back on the PC, a green progress bar (Windows, phone)

- **One picture per result.** A Finish in SASpro result now shows once in Final (its JPG), not twice
  as a JPG and its FITS. The full-quality FITS is still kept and goes with the picture if you delete it.
- **Sign & info on the PC.** In the Final pictures window, **✍ Sign & info…** adds your signature,
  logo and info box, as the phone does. It makes a new picture beside the original, which becomes
  the object's picture.
- **Back.** **← Back to the Library** (or Esc) leaves the Final pictures window.
- **Clearer delete.** **Delete…** says it removes this one picture, lists its own working files that
  go with it (FITS, starless and stars-only parts, log), and that signed or cropped versions stay.
- **Green progress bar.** While SASpro works, a thick bar on the picture fills green step by step.
- **Phone crop fixed.** The crop box lines up with the picture, its top and bottom edges can be
  grabbed even at the edge of the screen, and its height can be changed.

<p align="center"><img src="images/phone-progress.png" alt="SASpro on the PC, 1:23: Beginner OSC with RC Astro, NoiseXTerminator, Step 6 of 15" width="420"></p>

## A web gallery of your pictures, and your astronomer profile (Windows)

Two new entries in the left menu:

- **Gallery** (the picture-frame icon) makes a web page of your Final pictures: one per object,
  the picture you chose for it in the Library. Click a picture to leave it out. **Build the
  gallery** writes `index.html` and the pictures at web sizes into a Gallery folder in your
  Library (or a folder you choose) and opens it in your browser. The page has the title, your
  totals (objects, hours of light, nights, telescopes with their little pictures), filters for
  galaxies, nebulae, clusters and each telescope, and a large view with the picture's info box,
  arrows and swipe to the next one. Tick **Sign pictures** to put your signature (and logo) on the
  gallery's copies of pictures that aren't signed yet; your own pictures stay as they are. The
  folder needs nothing from the internet: open it from the PC, or copy the whole folder to any
  web host.
- **Profile** is about you: your name, photo, a line about you, your story, links (website,
  AstroBin, Instagram), where you observe from and your kit. Type the place's latitude and
  longitude, paste a map link, or press **Use the place in my stacks**. The map in the gallery can
  show the exact spot, or round it to about 1 km or about 10 km. The kit list groups smart
  telescopes, telescopes, cameras, mounts, filters, guiding, accessories and software, each with
  its picture; **Add my telescopes from the Library** fills in the ones FitsMate has seen.
  It saves as you type.

<p align="center"><img src="images/gallery-screen.png" alt="The Gallery page in FitsMate: title, options, the profile card and the pictures to include" width="440"> <img src="images/profile.png" alt="The Profile page: name, photo, story, links, observing site with map rounding, and kit" width="440"><br>
<img src="images/gallery-web.jpg" alt="The finished web gallery with totals and filter buttons" width="440"> <img src="images/gallery-large.jpg" alt="The web gallery's large view with the info box" width="440"></p>

## Build your own workflows from SASpro, RC Astro, Siril, GraXpert and StarNet (Windows)

A new **Workflows** page in the left menu (the pipe icon) lets you draw a processing workflow
instead of picking a ready-made one. Drag tools from the list on the left onto the page, then drag
from a box's right-hand dot to the next box's left-hand dot to join them with a pipe. Click a box
for its settings on the right: sliders and choices, with what each one does, and **More settings**
for the fine ones. A box can be switched **OFF**, and the image then passes straight through.

The tools come from:

- **SASpro**: every tool FitsMate's SASpro workflows use (background, colour, stretch, curves,
  saturation, star reduction, clarity, Cosmic Clarity), with the same sliders.
- **RC Astro**: BlurXTerminator and NoiseXTerminator with RC Astro's own settings, and
  StarXTerminator with two outputs, the starless image and the stars.
- **Siril** (siril-cli): background extraction, auto and arcsinh stretch, remove green,
  saturation, denoise and deconvolution.
- **GraXpert**: AI background extraction, AI denoise, and AI sharpening of detail or of stars.
- **StarNet2** (starnet2.exe): star removal, with the starless image and the stars as two outputs.
- **FitsMate**: crop edges, **Put stars back** (joins a starless and a stars image) and
  **Blend two** (mixes two versions of an image).

Each program is found by itself in the usual places (for example `D:\Astronomy\siril`,
`D:\Astronomy\Graxpert`, `D:\Astronomy\StarNetv2CLI_Win`); **Locate…** beside it points to
another one. A box whose program isn't found is skipped and the image goes on through.

**New ▾** starts a blank workflow or one of FitsMate's SASpro workflows laid out as boxes, to
change. Once saved, your workflows are in the **SASpro workflow ▾** and **Finish in SASpro ▾**
menus under **My workflows**, in the list of what to run after each new stack, and on the phone.
**▶ Run on a stack…** runs it from the page. The result goes to the object's Final folder with a
picture of every step, and its sliders: change one and **▶ Re-run from here** saves the new value in
the workflow and runs only from that box on.

<p align="center"><img src="images/workflows.png" alt="The Workflows page with FitsMate, GraXpert, Siril, SASpro and StarNet boxes joined by pipes" width="900"></p>

## Download stacked FITS to the phone for other processing apps (phone)

A stack made on the phone now has **Save to Downloads**, which puts the 32-bit FITS and the JPG in
**Downloads/FitsMate/<night>**, where file managers and FITS or astro processing apps can find
them. **Open FITS in…** hands the stacked FITS straight to another app, the way "Open with" does.

In **Star Archive on PC**, each stack still has **Download FITS** (saved to Downloads/FitsMate on the
phone) and now also **Open in…**, which fetches the stack from the PC and offers every app on the
phone that opens files. **Share** on a FITS now offers every app instead of only picture apps.

## Watch SASpro work: a step bar and a clock (Windows, phone)

While Finish in SASpro is running, the Library and the Final pictures window on the PC show a
spinner, a **Step 3 of 15** bar and a running clock. The phone shows the same in the banner at the
top and over the picture viewer. The bar appears as soon as a run starts, even when every step is
kept from the last run and nothing needs to run again.

## Open a step large and compare it with the step before (Windows, phone)

<img src="images/phone-steps.jpg" alt="The phone's step boxes with Open large and adjust and sliders" width="270" align="right">

**Steps & sliders** now shows the step boxes in place of the picture, in rows that scroll with the
mouse wheel, so every step, its sliders and **▶ Re-run from here** are within reach on Windows.

Each box has **🔍 Open large and adjust**. The step's picture then fills the window, with its
sliders and **Light / Standard / Heavy** underneath, and **Previous**, **Next** and **All steps** to
move around. The card shows the picture after the step; press **Before** to flip to the step before
and back, to see exactly what the step changed. Every slider says what it does and which way to move
it. RC Astro's fine-tuning sliders are under **More settings**. After a re-run the card stays on
the step you were looking at.

On the phone, tap a step box to open it full width with the same Before button, slider help and
Previous / Next. The steps and the step card now scroll with a finger, and the boxes wrap two to a
row instead of running off the right edge.

The **Crop edges** box shows the whole stack with the part that was kept outlined in yellow.

## Crop a Final picture on the phone (Android)

<img src="images/phone-crop.jpg" alt="Cropping a Final picture on the phone" width="270" align="right">

Open a Final picture on the phone and press **✂ Crop**. Drag a box (or its edges and corners) over
the part to keep and press **Save**. The PC saves the cropped copy beside the original in Final, at
full resolution, and the original stays as it is.

## A signed picture becomes the object's picture (Windows, phone)

When you make a signed or info version of a picture from the phone with **Sign & info**, it becomes
the object's picture in the Library straight away: it is the finished one.

## One scrolling Library page (Windows)

The Library is now one list that scrolls as a whole, with **Ingest new subs…**, **Stack** and
**☄ Stack comet** pinned at the top so they are always in reach. The stacking, SASpro and RC Astro settings
moved to **Settings**, and building a clean archive, checking it and copying old stacks in are in
**Archive tools**.

## Edge crop as the first step of Finish in SASpro (Windows, phone)

Every Finish in SASpro workflow now starts with **Crop edges**, done by FitsMate itself. It trims the
ragged edges of the stack, where fewer frames overlapped and the noise (colour speckle included) is
higher than in the middle, before gradient removal and the rest see them. Its box has two sliders:
**Edge noise allowed** (lower crops more) and **Extra trim each side**. The crop keeps the plate
solution, moved to match.

NoiseXTerminator no longer fails on Heavy: Light, Standard and Heavy move only the main sliders.

## Sliders on every step, and defaults by kind of object (Windows, phone)

The step boxes of a Finish in SASpro picture now have sliders:
- **Stretch:** brightness (sky median), highlight protection, sky darkness.
- **Remove Green**, **Curves** (contrast) and **Saturation** (colour).
- **Star reduction:** halos, star size, star brightness, and **Stars put back:** star amount.
- **Make it pop / warmer / cooler:** each look's own sliders.
- **BlurXTerminator, NoiseXTerminator, StarXTerminator:** RC Astro's own settings, read from
  `rc-astro <tool> --json`, with **Light / Standard / Heavy** buttons (0.6×, 1× and 1.4× RC Astro's
  defaults; settings that default to 0, meaning automatic, stay automatic).

Move a slider and press **Re-run from here**. FitsMate keeps every step's output, so only the steps
from the change on run again: a star amount change takes seconds, a stretch change skips gradient
removal, BlurX and NoiseX. The picture is updated in place.

**Defaults by kind of object.** Each finish picks a profile from the object (FitsMate's catalogue)
and the filter (the FITS FILTER card or the file name): **Galaxy**, **Nebula (broadband)**,
**Nebula (dual-band filter)**, **Reflection nebula**, **Star cluster** or **Other**. Each has its
own starting values (galaxies protect highlights more; dual-band nebulae get more green removal and
colour; clusters keep all their stars). The values you re-run with become the defaults for that
kind of object, or, with **only M 1** (or whichever object) ticked, for that object alone. The step boxes say which
profile was used and why.

**From the phone.** Each object has **✨ Finish in SASpro…** (it starts from the newest stack, on the
PC), and the sliders and **Re-run from here** work in the phone's **📝 Steps** too. While SASpro is
working, the status at the top says what it's doing.

## Make it pop, warmer or cooler (Windows, phone)

**Adjust ▾** on a Final picture made by Finish in SASpro (in the Final pictures window, or
**✨ Adjust…** in the phone's picture viewer) gives one-click looks, like AstroWizard's. Each saves a
new picture beside the old one (`<name>_pop`, `_warmer`, `_cooler`, FITS and JPG), and its step boxes
carry on from the picture's own, so you can see exactly what the look did.

- **Make it pop:** S-curve (s_med, 0.5), clarity (0.25, radius 3) and saturation 1.25.
- **Make it warmer:** Lab b curve, mid 0.5 → 0.525 (yellow), and Lab a, 0.5 → 0.51 (red).
- **Make it cooler:** Lab b curve, mid 0.5 → 0.475 (blue).

## See every step of a SASpro finish (Windows, phone)

Each **Finish in SASpro** picture now keeps its steps. **Steps** in the Final pictures window (and
**📝 Steps** in the phone's picture viewer) shows one coloured box per step, in order: who did it
(SASpro, RC Astro, Cosmic Clarity, FitsMate, or Skipped and why), the exact settings, and a small
picture of the image after that step. Click a picture to see it larger. So when a result looks
wrong, you can see which step did it. The pictures are in `Final\Parts\<name>_steps`, and the log
beside the picture starts with the same settings list. Each SASpro tool now runs on its own, so a
finish takes a little longer.

Also:
- **Beginner OSC with RC Astro** now reduces the stars before putting them back (Halo-B-Gon, then
  the faint wings dropped and the stars dimmed a little), and the stretch gives a darker sky with
  more colour (median 0.10, black point 2.5 sigma, highlights eased less), with stronger curves and
  saturation on the nebula.
- When SASpro is on the PC, the stacker leaves gradient removal and colour calibration to SASpro
  (**Leave gradients and colour to SASpro**, on by default in the stacking settings), so the stack
  isn't processed twice. A stack that already had them done skips SASpro's own.

## Delete Final pictures (PC and phone)

**🗑 Delete…** on a Final picture (in the **Final (n)** window or from **Pictures**) moves it to the
Recycle Bin after you confirm, with the files saved with it: its FITS or JPG twin, its SASpro log, and
its starless and stars-only images in Final\Parts. On the phone, open a Final picture and press
**🗑 Delete**. Handy while trying SASpro workflows: you can restore anything from the Recycle Bin.

## Seti Astro Suite Pro in place of AstroWizard (Windows)

FitsMate now drives [Seti Astro Suite Pro](https://www.setiastro.com) (SASpro) as its own program,
through SASpro's command line. None of SASpro's code is in FitsMate. FitsMate finds SASpro by
itself in `D:\Astronomy\code\setiastrosuitepro` (a source copy set up with `.venv`), or in a folder
named like "setiastrosuitepro" or "Seti Astro Suite Pro". The release download works too.

- **Open in SASpro** replaces **Open in AstroWizard** everywhere. AstroWizard is still used when
  SASpro isn't on the PC.
- **Finish in SASpro ▾** on each object, and **SASpro workflow ▾** beside each stack, run one of
  SASpro's canned workflows with no clicking. The result goes in the object's **Final** folder as
  FITS and JPG, with a log of each step:
  - **Beginner OSC with RC Astro**: the whole canned workflow. It runs gradient, background and
    colour, then BlurXTerminator and NoiseXTerminator while the image is linear. Then a gentle
    stretch that keeps the colour and holds back bright cores, and Remove Green. StarXTerminator
    then takes the stars off, the nebula gets curves and saturation, and the stars are put back.
  - **RC Astro Cleanup**: gradient, BlurXTerminator, NoiseXTerminator, stretch, Remove Green,
    curves, saturation.
  - **Beginner OSC (Cosmic Clarity)**: gradient, background, colour, Cosmic Clarity sharpen and
    denoise, stretch, Remove Green, curves, saturation.
  - **Cosmic Clarity Cleanup**: gradient, sharpen and denoise, stretch, Remove Green, curves,
    saturation.
  - **Quick finish (no AI)**: the Beginner OSC steps that need no GPU.

  Each workflow gives one picture in Final (FITS and JPG). The starless and stars-only images from
  StarXTerminator go in **Final\Parts**, which the Pictures and Final lists leave out. The stretch
  is now done on the whole image before the stars come off: stretching the starless image on its
  own blew bright nebulae like M 1 out to white.

  The RC Astro tools run through RC Astro's own command line, `rc-astro.exe`. FitsMate finds it in
  `D:\Astronomy\RC-Astro\CLI`, or it can be set in the Library. A tool that isn't licensed on the
  PC is skipped, and the log says how to activate it.

  White Balance is left out when FitsMate has already colour calibrated the stack. Colour steps are
  left out on mono stacks. Crop is left out, as FitsMate has already cropped the stack. If Cosmic Clarity isn't set up in SASpro, its steps are skipped and the
  log says how to set it up.
- **After each new stack, run SASpro's…** (Library settings) finishes every new stack with the
  workflow you pick.
- **When FitsMate can't plate solve a new stack, ask SASpro:** SASpro tries its Gaia library, then
  ASTAP, then Astrometry.net, and can solve blind. The stack is saved again with the solution.
- **Guess from FITS** asks SASpro to plate solve a stack or sub when the headers say nothing and
  FitsMate's own plate solve finds no match. The catalogue object in the field gives the name.

## Plate solving with no coordinates (Windows and Android)

**Guess from FITS** now works even when the subs don't say where the telescope pointed: FitsMate
finds the field from the pattern of its stars alone, offline, with its built-in star catalogue, and
names what is in it. It takes a few seconds (up to a minute the first time, while it builds its index).

## Rename an object, with a guess from its FITS files (Windows and Android)

Right-click an object in the Library (or use **Rename…** on its card) to rename it: its folder in the
archive is renamed, or merged into an existing folder of that name, and its mosaic folder follows. An
object called **Unknown** shows **What is this? Guess from FITS…**: FitsMate reads a few of its subs'
headers and suggests a name from the object the telescope wrote, or from the catalogue object where the
subs point (RA/Dec). On the phone's Star Archive page, press and hold the object: the sheet has
**Guess from the FITS files** and **Rename**.

## Mosaics listed under their object (Windows and Android)

The Library no longer shows **Mosaic_M31** (or **M 31_mosaic**) as an object of its own: its subs are
listed under **M 31** as a separate **S50 mosaic** (or DWARF… mosaic) telescope entry, with its own
nights to tick and stack. The mosaic folder's stacks and Final pictures show under M 31 too. Your
folders are not moved; **Build clean archive** or **Check archive** still files them into M 31 for good.

## Library sections (Windows and Android)

The Library is grouped into sections you open and close with a click: **Messier**, **NGC**, **IC**,
**Caldwell**, **Sharpless**, **Barnard**, **Comets**, **Solar system** and **Other**, each with its
number of objects and subs. They start closed, so the list is short, and FitsMate remembers which you
opened. Make your own sections too: right-click an object on the PC (or press and hold it on the phone's
Star Archive page) and choose **Move to a new section…** or one you made. **Move back to Messier** (or
its own catalogue) undoes it. Sections are kept in the archive folder (`fitsmate-sections.txt`), so the
PC and the phone show the same. Searching shows every match whatever section it is in.

## New menus (Windows and Android)

**On the PC** a menu down the left side is always there: **Library** (objects, nights, stacks and
Final pictures), **Telescope** (find and connect, copy tonight's subs, add them to your archive),
**Stacking** (open a folder or FITS files, combine stacks), **Pictures** (every Final picture in one
gallery), **Archive tools** (build a clean archive, check it, copy old stacks in, backup and restore)
and **Settings** (Star Archive server and phone link, stacking options, updates). Going to another
section and back returns to what you were doing there, such as a running stack.
**⚙ Picture settings** stays at the top right.

**On the phone** a bar along the bottom has **Telescope**, **Stack**, **Star Archive** (the PC's page)
and **Settings** (PC address and pass code, sending to the PC on home WiFi, Picture settings, Gaia,
night mode and updates).

## Picture settings (Windows and Android)

**⚙ Picture settings** (top of the Star Archive page, beside each object's Final pictures, and
**⚙ Picture settings** at the top of every screen in FitsMate on the PC, which opens it in your browser) opens Picture settings: your signature (typed or
your picture), your logo, the info box and which details it shows, and your location. Sign & info starts
from these, and for each picture you can still turn the signature, logo and info box on or off, or
change a detail, without changing your settings.

## Observatory or company logo, and easier signature upload (Windows and Android)

Sign & info now shows the **Upload signature PNG** button straight away (it was hidden until you
picked "My signature picture"). There is also an **Observatory or company logo** option: upload a PNG
once and tick it. Its colours are kept. With the info box it sits beside the signature; on the
picture alone it goes in the bottom-left corner.

## Your own signature picture, and choose what the info box says (Windows and Android)

In **Sign & info**, pick **My signature picture** and upload a PNG from the phone. A see-through PNG
is best, but a photo of your signature on white paper works too: FitsMate keeps the ink, turns it
white for the dark sky and crops it. The PC keeps it for next time.

The info box now lists every detail with a tick box: catalogue number, object name, type, date,
location, kit used, exposures, total integration, gain and processing. The details come from the
object's newest stack (its FITS header) and the Library. Your ticks and location are remembered.
New stacks also keep the subs' filter, sub length and site in their header.

## Sign a Final and add an info box, share it from the phone (Windows and Android)

The picture viewer on the Star Archive page has **Download**, **Share** and **Sign & info**. Sign & info
writes your signature and an info box (the object and its friendly name, what it is, telescopes, nights,
integration, sub length and filter) under the picture. You can edit every line first. The PC saves
it as a new `_signed_info.jpg` beside the original in the Final folder. Share sends the picture to any
app on the phone. Objects in the Library now show their friendly name too ("M 45 Pleiades"), and you can
search by it.

## Mosaic_M31 folders move into M31 (Windows)

A mosaic named with "mosaic" first (`Mosaic_M31`, `mosaic_M 31`) is now treated like one named with
"mosaic" last: it belongs to its object. Building the archive files its subs under `M 31/<scope> mosaic/…`,
and **Check archive…** offers to move an existing `Mosaic_M31` folder's lights, darks, flats and bias
there, then removes the folders the move left empty.

## Final pictures open on the phone (Windows and Android)

Tapping a Final picture on the Star Archive page now opens it full screen on the phone, whatever its
type. The PC turns TIFF, PNG and FITS edits into a phone-sized JPG on the fly (cached, so it is quick
the second time), each Final has its own Download link for the full file, and you can pinch to zoom.

## Field backups reach the PC by themselves (Android)

- **Phone/USB copies: also send to the PC when back on home WiFi**: in the field, back the night up
  to the phone or a USB drive as usual; when the phone is next on WiFi and FitsMate on the PC
  answers, the subs and darks are sent to the Star Archive in the background, and the PC files and
  stacks them. It keeps trying while the PC can't be reached (on the telescope's WiFi, or the PC off),
  and carries on where it stopped.

## Send the phone's stack to the PC for full processing (Android and Windows)

- After stacking on the phone, **Send subs and stack to PC for full processing** sends the stack's
  subs (with their darks, without the subs you left out) and the phone's stack to FitsMate on the PC.
  The PC files the subs into the Star Archive and makes the full stack; the phone's stack goes into
  the object's Stacked folder as `…_phone_v2.fits`, beside it.
- In the field, back the subs up to a phone or USB folder and stack from there; at home, open that
  folder and send it.

## The PC stacks what the phone sends (Windows)

- **Subs sent from the phone are stacked by themselves** once the PC has filed them into the archive:
  each night with new subs is stacked, as Pull from the telescope does. Turn it off under Star
  Archive server (**Stack each night the phone uploads**).
- The folder each finished stack's FITS is also copied to (Library) is now described as a processing
  folder: AstroWizard's, or the one you open in PixInsight with RC Astro.

## Pull from the telescope, from the phone (Windows)

- **Pull tonight's subs from the telescope** on the Star Archive web page: the PC copies the
  telescope's new subs and their matched darks, files them into the archive as
  Object\Scope\Date\lights, and stacks each night that came in. Everything runs on the PC; the phone
  only starts it and shows the progress, the live stack and the result.
- Subs already in the archive are skipped, so pulling again only brings new nights. **Stop** stops
  it, and pulling again carries on where it stopped.
- The PC must reach the telescope: on the telescope's WiFi, or with the telescope on your home WiFi
  (station mode). It uses the telescope address FitsMate on the PC last connected to.

## Deeper Gaia stars on request (Windows and Android)

- **Download deeper Gaia stars for each stack** (off by default): when a stack is finished, Gaia DR3
  stars to magnitude 16 for its field are downloaded from ESA's Gaia archive (or the CDS copy) and
  kept, so the same target needs no download next time. Up to 2 MB a field.
- Turn it on for small fields (long focal lengths, small sensors, crops), for a field that would not
  plate solve on the built-in catalogue, or for colour calibration on many more stars, each with
  Gaia's own colour. Smart telescopes and short refractors don't need it.
- Without internet the built-in catalogue is used as before.
- Plate solving also matches small fields better: it compares as many catalogue stars as the
  searched circle holds more sky than the frame.

## Stacking engine version (Windows and Android)

- **Every stack now says which stacking engine made it**: its file name ends in `_v2` (for example
  `FitsMate_M 51_120x_winsorized_v2.fits`), its FITS header has `STACKVER = 2`, and the stack list
  shows **engine v2**. FitsMate stacks from before have no version and show as **engine v1**.
- The number goes up whenever a change alters what a stack looks like, so you can tell which stacks
  would gain from stacking again. Version 2 brings cosmetic correction, gradient removal, colour
  calibration on the stars, lens distortion correction for subs and mosaics, dark scaling, plate
  solving of sparse fields and planetary stacking.

## Plate solving sparse fields (Windows and Android)

- **Galaxy fields now plate solve and colour calibrate**: the bundled star catalogue goes on to
  magnitude 12.5, with 1.95 million Tycho-2 stars (from AT-HYG) after the Gaia stars to magnitude 10.
  A Seestar's M 51 field holds only 2 catalogue stars to magnitude 10, too few to solve; it now holds
  14, and M 101 has 28. In tests M 51, M 101 and M 64 all solve to a fraction of an arcsecond.
- Colour calibration has more stars to measure too, with their Tycho B-V colours.
- The app is about 15 MB bigger for it.

## Straight mosaic seams through a lens (Windows and Android)

- **Mosaic panels are now straightened for the lens** before they are joined. Every panel goes
  through the same lens, so one radial distortion model is fitted on the stars the panels share,
  and each panel is corrected with it. Without it, a star in an overlap sits near the edge of two
  panels, pushed out opposite ways, and comes out doubled at the seam.
- In a test with 4.3 px of barrel distortion in the corners, the star misfit across the overlaps went
  from 0.62 to 0.10 px, and the residual at the seams from 74.6 to 21.9. The stacking log shows the
  line "Mosaic lens distortion corrected".

## Planetary stacking (Windows)

- **Lucky imaging of the Moon, Sun and planets**, as AutoStakkert and Siril do: open a folder with a
  planetary video and press **Planetary stack: name.ser** on its page. Every frame is graded on its
  sharpness, the sharpest are kept (**Best 5 / 10 / 25 / 50%**), aligned on the disc to a fraction of
  a pixel by phase correlation, and averaged.
- **Multi-point alignment** on the Moon and Sun: the disc is split into patches, each aligned on its
  own, which follows the seeing's local warping (in a test, 0.903 → 0.939 likeness to the true surface).
- **Wavelet sharpening** (None, Mild, Strong), as in RegiStax, on the finished stack.
- Reads **SER** (FireCapture, SharpCap, ASIStudio; colour and raw Bayer, 8 and 16 bit) and
  **uncompressed AVI** (grey, raw Bayer with the pattern found by itself, or 24-bit colour). MP4 is too
  compressed for lucky imaging: record SER or raw AVI, or convert with PIPP.
- Saves the sharpened stack as FITS and PNG, with the plain (unsharpened) average beside it as
  `_linear.fits` for your own processing.

## Dark scaling (Windows and Android)

- **A dark of another exposure or temperature now fits**: the dark's warm and hot pixels are matched
  to the same pixels in each light, and its dark current is scaled by the factor that takes them out
  (Siril's dark optimisation). The camera's offset is subtracted as it is.
- So a 15 s dark works for 30 s lights (scaled ×2.0), and a dark taken on a warmer night is scaled
  down. In a test with lights twice as long as the dark, the warm pixels left went from 449 to 16.
- With no dark of the lights' exposure, the nearest exposure at the same gain is now matched and
  shown as **Matching dark: … (15 s, scaled to the lights)**. The log gives each sub's factor.

## Lens distortion correction (Windows and Android)

- **Subs are aligned with their lens distortion**, as Siril's polynomial registration does: after
  the usual rotation, scale and shift, what's left between each sub and the reference is fitted with
  a smooth polynomial on 30 or more matched stars, and the sub is warped with it.
- This matters on wide fields that drift across the sensor over the night (an alt-az mount
  re-centring, big dithers): the same star sits in differently distorted parts of the lens, and
  edge stars used to stack into smears. In a test with 2.6 px of barrel distortion at the corners,
  the edges came out twice as clean.
- It is only used where it clearly helps (star misfit down by a quarter or more) and stays tame at the
  edges; the log says in how many subs and by how much. Up to 150 stars per sub are now found for it.
- Mosaic panels are still joined to each other with a rotation, scale and shift.

## Photometric colour calibration (Windows and Android)

- **True star colours**: after plate solving, each colour stack's catalogue stars are measured in red,
  green and blue and compared with the colours Gaia gives them (B-V), as Siril's photometric colour
  calibration does. Red and blue are scaled so the stars come out their real colours, with a Sun-like
  star white. The sky stays neutral.
- On real DWARF mini M 31 subs it calibrates on 31 stars with 0.12 mag scatter, and takes the green
  cast off the galaxy.
- The stack shows **Colours calibrated on 31 catalogue stars**, the FITS gets `PCC = T`, and the
  preview is stretched as one so the calibrated colours show. Untick **Calibrate colours on the stars**
  to keep the camera's own colours. It needs at least 6 catalogue stars in the field.
- The bundled star catalogue now carries each star's colour (from Gaia DR3 and Hipparcos, via
  Stellarium's catalogues), 0.5 MB more.

## Gradient removal (Windows and Android)

- **Gradients are taken out of every stack**: light pollution, moonlight and leftover vignetting, as
  Siril's background extraction does. The sky is sampled in a grid with the stars clipped away, a
  smooth surface is fitted to it, and any box that stands above the surface (a galaxy or nebula) is
  left out and the surface fitted again. The surface is then subtracted. The data stays linear and the
  object keeps its light: a test galaxy covering a fifth of the frame kept 99.6% of it.
- **The sky comes out neutral grey**: every colour's sky is put on the same level, so a light-polluted
  orange or a moonlit blue cast goes too.
- On by default; untick **Remove gradients** on the Stack screen (or on the phone) to keep the stack as
  it came out. Comet stacks are left as they are. The log says how much the sky varied before.

## Hot pixel removal (Windows and Android)

- **Hot and dead pixels are fixed in every sub** before stacking, without needing darks (cosmetic
  correction, as in Siril). A pixel well above or below its own colour's neighbours, with nothing
  raised around it, takes their median. Stars, even very sharp ones, light the pixels beside them and
  are left alone.
- This stops **walking noise**: on subs that drift slowly and aren't dithered (most Seestar and DWARF
  sessions), hot pixels used to stack into coloured streaks that rejection can't remove.
- On real DWARF mini subs it fixes about 1,000 hot and 200 dead pixels per sub, in about 0.3 s, and no
  star pixels. The log says how many were fixed in each sub.

## Plate solving and object names (Windows and Android)

- **Every stack is plate solved**: its brightest stars are matched to a star catalogue (Gaia DR3,
  bundled, so no internet is needed), starting from where the subs' headers say the telescope pointed.
  The stack's FITS gets the exact centre and a WCS (`RA---TAN`), which Siril, PixInsight, ASTAP and
  AstroWizard can read for annotation and photometric colour calibration.
- The result says **On the sky: M 31, M 110, M 32 (plate solved, 3.99″ per pixel)**, and the log gives
  the centre, scale, rotation and field size.
- **One object, one name**: "C 4" and "NGC 7023", or "NGC 224" and "M 31", are the same target. The
  Library and batch stack them together, and Build clean archive files them under one folder (an
  existing folder keeps its name; a new one takes the usual name, Messier first).
- **Check archive** now also looks at where each sub pointed. A sub far from its folder's object is
  listed (such as subs in `NGC 7380` that pointed at comet 3I), and subs in an `Unknown` folder are
  named from the sky, for example **IC 1396**.
- Fix: numbers in saved FITS headers were written with the PC's decimal comma on some languages.

## Full-resolution stacking and drizzle (Windows and Android)

- **Stacks are full resolution**: colour subs used to be debayered at half size (one pixel per 2×2
  colour cell). They are now debayered at every sensor pixel with the same gradient-corrected
  interpolation DeepSkyStacker uses, so a DWARF mini stack is 1997×1113 instead of 999×556 and stars
  are about 25% tighter (on 12 real M 31 subs: 2.6 instead of 3.5 sensor pixels across).
- **Drizzle ×2** (Bayer drizzle, as in Siril and PixInsight): each sub's raw pixels are placed straight
  onto a grid twice as fine, with no interpolation, and the subs' small movements fill in the colours.
  Sharpest with 50 or more subs; with few subs it is noisier.
- **Resolution** setting on the Stack screen, in the Library (**Stack at:**) and on the phone: **Auto**
  (full where there is room, the default), **Half size** (fastest), **Full resolution** or **Drizzle ×2**.
  If a mosaic would be too big or the aligned subs wouldn't fit on the disk, it steps down and says so
  in the log. Comet stacks and combining saved stacks stay at half size.

## Flats in stacking (Windows and Android)

- **Flats are used**: each night's flats are divided out after the dark is subtracted, as Siril and
  DeepSkyStacker do, which removes vignetting and dust shadows. Several flats are median-combined into
  a master flat, a bias is taken off them, and the master is normalised per Bayer colour so the colour
  balance doesn't change.
- **Found by themselves**: DWARF `flat_…_ir_1` / `ir_2` files beside the lights (the one for the lights'
  filter: Astro or duo-band), and any flats in a `Flats` folder, with the bias from a `Bias` folder.
  In the Star Archive that is `flats` and `bias` beside `lights` under the night's date. Flats are only
  taken from the same night, never from another night or object.
- The stacking window says **Flats applied: …** and the log names the master flat and how much
  vignetting it corrects; `_sources.csv` lists the flats and bias with the subs.

## Star Archive backup (Windows)

- **Star Archive backup** on the first screen copies the archive to an external drive, a network share
  or Google Drive (through Google Drive for desktop's My Drive folder).
- The first backup is a full copy; after that **differential** backups copy only what is new or changed
  since the full backup. **Back up changes every day at 02:00** runs it daily, and **Also when FitsMate is
  closed** adds a Windows Task Scheduler task for it.
- Old sets are pruned (keep 2 full and 7 differentials by default), an interrupted full backup carries
  on, and **Restore…** rebuilds the archive from any set into an empty folder. ([#50](https://github.com/unixuser101/fitsmate/pull/50))

## Faster stacking and checking subs (Windows and Android)

- **Faster stacking**: subs are calibrated and aligned on several cores at once and kept in memory
  between steps instead of written to disk and read back. A 60-sub test went from 56 s to 9 s. ([#37](https://github.com/unixuser101/fitsmate/pull/37))
- **Live stacking view**: about once a second the picture shows the sub being prepared, then the
  stack building up as each sub is added. It shows on the Stack screen, in the stacking window, on the
  Batch screen (where Library stacks run), on the Android Stack screen and on the Star Archive page from
  the phone or a browser. ([#37](https://github.com/unixuser101/fitsmate/pull/37))
- **"Stacked in X s"**: the stacking window says, for example, `Finished: 600 subs stacked in 21 s
  (plus 4 s checking subs first)`, and each Library or batch target says `Done: 600 subs, 200 min,
  in 35 s`. ([#43](https://github.com/unixuser101/fitsmate/pull/43))
- **Faster checking of subs**: the check before a stack no longer waits on the window between subs, so
  every core keeps measuring. The files are read one at a time in name order, which is much quicker on
  a hard drive, and measured on all cores. ([#39](https://github.com/unixuser101/fitsmate/pull/39), [#49](https://github.com/unixuser101/fitsmate/pull/49))
- **Each sub's result in Show details**: while subs are checked, **Show details** lists every sub as it
  is measured (stars, FWHM, roundness, sky, noise), every sub left out with its reason (such as
  `left out, FWHM 4.1 (z 3.6)` or "left out by hand"), and `Kept 379 of 515 subs; 136 left out.`
  The stack's own log follows in the same window. ([#46](https://github.com/unixuser101/fitsmate/pull/46))
- **Reading and measuring timed apart**: the log says how long checking took, split into reading the
  files and measuring them, for example `reading 310 ms per sub (13 MB/s), measuring 60 ms per sub`,
  so a slow drive or virus scanner shows up. ([#48](https://github.com/unixuser101/fitsmate/pull/48))
- **Performance log**: every stack, comet stack and combine adds a line to `FitsMate performance
  log.csv` in a `FitsMate logs` folder beside the archive: subs in and stacked, cores, memory, read
  speed, seconds for each step, CPU use and the time spent checking subs. The **Performance log**
  button in the stacking window opens the folder. ([#38](https://github.com/unixuser101/fitsmate/pull/38), [#39](https://github.com/unixuser101/fitsmate/pull/39))
- **Memory is given back to Windows**: FitsMate uses at most half of the PC's memory, keeps fewer subs
  in memory (up to 6 GB), and returns the memory right after each stack instead of holding on to it
  while idle. ([#47](https://github.com/unixuser101/fitsmate/pull/47))
- **Fix**: stacking (for example C 39 on Build 117) failed with
  `com/sun/management/OperatingSystemMXBean`. It works again, and the performance log can never stop a
  stack. ([#40](https://github.com/unixuser101/fitsmate/pull/40))

## Combine saved stacks and see their nights (Windows)

- **Open in AstroWizard** for stacks whose subs are gone: each row under Earlier stacks has an
  **AstroWizard** button, and an object with only earlier stacks (like M1) opens its newest one from the
  object row. ([#45](https://github.com/unixuser101/fitsmate/pull/45))
- **Stacked (n)** has a tick box on each stack and a **Combine N stacks** button that merges the ticked
  stacks into a new one in the Stacked folder. It warns when the ticked stacks share subs. ([#44](https://github.com/unixuser101/fitsmate/pull/44))
- Each stack shows the nights (telescope and date, with the number of subs) it was made from, in
  Stacked (n) and under Earlier stacks in the Library. ([#44](https://github.com/unixuser101/fitsmate/pull/44))

## Comet stacking (Windows and Android)

- **☄ Stack comet** button on every stacking screen: next to Start stacking, next to Stack selected in the
  Library, and on the Star Archive page from the phone or a browser. It finds the comet by itself (no clicking on the
  nucleus), follows it through the subs using their capture times, and stacks the way dedicated tools
  do: once on the stars and once on the comet with the stars taken out, then puts the sharp comet back
  on the sharp stars.
- Saving writes the combined picture plus the **comet only** (stars removed) and **stars only** (comet
  removed) images, as FITS and JPG, for processing each on its own. On Windows the preview can show
  any of the three.
- If the comet can't be found, or hardly moved, it says so and you get the normal stack.

## Star Archive server (Windows and Android)

- **FitsMate on the PC can serve the Star Archive** on your network. Turn on **Star Archive server**
  on the first screen; it shows the address and a pass code. The phone app (first screen, **Star Archive
  on PC**) or any browser can then see the Library, tick nights, stack on the PC and look at or download
  the stacks.
- **Copy or move from the telescope straight into the archive**: select nights on the phone and choose
  **Star Archive on PC**. The PC files them as `Object\Scope\Date\lights` with their darks, as
  Ingest new subs does. Files already sent are skipped, so an interrupted upload can be started again.
- Works on home WiFi, and from anywhere over Tailscale (use the PC's Tailscale address).
- **Update the PC from the phone or a browser**: when a new build is out, the archive page offers
  **Update the PC now**; FitsMate on the PC installs it, restarts with the server on, and the page
  reconnects. It waits if a stack or copy is running. ([#42](https://github.com/unixuser101/fitsmate/pull/42))
- **The browser remembers the pass code**, and the PC shows a link with the pass code in it to bookmark. ([#42](https://github.com/unixuser101/fitsmate/pull/42))
- **A simpler first screen on Windows**: just Open Library and the Star Archive server. Telescopes,
  folders, FITS files and Combine are under **Other tools…** in the Library. ([#42](https://github.com/unixuser101/fitsmate/pull/42))

## Star Archive and the Library (Windows)

The headline feature: one place to manage every object, telescope and night. See the
[Star Archive guide](star-archive.md).

- **Delete old stacks** (🗑 in Stacked) and **bad subs** (Bad subs… on each object), to the Recycle Bin.
- **Zoom and crop in the Final window**: a crop is saved as a new Final picture; the original is kept.
- **Check archive…** finds subs in the wrong object or telescope folder and moves the ones you tick.
- **What made each stack** is saved beside it (`_sources.csv`); **Stacked (n)** lists an object's stacks
  with dates and sources, and **Final (n)** opens a window of its Final pictures.
- **New stacks go in Stacked**, a **new Final edit becomes the picture** by itself, and **clicking the
  picture** chooses which Final version to show.
- **Stacked and Final folders** in every object folder. Final holds your edited versions; the newest
  `_signed` one becomes the object's picture. **Copy old stacks in…** fills each Stacked folder from
  your old Star Data, with a preview first.
- **Earlier stacks**: put old stacked FITS in an object's `Stacked` folder and the Library lists
  them with tick boxes, to combine with new subs or with each other (for objects whose subs were lost).
- **The ticks clear after a stack** finishes, so the next stack starts fresh. ([#25](https://github.com/unixuser101/fitsmate/pull/25))
- **AstroWizard is found by itself** in any folder with "wizard" in its name (such as
  `D:\Astronomy\Astro Wizard`), **Browse…** picks `AstroWizard.exe` with the normal Windows Open
  dialog, and the program path is never mistaken for a folder. ([#23](https://github.com/unixuser101/fitsmate/pull/23))
- **Ingest new subs** from an S50 or DWARF, over WiFi or USB, straight into the archive's
  `Object\Scope\Date\lights` folders. ([#22](https://github.com/unixuser101/fitsmate/pull/22))
- **Output** settings: stacks go to each object's folder or one of your choice, with an optional
  copy of each FITS to another folder. ([#22](https://github.com/unixuser101/fitsmate/pull/22))
- **Open in AstroWizard** for any finished stack, and **Open each new stack in AstroWizard**. ([#22](https://github.com/unixuser101/fitsmate/pull/22))
- **Object cards** with a thumbnail, the newest stack, and a warning when newer subs aren't in that
  stack yet. ([#22](https://github.com/unixuser101/fitsmate/pull/22))
- **Build clean archive** shows the full **From** and **To** paths, suggests `Star Archive` next to
  the old folder, and gives an example path for each object. ([#21](https://github.com/unixuser101/fitsmate/pull/21))
- **Open Library…** on the first screen, remembered as **Open Library: <folder>**, and **Library**
  at the top of a folder's page. ([#20](https://github.com/unixuser101/fitsmate/pull/20))
- **The Library screen**: object → telescope → night with sub counts and minutes, tick any mix and
  **Stack selected**. ([#19](https://github.com/unixuser101/fitsmate/pull/19))
- **Build clean archive**: reads the old archive without changing it and hard-links every raw sub,
  dark, flat and bias into `Object\Scope\Date\lights` in a new folder. Mislabelled targets are
  fixed from `target-names.txt`; stacks, failed subs and duplicate copies are skipped. ([#19](https://github.com/unixuser101/fitsmate/pull/19))

## Stacking

- **Smarter batch stacking**: stacks from other apps, AstroWizard steps and DWARF `failed_` subs
  are skipped, each sub is used once, darks beside the lights are used, and broadband and dual-band
  subs are stacked apart while every scope and sub length of a target goes into one stack. ([#19](https://github.com/unixuser101/fitsmate/pull/19))
- **Combine stacked images…**: merge finished stacks from any app, aligned on the stars, matched in
  brightness and colour, and weighted so deeper stacks count for more. ([#18](https://github.com/unixuser101/fitsmate/pull/18))
- **Batch stacking** of every target in a folder, and a **Start over** button. ([#17](https://github.com/unixuser101/fitsmate/pull/17))
- The Stack screen shows which telescope took each set. ([#16](https://github.com/unixuser101/fitsmate/pull/16))
- Faster final combine, honest progress and a stacking log window. ([#12](https://github.com/unixuser101/fitsmate/pull/12))
- Subs are checked automatically on the Stack screen. ([#11](https://github.com/unixuser101/fitsmate/pull/11))
- Crop box for stacks and a proper Save dialog. ([#5](https://github.com/unixuser101/fitsmate/pull/5))
- Mosaics, multiple nights and multiple telescopes in one stack.
- In-app stacking with Winsorized sigma clipping and Generalized ESD rejection, and Auto to pick.

## Finding bad subs

- Each folder's analysis is remembered in `fitsmate-analysis.txt`, so subs aren't measured
  again. ([#10](https://github.com/unixuser101/fitsmate/pull/10))
- Every scope and night is analysed before stacking. ([#9](https://github.com/unixuser101/fitsmate/pull/9))
- Leave subs out of the stack, a sortable table, and Gentle / Medium / Ruthless flagging. ([#4](https://github.com/unixuser101/fitsmate/pull/4))
- Subs are analysed on every CPU core, and twice as fast per sub. ([#3](https://github.com/unixuser101/fitsmate/pull/3))
- Find bad subs in your own folders. ([#2](https://github.com/unixuser101/fitsmate/pull/2))
- FWHM, roundness, stars and background with median/MAD outlier flags.

## Folders and files

- Folder layout with day-first dates, and subs straight in the date folder. ([#8](https://github.com/unixuser101/fitsmate/pull/8))
- Suggested folder layout `Target\Scope\Date\lights`. ([#7](https://github.com/unixuser101/fitsmate/pull/7))
- Combine nights from your own folders. ([#6](https://github.com/unixuser101/fitsmate/pull/6))
- View single FITS files: file picker and Open with / Share on Android, Open FITS files on
  Windows. ([#1](https://github.com/unixuser101/fitsmate/pull/1))

## Apps and telescopes

- Windows self-update. ([#2](https://github.com/unixuser101/fitsmate/pull/2))
- FitsMate for Windows (Compose for Desktop).
- Seestar S50 support over its SMB share, alongside the DWARF mini over FTP.
