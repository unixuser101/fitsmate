# Third-party data in FitsMate

FitsMate's own code is the project's. It bundles two catalogues, each under its own licence.

## Star catalogue (`core/src/main/resources/stars.bin`)

Used for plate solving. It holds about 480,000 stars to magnitude 10. They were taken from the
[gaia-catalog](https://pypi.org/project/gaia-catalog/) package (MIT licence, Steven Michael), moved
to epoch 2026.0 by their proper motions, and packed by `tools/make_star_catalog.py`.

Each star's B-V colour, used for photometric colour calibration, was taken from
[Stellarium](https://stellarium.org)'s star catalogues (`stars_0` to `stars_3`, Gaia DR3 and
Hipparcos), matched by Gaia source id or by position. Only the colour index (a measured fact about
each star from the Gaia and Hipparcos data credited below) is kept.

- This work has made use of data from the European Space Agency (ESA) mission Gaia
  (https://www.cosmos.esa.int/gaia), processed by the Gaia Data Processing and Analysis Consortium
  (DPAC, https://www.cosmos.esa.int/web/gaia/dpac/consortium). Funding for the DPAC has been provided
  by national institutions, in particular the institutions participating in the Gaia Multilateral
  Agreement. Gaia DR3: Gaia Collaboration et al. (2023), A&A, 674, A1. Licence:
  [CC BY-SA 3.0 IGO](https://creativecommons.org/licenses/by-sa/3.0/igo/). `stars.bin` is shared
  under the same licence.
- The brightest stars come from Hipparcos 2 (van Leeuwen, 2007, A&A, 474, 653), provided by ESA.

## Deep-sky catalogue (`core/src/main/resources/deepsky.tsv`)

Used to name the objects in a field and to match their names (M 31 = NGC 224, C 4 = NGC 7023). It is
a trimmed copy of [OpenNGC](https://github.com/mattiaverga/OpenNGC) by Mattia Verga, licensed
[CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/), made by `tools/make_deep_sky.py`.
`deepsky.tsv` is shared under the same licence.
