# Third-party data in FitsMate

FitsMate's own code is the project's. It bundles two catalogues, each under its own licence.

## Star catalogue (`core/src/main/resources/stars.bin`)

Used for plate solving and colour calibration. It holds about 2.4 million stars: 480,000 Gaia stars
to magnitude 10, and 1.95 million fainter Tycho-2 stars to V = 12.5. The Gaia stars were taken from the
[gaia-catalog](https://pypi.org/project/gaia-catalog/) package (MIT licence, Steven Michael), moved
to epoch 2026.0 by their proper motions, and packed by `tools/make_star_catalog.py`.

Each star's B-V colour, used for photometric colour calibration, was taken from
[Stellarium](https://stellarium.org)'s star catalogues (`stars_0` to `stars_3`, Gaia DR3 and
Hipparcos), matched by Gaia source id or by position. Only the colour index (a measured fact about
each star from the Gaia and Hipparcos data credited below) is kept.

The fainter stars come from [AT-HYG](https://codeberg.org/astronexus/athyg) v3.2 (Augmented
Tycho-HYG, by astronexus, [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/)), which
is the Tycho-2 catalogue with Hipparcos and Gaia DR3 cross-identifications. Stars already in the
Gaia list are left out; the rest keep their Tycho position (moved to epoch 2026.0), magnitude and
B-V.

- This work has made use of data from the European Space Agency (ESA) mission Gaia
  (https://www.cosmos.esa.int/gaia), processed by the Gaia Data Processing and Analysis Consortium
  (DPAC, https://www.cosmos.esa.int/web/gaia/dpac/consortium). Funding for the DPAC has been provided
  by national institutions, in particular the institutions participating in the Gaia Multilateral
  Agreement. Gaia DR3: Gaia Collaboration et al. (2023), A&A, 674, A1. Licence:
  [CC BY-SA 3.0 IGO](https://creativecommons.org/licenses/by-sa/3.0/igo/).
- The brightest stars come from Hipparcos 2 (van Leeuwen, 2007, A&A, 474, 653), provided by ESA.
- The Tycho-2 Catalogue (Høg et al., 2000, A&A, 355, L27) and the Hipparcos and Tycho Catalogues
  (ESA, 1997, ESA SP-1200).
- `stars.bin` is shared under [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/), the
  later version of the Gaia data's licence and AT-HYG's own.

## Deep-sky catalogue (`core/src/main/resources/deepsky.tsv`)

Used to name the objects in a field and to match their names (M 31 = NGC 224, C 4 = NGC 7023). It is
a trimmed copy of [OpenNGC](https://github.com/mattiaverga/OpenNGC) by Mattia Verga, licensed
[CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/), made by `tools/make_deep_sky.py`.
`deepsky.tsv` is shared under the same licence.
