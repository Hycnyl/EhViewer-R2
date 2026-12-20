**EhViewer R2** is an independently maintained Android reader based on [EhViewer Revived v1.17.45](https://github.com/Hycnyl/EhViewer-Revived/tree/2f797282f7cfb7264680817422f2427073e3f42e). [Architecture and maintenance guide (中文)](HANDOVER.md)

The installed app is called **EhViewer**. R2 shares its application ID with Revived, so they occupy the same installation slot. The [FooIbar build](https://github.com/FooIbar/EhViewer/releases) uses a different ID and can be installed alongside R2.

<p align="center">
  <strong>English</strong>
  <span> | </span>
  <a href="/docs/README/zh-cn.md">
  简体中文
  </a>
  <span> | </span>
  <a href="/docs/README/zh-tw.md">
  正體中文
  </a>
  <span> | </span>
  <a href="/docs/README/ja.md">
  日本語
  </a>
</p>

<h1 align="center">
  <img src="https://github.com/Hycnyl/EhViewer-Art/blob/main/launcher_icon-web.svg?raw=true" width="200" alt="EhViewer">
  <br>EhViewer R2<br>
</h1>

<div align="center">
  <h3>
    <a href="#changes">
    Changes
    </a>
    <span> | </span>
    <a href="#download">
    Download
    </a>
    <span> | </span>
    <a href="#screenshots">
    Screenshots
    </a>
    <span> | </span>
    <a href="#acknowledgments">
    Acknowledgments
    </a>
    <span> | </span>
    <a href="#license">
    License
    </a>
  </h3>
</div>

# Changes

> Please note that all changes are relative to FooIbar’s EhViewer 1.14.6.

## Added

### Combined search and favorite tags

- Tap the search bar to reveal **Build a search**, or use **+** in the **Combined search** side panel. Enter keywords or paste an English search expression at the top. Choose **Match all**, **Match any**, or **Exclude these** to add tags. **Search now** runs the draft. **Save combination** asks for a name.
- Long-press a tag in gallery details to favorite it, or look it up in the **Favorite tags** tab. That tab has its own JSON import and export. Saved searches travel with the regular database backup. Select tags in the side panel to open the builder in place or search for all selected tags immediately.
- Tap a saved search to run it. Its menu lets you edit the conditions, rename the combination, or copy its expression. The editor also offers **Save as new**. [E-Hentai search syntax](https://ehwiki.org/wiki/Gallery_Searching)

### Export cached pages

- Location: Gallery details → Three-dot menu in the upper right → “Export cached pages”.

- Function: When a gallery has been deleted, images cannot be retrieved normally, or similar situations occur, users can try to export cached images that still exist locally as individual images or a CBZ archive and add the gallery to the built-in download manager. **Exporting as individual images is always recommended.**

### [Experimental] Clear reading cache

- Location: Settings → Advanced → [Experimental] Clear reading cache.

- Function: Allows users to manually delete cached data within a specified time range. **Filtering is based on the last modification time of Coil cache files, rather than when the user last read the gallery.**

### Gallery version history

- Location: Gallery details → Information card to the right of the cover → “Version history”.

- Function: Displays the first version, parent gallery, currently viewed version, and latest version on a timeline. Users can show intermediate versions, tap a title to open that gallery, and view each version’s posting time, page count, and size. If loading is incomplete, users can inspect the cause and retry.

### Version chain loading

- Location: Settings → Advanced → “Version chain loading”.

- Function: Allows users to choose between the default “GND first (recommended)” and “Parent Walk first”. These prioritize retrieving the version list from the first version’s page or tracing parent galleries step by step, respectively, to load and verify intermediate versions.

## Adjusted

- Reading-cache covers use three columns. The image quota dialog offers an optional usage tip, and tag actions preview the text they use.
- Clear reading cache before a chosen date and time, or long-press galleries to batch clear them in the list or cover grid. The selection menu can select all, invert, or clear the selection.
- CBZ downloads stage on the chosen storage and can restart while the reader is open. Folder cleanup checks ownership again before deletion.
- Long-press a download in either view to select it and open batch actions.
- Completed CBZ archives are verified before loose pages are removed. Restored download directories are protected during cleanup.

### Custom reading cache size

- Location: Settings → Advanced → Reading cache size → Custom.

- Function: Allows larger cache sizes and accepts decimal values. **There is no maximum input value, but the minimum is 5.**

### Consistent tap behavior in the download list

- Location: Not applicable.

- Function: Tapping either the image on the left or the title on the right in the download list now opens the gallery first.

### Archive download link handling

- Location: Not applicable.

- Function: When an archive download is tapped, the remote download URL now opens as a web link rather than application/zip, resolving the issue where Android might pass the download URL to an unsuitable app such as a music player or file manager.

### Improved interactions on the ranking page

- Location: Not applicable.

- Function: On the ranking page, the bookmark icon in the upper right has been replaced with a numbered list icon, which better matches its function of switching between rankings.

### Redesigned gallery information panel

- Location: Gallery details → Information card to the right of the cover.

- Function: Replaces the previous row-by-row list with overview and basic information cards, bringing together titles, category, language, rating, and other information. Tap a title, GID, Token, or link to copy it; tap the uploader to search their galleries; long-press the gallery or parent gallery link to open it.

### Updated newer-version prompt

- Location: Gallery details → “There are newer versions of this gallery available.” prompt.

- Function: Replaces the version selection dialog with a bottom sheet showing the current gallery and newer versions on a timeline, including titles, posting times, page counts, and sizes. The currently viewed and latest versions are marked, and tapping a version card or title opens that gallery.

### Improved download filter access and icons

- Location: Download list → Funnel icon in the upper right.

- Function: Moves download filters out of the three-dot menu into a dedicated button that opens the side panel for filtering by artist or label. A two-way arrow icon switches the filter basis, while a download icon with a gear represents the default download label setting.

### Reorganized settings

- Location: Settings → EH, Theme, Download, Privacy, Advanced, and About.

- Function: Groups theme, app language, list appearance, and content display options under a separate “Theme” category, moves “Desktop site” to EH, and adds dividers to organize settings pages. Options such as the black dark theme and thumbnail column count appear only in the applicable modes.

### Reordered gallery details menu

- Location: Gallery details → Three-dot menu in the upper right.

- Function: Moves the browser-opening action to the end of the menu, keeping download and export actions closer together.

### Adjusted edge effects in gallery information and reader settings

- Location: Gallery details → Information card to the right of the cover; Reader → Settings.

- Function: Disables the stretch effect at the ends of the gallery information list and reader settings pager, reducing distortion of content and controls.

## Other

- Refined the panda outline and color picker, fixed the gallery share tooltip, and reordered reader page actions.
- The sidebar panda now scales to any resolution. Enable theme colors in Settings → Theme.
- Four theme styles, clearer gallery view settings, and improved gallery download and floating menu controls.

- Unified theme palette, multiple custom colors, and gradient color sliders.
- Add native icon tooltips and selectable theme palettes; restore theme-colored quota progress.

- Add gallery view toggles and refine warning colors, settings and adaptive image information.

- Harmonize quota warnings and redesign archive cards and image information.
- Add reader image information and improve quota colors and archive download layout.
- Restore automatic Baseline Profiles and improve interaction motion.

- Restore Kotlin build metadata recognition in LibChecker.
- Improve Android 16 startup compatibility.
- Align archive download balances and adapt large-text layouts.
- Strengthen APK delivery integrity checks.

- The application ID is `moe.hycnyl.ehviewer`.

- About page: Relevant links now point to this repository.

# Download

R2 targets Android 16 (API 36) and supports Android 8.0 (API 26) and later. The [Releases page](https://github.com/Hycnyl/EhViewer-R2/releases) lists published R2 builds. Choose the universal APK if you are unsure which ABI to use.

**Updating from Revived**

Install a newer R2 release signed with the same certificate over the existing app. Keep a backup before switching. Revived checks its own release feed, so the first switch to R2 requires a manual install.

If signature verification fails, compare the APK SHA-256 with `SHA256SUMS.txt` from the same release. Download the APK again if the hashes differ.

**Migrating from the original Hycnyl branch**

Hycnyl EhViewer 1.17.9 can be updated directly. For 1.17.8 or earlier on Android 13+, first update to [1.17.9 in the old repository](https://github.com/Hycnyl/EhViewer/releases/tag/v1.17.9), then install R2. On Android 8–12, export your data first, uninstall the old app, then install R2 and import your backup. Before uninstalling, copy your backup, downloads and exported cached pages outside the app’s private directories (including Android/data/moe.hycnyl.ehviewer), such as to a public folder or computer. Uninstalling deletes private files. Verify your backup before uninstalling. After installing, grant access to the download folder and import the backup.

<a href="https://github.com/Hycnyl/EhViewer-R2/releases">
<img alt="Get it on GitHub" src="https://github.com/Hycnyl/EhViewer-Art/blob/main/get-it-on-github.svg?raw=true" width="200px"/>
</a>

# Screenshots

![screenshots-01](https://github.com/Hycnyl/EhViewer-Art/blob/main/Screenshot-01.png?raw=true)
![screenshots-02](https://github.com/Hycnyl/EhViewer-Art/blob/main/Screenshot-02.png?raw=true)

# Acknowledgments

## Original Projects and Developers

- [FooIbar / EhViewer](https://codeberg.org/EhViewer/EhViewer) — The Revived codebase derives from FooIbar’s 1.14.6 release. Thanks to FooIbar and its contributors.
- "Hippo Seven (seven332) / EhViewer" (https://github.com/seven332/EhViewer): The original EhViewer project and its author, who laid the foundation for the app.
- "NekoInverter / EhViewer" (https://gitlab.com/NekoInverter/EhViewer): An important subsequent fork of EhViewer that contributed to the project’s continued development and modernization.
- Tarsin Norbin: An important contributor to EhViewer’s subsequent development and maintenance.
- "EhViewer Overhauled" (https://github.com/EhViewer-NekoInverter/EhViewer-Overhauled): An important fork in EhViewer’s modernization that advanced the adoption of technologies and interfaces such as Material Design 3.

## Other Projects and Community Contributions

- "Tachiyomi" (https://github.com/tachiyomiorg): Thanks to the Tachiyomi open-source community for the reader implementation and related code.
- "EhTagTranslation" (https://github.com/EhTagTranslation/Database): Thanks to the project maintainers and translation contributors for their efforts in translating tags into Chinese.
- "FooIbar / EhViewer-art" (https://github.com/FooIbar/EhViewer-art): Original source of the app icon and “Get it on GitHub” image; copies are hosted in [Hycnyl / EhViewer-Art](https://github.com/Hycnyl/EhViewer-Art).
- All EhViewer contributors: Thanks to developers, translators, issue reporters, and community members throughout the project’s history for their contributions.

## Main Open-Source Dependencies

- "Android Open Source Project (AOSP)" (https://source.android.com/), "AndroidX and Jetpack Compose" (https://developer.android.com/jetpack)
- "Kotlin and KotlinX" (https://kotlinlang.org/)
- "Arrow" (https://arrow-kt.io/)
- "Ktor" (https://ktor.io/)
- "OkHttp" (https://github.com/square/okhttp) and "Okio" (https://github.com/square/okio)
- "Coil" (https://coil-kt.github.io/coil/)
- "Compose Destinations" (https://github.com/raamcosta/compose-destinations)
- "Material Icons" (https://github.com/google/material-design-icons) and "MaterialKolor" (https://github.com/jordond/materialkolor)
- "Telephoto" (https://github.com/saket/telephoto)
- "moko-resources" (https://github.com/icerockdev/moko-resources)
- "AboutLibraries" (https://github.com/mikepenz/AboutLibraries)
- "libarchive" (https://github.com/libarchive/libarchive)
- "libwebp" (https://github.com/webmproject/libwebp)
- "Nettle" (https://www.lysator.liu.se/~nisse/nettle/) and "XZ Utils" (https://github.com/tukaani-project/xz)
- "Rust" (https://www.rust-lang.org/) and "Corrosion" (https://github.com/corrosion-rs/corrosion)

Only some of the main projects are listed above; this is not a complete list of dependencies. For each component’s copyright, license, and other relevant notices, please refer to the project’s source code, "LICENSE", "NOTICE", and the open-source license information in the app.

Thanks again to everyone whose contributions have made EhViewer’s creation, continuation, and development possible.

# License

    Copyright 2014-2019 Hippo Seven
    Copyright 2020-2022 NekoInverter
    Copyright 2022-2023 Tarsin Norbin
    Copyright 2023-2024 Foolbar

    EhViewer is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.

    EhViewer is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.

    You should have received a copy of the GNU General Public License along with EhViewer. If not, see <https://www.gnu.org/licenses/>.
