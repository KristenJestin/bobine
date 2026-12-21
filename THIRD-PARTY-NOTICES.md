# Third-party notices

## Phosphor icons

Bobine draws its icons from the "fill" weight of [Phosphor Icons](https://phosphoricons.com)
(and the "bold" weight for the list icon, which has no fill, for the magnifying glass,
whose fill weight has a solid lens, and for the loading spinner, whose fill weight is a disk), embedded as SVG files under `assets/icons/`. Phosphor is under the MIT licence, reproduced below
as it requires.

```
MIT License

Copyright (c) 2023 Phosphor Icons

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## libmpv for Android (the Android app)

The Android app (`apps/android/`) plays films with libmpv, taken prebuilt from Maven Central as
`dev.jdtech.mpv:libmpv:1.0.0` (sha256 of the AAR:
`df146592480fc8418415a06b1f1a1d6318b0088e21f52254b0e9a82b61ca8fa2`), built by
[libmpv-android](https://github.com/jarnedemeulemeester/libmpv-android) at tag `v1.0.0` (commit
`fcf6745703dc1265bca88f12fee8fc355ddf251e`), whose `buildscripts/include/depinfo.sh` pins every
version below. The APK carries its shared libraries and its small Kotlin wrapper (`MPVLib`); the
app calls the wrapper and copies no code from it or from any other player.

| Component | Version | Licence |
|---|---|---|
| libmpv-android (build scripts, `MPVLib` wrapper, JNI glue) | 1.0.0 | MIT |
| [mpv](https://mpv.io) | 0.41.0 | GPL-2.0-or-later (built with its GPL parts, as FFmpeg is GPL here) |
| [FFmpeg](https://ffmpeg.org) | 8.1 | GPL-3.0-or-later (configured `--enable-gpl --enable-version3`) |
| [libass](https://github.com/libass/libass) | 0.17.4 | ISC |
| [libplacebo](https://code.videolan.org/videolan/libplacebo) | 7.360.1 | LGPL-2.1-or-later |
| [FreeType](https://freetype.org) | 2.14.3 | FreeType License (FTL), or GPL-2.0-or-later |
| [HarfBuzz](https://harfbuzz.github.io) | 14.1.0 | MIT ("Old MIT") |
| [FriBidi](https://github.com/fribidi/fribidi) | 1.0.16 | LGPL-2.1-or-later |
| [fontconfig](https://www.freedesktop.org/wiki/Software/fontconfig/) | 2.17.1 | MIT-style (fontconfig licence) |
| [libxml2](https://gitlab.gnome.org/GNOME/libxml2) | 2.15.2 | MIT |
| [libunibreak](https://github.com/adah1972/libunibreak) | 6.1 | zlib |
| [dav1d](https://code.videolan.org/videolan/dav1d) | 1.5.3 | BSD-2-Clause |
| [Mbed TLS](https://github.com/Mbed-TLS/mbedtls) | 3.6.6 | Apache-2.0 (or GPL-2.0-or-later) |
| [Lua](https://www.lua.org) | 5.2.4 | MIT |
| LLVM libc++ (`libc++_shared.so`, from the NDK) | NDK 29 | Apache-2.0 WITH LLVM-exception |

Bobine is under the AGPL-3.0, and every licence above can be combined with it: the GPL-3.0-or-later
of this FFmpeg build, and through it the whole of libmpv, is compatible with the AGPL-3.0 (section
13 of both); GPL-2.0-or-later and LGPL-2.1-or-later code may be used under the GPL-3.0; Apache-2.0
is compatible with the GPL-3.0; MIT, ISC, BSD, zlib and the FTL are permissive. The corresponding
source of the libraries is libmpv-android's tag `v1.0.0`, whose scripts download each component
at the version above.

libmpv-android's MIT licence, as it requires (its text is the MIT licence reproduced above, under
these copyright lines):

```
Copyright (c) 2016 Ilya Zhuravlev
Copyright (c) 2016 sfan5 <sfan5@live.de>
```
