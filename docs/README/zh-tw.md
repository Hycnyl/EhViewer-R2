**EhViewer R2** 是從 [EhViewer Revived v1.17.45](https://github.com/Hycnyl/EhViewer-Revived/tree/2f797282f7cfb7264680817422f2427073e3f42e) 獨立開發的 Android 閱讀器。[專案架構與維護交接（簡體中文）](../../HANDOVER.md)

安裝後的應用程式名稱為 **EhViewer**。R2 與 Revived 共用套件名稱，無法同時安裝。[FooIbar 版](https://github.com/FooIbar/EhViewer/releases)使用不同的套件名稱，可與 R2 共存。

<p align="center">
  <a href="/README.md">
  English
  </a>
  <span> | </span>
  <a href="/docs/README/zh-cn.md">
  简体中文
  </a>
  <span> | </span>
  <strong>正體中文</strong>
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
    <a href="#變更">
    變更
    </a>
    <span> | </span>
    <a href="#下載">
    下載
    </a>
    <span> | </span>
    <a href="#截圖">
    截圖
    </a>
    <span> | </span>
    <a href="#鳴謝">
    鳴謝
    </a>
    <span> | </span>
    <a href="#授權條款">
    授權條款
    </a>
  </h3>
</div>

# 變更

> 請注意，變更始終是與 FooIbar 1.14.6 版 EhViewer 相比較的。

## 新增

### 組合搜尋與收藏標籤

- 展開搜尋框即可開啟構建器，也可在「組合搜尋」側欄點「＋」。頂部可輸入關鍵字或貼上英文運算式。先選擇「必須包含全部」「至少包含一項」或「排除以下條件」，再加入標籤。「快速搜尋」會立即執行，「儲存組合」時可輸入名稱。
- 在畫廊詳情中長按標籤即可收藏，也可在「收藏標籤」分頁搜尋中英文詞庫。標籤收藏透過該分頁的獨立 JSON 匯入與匯出，搜尋組合隨一般資料庫備份移轉。 在側欄選取標籤後，可直接開啟構建器，也可立即搜尋包含所有選取標籤的畫廊。
- 點選已儲存的組合即可搜尋，更多選單可編輯、重新命名或複製運算式。編輯時也可「另存為新組合」。[E-Hentai 搜尋語法](https://ehwiki.org/wiki/Gallery_Searching)

### 匯出已快取頁面

- 入口： 畫廊詳情頁 → 右上角三點選單 →「匯出已快取頁面」。

- 功能：允許使用者在畫廊已被刪除、無法正常取得圖片等情況下，嘗試將本機仍然存在的快取圖片以個別圖片或 CBZ 形式匯出，並將畫廊加入原生下載管理清單。**始終建議以個別圖片形式匯出。**

### [實驗性] 清理閱讀快取

- 入口：設定 → 進階 → [實驗性] 清理閱讀快取。

- 功能：允許使用者主動刪除一定時間範圍內的快取資料。**根據 Coil 快取檔案的最後修改時間進行篩選，而不是根據使用者上次閱讀畫廊的時間。**

### 畫廊版本鏈

- 入口：畫廊詳情頁 → 封面右側資訊卡片 →「版本鏈」。

- 功能：以時間軸顯示最初版本、上層圖庫、正在查看及最新版本，可展開中間版本並點選標題開啟，查看各版本的發佈時間、頁數和大小。載入不完整時可查看原因並重試。

### 版本鏈詳情載入方式

- 入口：設定 → 進階 →「Version chain loading」。

- 功能：允許選擇預設的「GND first (recommended)」或「Parent Walk first」，分別優先從最初版本頁面取得版本清單，或逐級追溯上層圖庫，以載入並驗證中間版本。

## 調整

- 依畫廊清理的縮圖固定為三欄，圖片配額可顯示用量提示，長按標籤時可預覽操作內容。
- 閱讀快取可依自選日期與時間清理，也可在清單或縮圖檢視中長按畫廊後批次清理。選取選單支援全選、反選與取消選取。
- CBZ 在下載位置暫存，可在閱讀器仍開啟時重試。清理下載目錄前會再次核對歸屬。
- 下載清單和縮圖皆可長按多選，批次操作選單會保持展開。
- 一般下載打包為 CBZ 後，通過驗證才清理原圖。還原下載目錄後，清理時會保護已登記的目錄。

### 自訂閱讀快取大小

- 入口：設定 → 進階 → 閱讀快取大小 → 自訂。

- 功能：允許設定更大的快取大小，支援輸入小數。**輸入值無最大限制，但最小限制為5。**

### 下載清單點選行為統一

- 入口：不適用。

- 功能：現在在下載清單無論點選左側圖片還是右側標題，都會先進入畫廊。

### 壓縮檔下載連結處理

- 入口：不適用。

- 功能：現在點選下載壓縮檔後，遠端下載 URL 將作為網頁連結開啟，而不是 application/zip，以解決 Android 可能將下載位址交給音樂播放器、檔案管理員等不合適應用程式的問題。

### 排行介面互動最佳化

- 入口：不適用。

- 功能：在排行榜頁面中，右上角書籤圖示改為帶編號的清單圖示，與其用於切換榜單的功能更加契合。

### 畫廊資訊介面重新設計

- 入口：畫廊詳情頁 → 封面右側資訊卡片。

- 功能：將原有的逐行資訊清單改為概覽與基本資訊卡片，集中顯示標題、分類、語言、評分等資訊。點選標題、GID、Token 或連結可複製，點選上傳者可搜尋其畫廊，長按畫廊連結或上層圖庫連結可開啟。

### 新版本提示互動調整

- 入口：畫廊詳情頁 →「此圖庫有新版本可以使用。」提示。

- 功能：原有的版本選擇對話方塊改為底部彈出面板，以時間軸顯示目前畫廊與較新版本的標題、發佈時間、頁數和大小，標示正在查看及最新版本，點選版本卡片或標題即可開啟。

### 下載篩選入口與圖示最佳化

- 入口：下載清單 → 右上角漏斗圖示。

- 功能：將下載篩選從三點選單移至獨立入口，直接開啟依作者或標籤篩選的側邊面板；以雙向箭頭圖示切換篩選依據，並用下載圖示疊加齒輪表示預設下載標籤設定。

### 設定項目重新分類

- 入口：設定 → EH、主題、下載、隱私、進階及關於。

- 功能：將主題、介面語言、清單樣式及內容顯示等選項集中到獨立的「主題」分類，將桌面版網站選項移入 EH，並用分隔線重新組織各頁設定。純黑深色主題、縮圖列數等選項僅在適用模式下顯示。

### 畫廊詳情頁選單順序調整

- 入口：畫廊詳情頁 → 右上角三點選單。

- 功能：將在瀏覽器中開啟的入口移至選單末尾，使下載與匯出操作排列得更加集中。

### 畫廊資訊與閱讀設定邊緣效果調整

- 入口：畫廊詳情頁 → 封面右側資訊卡片；閱讀介面 → 設定。

- 功能：關閉畫廊資訊清單和閱讀設定分頁到達捲動邊緣時的拉伸效果，減少內容和控制項的形變。

## 其它

- 改善熊貓輪廓與調色滑桿，修正圖庫分享提示，調整閱讀器長按選單順序。
- 側邊欄熊貓支援無損縮放，可在「設定 → 主題」開啟主題配色。
- 精簡為四種配色風格，說明圖庫檢視設定範圍，改進下載按鈕與浮動選單。

- 統一主題色板，支援多個自訂顏色、刪除／還原預設與漸層調色。
- 新增圖示工具提示與主題配色選擇，恢復配額進度條動態主題色。

- 新增畫廊檢視切換，改善預警配色、設定及圖片資訊大螢幕佈局。

- 最佳化主題警示配色、壓縮檔卡片和圖片資訊尺寸示意。
- 新增閱讀器圖片資訊，最佳化配額顏色與壓縮包下載版面。
- 恢復 Baseline Profile 自動生成，最佳化互動動畫。

- 恢復 LibChecker 的 Kotlin 建置資訊識別。
- 改善 Android 16 啟動相容性。
- 最佳化壓縮檔下載餘額配置與大字型支援。
- 加強安裝套件交付完整性驗證。

- 應用程式套件名稱為 `moe.hycnyl.ehviewer`。

- 關於頁面：相關連結變更，指向目前的儲存庫。

# 下載

支援 Android 8.0（API 26）以上版本，目標版本為 Android 16（API 36）。R2 的安裝檔可在[發布頁面](https://github.com/Hycnyl/EhViewer-R2/releases)取得。無法確定裝置架構時，請選擇 universal 版。

**從 Revived 移轉**

Revived 僅從原儲存庫檢查更新。首次移轉請先備份，再手動安裝簽章相同且版本碼較高的 R2 正式版。

若顯示簽章驗證失敗，請對照同一版本的 `SHA256SUMS.txt` 檢查 APK 的 SHA-256。若不一致，請重新下載。

**從舊版 Hycnyl EhViewer 移轉**

Hycnyl EhViewer 1.17.9 可直接覆蓋安裝。1.17.8 及更早版本的 Android 13+ 使用者，請先升級到[舊儲存庫的 1.17.9](https://github.com/Hycnyl/EhViewer/releases/tag/v1.17.9)，再安裝 R2。Android 8–12 使用者須先匯出備份，再解除安裝舊版、安裝 R2 並匯入。解除安裝前，請將備份、下載與快取匯出檔案複製到應用程式私有目錄（如 Android/data/moe.hycnyl.ehviewer）之外，例如公共資料夾或電腦。解除安裝會刪除私有檔案。確認備份可用後再解除安裝，安裝後重新授權下載目錄並匯入備份。

<a href="https://github.com/Hycnyl/EhViewer-R2/releases">
<img alt="Get it on GitHub" src="https://github.com/Hycnyl/EhViewer-Art/blob/main/get-it-on-github.svg?raw=true" width="200px"/>
</a>

# 截圖

![screenshots-01](https://github.com/Hycnyl/EhViewer-Art/blob/main/Screenshot-01.png?raw=true)
![screenshots-02](https://github.com/Hycnyl/EhViewer-Art/blob/main/Screenshot-02.png?raw=true)

# 鳴謝

## 原始專案與開發者

- [FooIbar / EhViewer](https://codeberg.org/EhViewer/EhViewer) — Revived 的程式碼源自 FooIbar 1.14.6。感謝 FooIbar 和所有貢獻者的開發與維護。
- "Hippo Seven（seven332）/ EhViewer" (https://github.com/seven332/EhViewer)：EhViewer 的原始專案及作者，奠定了應用程式的基礎。
- "NekoInverter / EhViewer" (https://gitlab.com/NekoInverter/EhViewer)：EhViewer 的重要後續分支，為專案的持續開發和現代化作出了貢獻。
- Tarsin Norbin：EhViewer 後續開發與維護中的重要貢獻者。
- "EhViewer Overhauled" (https://github.com/EhViewer-NekoInverter/EhViewer-Overhauled)：EhViewer 現代化開發過程中的重要分支，推動了 Material Design 3 等技術與介面的應用。

## 其他專案與社群貢獻

- "Tachiyomi" (https://github.com/tachiyomiorg)：感謝 Tachiyomi 開源社群提供的閱讀器實作與相關程式碼。
- "EhTagTranslation" (https://github.com/EhTagTranslation/Database)：感謝專案維護者及翻譯貢獻者為中文標籤翻譯所付出的努力。
- "FooIbar / EhViewer-art" (https://github.com/FooIbar/EhViewer-art)：軟體圖示及「在 GitHub 取得」圖片的原始來源；副本存放於 [Hycnyl / EhViewer-Art](https://github.com/Hycnyl/EhViewer-Art)。
- EhViewer 的所有貢獻者：感謝歷代開發者、翻譯人員、問題回報者和社群成員的貢獻。

## 主要開源依賴

- "Android Open Source Project（AOSP）" (https://source.android.com/)、"AndroidX 與 Jetpack Compose" (https://developer.android.com/jetpack)
- "Kotlin 與 KotlinX" (https://kotlinlang.org/)
- "Arrow" (https://arrow-kt.io/)
- "Ktor" (https://ktor.io/)
- "OkHttp" (https://github.com/square/okhttp) 與 "Okio" (https://github.com/square/okio)
- "Coil" (https://coil-kt.github.io/coil/)
- "Compose Destinations" (https://github.com/raamcosta/compose-destinations)
- "Material Icons" (https://github.com/google/material-design-icons) 與 "MaterialKolor" (https://github.com/jordond/materialkolor)
- "Telephoto" (https://github.com/saket/telephoto)
- "moko-resources" (https://github.com/icerockdev/moko-resources)
- "AboutLibraries" (https://github.com/mikepenz/AboutLibraries)
- "libarchive" (https://github.com/libarchive/libarchive)
- "libwebp" (https://github.com/webmproject/libwebp)
- "Nettle" (https://www.lysator.liu.se/~nisse/nettle/) 與 "XZ Utils" (https://github.com/tukaani-project/xz)
- "Rust" (https://www.rust-lang.org/) 與 "Corrosion" (https://github.com/corrosion-rs/corrosion)

以上僅列出部分主要專案，並非完整依賴清單。各元件的著作權、授權條款及其他相關聲明，請以專案原始碼、"LICENSE"、"NOTICE" 和應用程式內的開源授權資訊為準。

再次感謝所有讓 EhViewer 得以誕生、延續與發展的貢獻者。

# 授權條款

    Copyright 2014-2019 Hippo Seven
    Copyright 2020-2022 NekoInverter
    Copyright 2022-2023 Tarsin Norbin
    Copyright 2023-2024 Foolbar

    EhViewer is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.

    EhViewer is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.

    You should have received a copy of the GNU General Public License along with EhViewer. If not, see <https://www.gnu.org/licenses/>.
