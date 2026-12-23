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
`dev.jdtech.mpv:libmpv` version `1.0.0` (sha256 of the AAR:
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
is compatible with the GPL-3.0; MIT, ISC, BSD, zlib and the FTL are permissive.

**The corresponding source** of these libraries, at the exact versions above, is offered by this
repository itself, in its release
[`sources-libmpv-1.0.0`](https://github.com/KristenJestin/bobine/releases/tag/sources-libmpv-1.0.0):
libmpv-android at commit `fcf6745703dc1265bca88f12fee8fc355ddf251e` (its build scripts, which say
how each component is configured and built, and its JNI glue), and each component at the tag
those scripts take it from, with `SOURCES.md` naming every archive's upstream, tag and commit
(docs/releases.md, "The Android app's sources").

libmpv-android's MIT licence, as it requires (its text is the MIT licence reproduced above, under
these copyright lines):

```
Copyright (c) 2016 Ilya Zhuravlev
Copyright (c) 2016 sfan5 <sfan5@live.de>
```

## The Android app's other libraries

The APK carries these libraries from Google's Maven repository and Maven Central, each under the
[Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0), reproduced below as its
section 4 requires. Their artefacts carry no NOTICE file whose attributions this file would have
to repeat (looked at in AndroidX core's AAR and in the Kotlin, kotlinx, annotations and Guava
jars). The list is every module of the APK's runtime classpath (debug and release) but libmpv,
above, at the versions `apps/android/app/build.gradle.kts` and its Compose BOM resolve: the check
`every_bundled_library_is_in_the_notices` (run by `apps/android/ci.sh`) fails when the APK carries
a library this file does not name as `group:name`.

- [AndroidX and Jetpack Compose](https://developer.android.com/jetpack/androidx) (Google, the
  Android Open Source Project): `androidx.activity:activity`, `androidx.activity:activity-compose`,
  `androidx.activity:activity-ktx`, `androidx.annotation:annotation`,
  `androidx.annotation:annotation-experimental`, `androidx.annotation:annotation-jvm`,
  `androidx.arch.core:core-common`, `androidx.arch.core:core-runtime`, `androidx.autofill:autofill`,
  `androidx.collection:collection`, `androidx.collection:collection-jvm`,
  `androidx.collection:collection-ktx`, `androidx.compose.animation:animation`,
  `androidx.compose.animation:animation-android`, `androidx.compose.animation:animation-core`,
  `androidx.compose.animation:animation-core-android`, `androidx.compose.foundation:foundation`,
  `androidx.compose.foundation:foundation-android`, `androidx.compose.foundation:foundation-layout`,
  `androidx.compose.foundation:foundation-layout-android`, `androidx.compose.material3:material3`,
  `androidx.compose.material3:material3-android`, `androidx.compose.material:material-ripple`,
  `androidx.compose.material:material-ripple-android`, `androidx.compose.runtime:runtime`,
  `androidx.compose.runtime:runtime-android`, `androidx.compose.runtime:runtime-annotation`,
  `androidx.compose.runtime:runtime-annotation-android`, `androidx.compose.runtime:runtime-retain`,
  `androidx.compose.runtime:runtime-retain-android`, `androidx.compose.runtime:runtime-saveable`,
  `androidx.compose.runtime:runtime-saveable-android`, `androidx.compose.ui:ui`,
  `androidx.compose.ui:ui-android`, `androidx.compose.ui:ui-geometry`,
  `androidx.compose.ui:ui-geometry-android`, `androidx.compose.ui:ui-graphics`,
  `androidx.compose.ui:ui-graphics-android`, `androidx.compose.ui:ui-text`,
  `androidx.compose.ui:ui-text-android`, `androidx.compose.ui:ui-unit`,
  `androidx.compose.ui:ui-unit-android`, `androidx.compose.ui:ui-util`,
  `androidx.compose.ui:ui-util-android`, `androidx.concurrent:concurrent-futures`,
  `androidx.concurrent:concurrent-futures-ktx`, `androidx.core:core`, `androidx.core:core-ktx`,
  `androidx.core:core-viewtree`, `androidx.customview:customview-poolingcontainer`,
  `androidx.documentfile:documentfile`, `androidx.dynamicanimation:dynamicanimation`,
  `androidx.emoji2:emoji2`, `androidx.graphics:graphics-path`, `androidx.interpolator:interpolator`,
  `androidx.legacy:legacy-support-core-utils`, `androidx.lifecycle:lifecycle-common`,
  `androidx.lifecycle:lifecycle-common-java8`, `androidx.lifecycle:lifecycle-common-jvm`,
  `androidx.lifecycle:lifecycle-livedata`, `androidx.lifecycle:lifecycle-livedata-core`,
  `androidx.lifecycle:lifecycle-livedata-core-ktx`, `androidx.lifecycle:lifecycle-process`,
  `androidx.lifecycle:lifecycle-runtime`, `androidx.lifecycle:lifecycle-runtime-android`,
  `androidx.lifecycle:lifecycle-runtime-compose`,
  `androidx.lifecycle:lifecycle-runtime-compose-android`,
  `androidx.lifecycle:lifecycle-runtime-ktx`, `androidx.lifecycle:lifecycle-runtime-ktx-android`,
  `androidx.lifecycle:lifecycle-service`, `androidx.lifecycle:lifecycle-viewmodel`,
  `androidx.lifecycle:lifecycle-viewmodel-android`, `androidx.lifecycle:lifecycle-viewmodel-ktx`,
  `androidx.lifecycle:lifecycle-viewmodel-savedstate`,
  `androidx.lifecycle:lifecycle-viewmodel-savedstate-android`, `androidx.loader:loader`,
  `androidx.localbroadcastmanager:localbroadcastmanager`, `androidx.print:print`,
  `androidx.profileinstaller:profileinstaller`, `androidx.room:room-common`,
  `androidx.room:room-ktx`, `androidx.room:room-runtime`, `androidx.savedstate:savedstate`,
  `androidx.savedstate:savedstate-android`, `androidx.savedstate:savedstate-compose`,
  `androidx.savedstate:savedstate-compose-android`, `androidx.savedstate:savedstate-ktx`,
  `androidx.sqlite:sqlite`, `androidx.sqlite:sqlite-framework`, `androidx.startup:startup-runtime`,
  `androidx.tracing:tracing`, `androidx.tracing:tracing-ktx`, `androidx.transition:transition`,
  `androidx.versionedparcelable:versionedparcelable`, `androidx.window:window`,
  `androidx.window:window-core`, `androidx.window:window-core-android`,
  `androidx.work:work-runtime`, `androidx.work:work-runtime-ktx`.
- [Kotlin](https://kotlinlang.org) standard library (JetBrains):
  `org.jetbrains.kotlin:kotlin-stdlib`, `org.jetbrains.kotlin:kotlin-stdlib-common`,
  `org.jetbrains.kotlin:kotlin-stdlib-jdk7`, `org.jetbrains.kotlin:kotlin-stdlib-jdk8`.
- [kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines) and
  [kotlinx.serialization](https://github.com/Kotlin/kotlinx.serialization) (JetBrains):
  `org.jetbrains.kotlinx:kotlinx-coroutines-android`,
  `org.jetbrains.kotlinx:kotlinx-coroutines-core`,
  `org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm`,
  `org.jetbrains.kotlinx:kotlinx-serialization-core`,
  `org.jetbrains.kotlinx:kotlinx-serialization-core-jvm`.
- [JetBrains Java annotations](https://github.com/JetBrains/java-annotations):
  `org.jetbrains:annotations`.
- [JSpecify](https://jspecify.dev) annotations: `org.jspecify:jspecify`.
- [Guava](https://github.com/google/guava)'s `ListenableFuture` (Google):
  `com.google.guava:listenablefuture`.
- [JNA](https://github.com/java-native-access/jna), through which the app reaches its Rust core
  (`net.java.dev.jna:jna`, with its `libjnidispatch.so`): offered under the LGPL-2.1-or-later or
  the Apache License 2.0, taken here under the Apache License 2.0.

The Apache License 2.0:

```
                                 Apache License
                           Version 2.0, January 2004
                        http://www.apache.org/licenses/

   TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION

   1. Definitions.

      "License" shall mean the terms and conditions for use, reproduction,
      and distribution as defined by Sections 1 through 9 of this document.

      "Licensor" shall mean the copyright owner or entity authorized by
      the copyright owner that is granting the License.

      "Legal Entity" shall mean the union of the acting entity and all
      other entities that control, are controlled by, or are under common
      control with that entity. For the purposes of this definition,
      "control" means (i) the power, direct or indirect, to cause the
      direction or management of such entity, whether by contract or
      otherwise, or (ii) ownership of fifty percent (50%) or more of the
      outstanding shares, or (iii) beneficial ownership of such entity.

      "You" (or "Your") shall mean an individual or Legal Entity
      exercising permissions granted by this License.

      "Source" form shall mean the preferred form for making modifications,
      including but not limited to software source code, documentation
      source, and configuration files.

      "Object" form shall mean any form resulting from mechanical
      transformation or translation of a Source form, including but
      not limited to compiled object code, generated documentation,
      and conversions to other media types.

      "Work" shall mean the work of authorship, whether in Source or
      Object form, made available under the License, as indicated by a
      copyright notice that is included in or attached to the work
      (an example is provided in the Appendix below).

      "Derivative Works" shall mean any work, whether in Source or Object
      form, that is based on (or derived from) the Work and for which the
      editorial revisions, annotations, elaborations, or other modifications
      represent, as a whole, an original work of authorship. For the purposes
      of this License, Derivative Works shall not include works that remain
      separable from, or merely link (or bind by name) to the interfaces of,
      the Work and Derivative Works thereof.

      "Contribution" shall mean any work of authorship, including
      the original version of the Work and any modifications or additions
      to that Work or Derivative Works thereof, that is intentionally
      submitted to Licensor for inclusion in the Work by the copyright owner
      or by an individual or Legal Entity authorized to submit on behalf of
      the copyright owner. For the purposes of this definition, "submitted"
      means any form of electronic, verbal, or written communication sent
      to the Licensor or its representatives, including but not limited to
      communication on electronic mailing lists, source code control systems,
      and issue tracking systems that are managed by, or on behalf of, the
      Licensor for the purpose of discussing and improving the Work, but
      excluding communication that is conspicuously marked or otherwise
      designated in writing by the copyright owner as "Not a Contribution."

      "Contributor" shall mean Licensor and any individual or Legal Entity
      on behalf of whom a Contribution has been received by Licensor and
      subsequently incorporated within the Work.

   2. Grant of Copyright License. Subject to the terms and conditions of
      this License, each Contributor hereby grants to You a perpetual,
      worldwide, non-exclusive, no-charge, royalty-free, irrevocable
      copyright license to reproduce, prepare Derivative Works of,
      publicly display, publicly perform, sublicense, and distribute the
      Work and such Derivative Works in Source or Object form.

   3. Grant of Patent License. Subject to the terms and conditions of
      this License, each Contributor hereby grants to You a perpetual,
      worldwide, non-exclusive, no-charge, royalty-free, irrevocable
      (except as stated in this section) patent license to make, have made,
      use, offer to sell, sell, import, and otherwise transfer the Work,
      where such license applies only to those patent claims licensable
      by such Contributor that are necessarily infringed by their
      Contribution(s) alone or by combination of their Contribution(s)
      with the Work to which such Contribution(s) was submitted. If You
      institute patent litigation against any entity (including a
      cross-claim or counterclaim in a lawsuit) alleging that the Work
      or a Contribution incorporated within the Work constitutes direct
      or contributory patent infringement, then any patent licenses
      granted to You under this License for that Work shall terminate
      as of the date such litigation is filed.

   4. Redistribution. You may reproduce and distribute copies of the
      Work or Derivative Works thereof in any medium, with or without
      modifications, and in Source or Object form, provided that You
      meet the following conditions:

      (a) You must give any other recipients of the Work or
          Derivative Works a copy of this License; and

      (b) You must cause any modified files to carry prominent notices
          stating that You changed the files; and

      (c) You must retain, in the Source form of any Derivative Works
          that You distribute, all copyright, patent, trademark, and
          attribution notices from the Source form of the Work,
          excluding those notices that do not pertain to any part of
          the Derivative Works; and

      (d) If the Work includes a "NOTICE" text file as part of its
          distribution, then any Derivative Works that You distribute must
          include a readable copy of the attribution notices contained
          within such NOTICE file, excluding those notices that do not
          pertain to any part of the Derivative Works, in at least one
          of the following places: within a NOTICE text file distributed
          as part of the Derivative Works; within the Source form or
          documentation, if provided along with the Derivative Works; or,
          within a display generated by the Derivative Works, if and
          wherever such third-party notices normally appear. The contents
          of the NOTICE file are for informational purposes only and
          do not modify the License. You may add Your own attribution
          notices within Derivative Works that You distribute, alongside
          or as an addendum to the NOTICE text from the Work, provided
          that such additional attribution notices cannot be construed
          as modifying the License.

      You may add Your own copyright statement to Your modifications and
      may provide additional or different license terms and conditions
      for use, reproduction, or distribution of Your modifications, or
      for any such Derivative Works as a whole, provided Your use,
      reproduction, and distribution of the Work otherwise complies with
      the conditions stated in this License.

   5. Submission of Contributions. Unless You explicitly state otherwise,
      any Contribution intentionally submitted for inclusion in the Work
      by You to the Licensor shall be under the terms and conditions of
      this License, without any additional terms or conditions.
      Notwithstanding the above, nothing herein shall supersede or modify
      the terms of any separate license agreement you may have executed
      with Licensor regarding such Contributions.

   6. Trademarks. This License does not grant permission to use the trade
      names, trademarks, service marks, or product names of the Licensor,
      except as required for reasonable and customary use in describing the
      origin of the Work and reproducing the content of the NOTICE file.

   7. Disclaimer of Warranty. Unless required by applicable law or
      agreed to in writing, Licensor provides the Work (and each
      Contributor provides its Contributions) on an "AS IS" BASIS,
      WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or
      implied, including, without limitation, any warranties or conditions
      of TITLE, NON-INFRINGEMENT, MERCHANTABILITY, or FITNESS FOR A
      PARTICULAR PURPOSE. You are solely responsible for determining the
      appropriateness of using or redistributing the Work and assume any
      risks associated with Your exercise of permissions under this License.

   8. Limitation of Liability. In no event and under no legal theory,
      whether in tort (including negligence), contract, or otherwise,
      unless required by applicable law (such as deliberate and grossly
      negligent acts) or agreed to in writing, shall any Contributor be
      liable to You for damages, including any direct, indirect, special,
      incidental, or consequential damages of any character arising as a
      result of this License or out of the use or inability to use the
      Work (including but not limited to damages for loss of goodwill,
      work stoppage, computer failure or malfunction, or any and all
      other commercial damages or losses), even if such Contributor
      has been advised of the possibility of such damages.

   9. Accepting Warranty or Additional Liability. While redistributing
      the Work or Derivative Works thereof, You may choose to offer,
      and charge a fee for, acceptance of support, warranty, indemnity,
      or other liability obligations and/or rights consistent with this
      License. However, in accepting such obligations, You may act only
      on Your own behalf and on Your sole responsibility, not on behalf
      of any other Contributor, and only if You agree to indemnify,
      defend, and hold each Contributor harmless for any liability
      incurred by, or claims asserted against, such Contributor by reason
      of your accepting any such warranty or additional liability.

   END OF TERMS AND CONDITIONS

   APPENDIX: How to apply the Apache License to your work.

      To apply the Apache License to your work, attach the following
      boilerplate notice, with the fields enclosed by brackets "[]"
      replaced with your own identifying information. (Don't include
      the brackets!)  The text should be enclosed in the appropriate
      comment syntax for the file format. We also recommend that a
      file or class name and description of purpose be included on the
      same "printed page" as the copyright notice for easier
      identification within third-party archives.

   Copyright [yyyy] [name of copyright owner]

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License.
```

## The Android app's Rust core

The APK carries `libbobine_mobile.so`, Bobine's own Rust core (`crates/bobine-mobile`) built for
the phone, which links the crates it depends on, as the desktop binary does. Among them,
[UniFFI](https://github.com/mozilla/uniffi-rs) (Mozilla), the boundary between Kotlin and Rust
(`uniffi` 0.32.2, its scaffolding compiled into the library, its Kotlin bindings generated into
the app), is under the Mozilla Public License 2.0, whose files can be combined with the AGPL-3.0
(its section 3.3); its source is unchanged, at https://github.com/mozilla/uniffi-rs/tree/v0.32.2.
