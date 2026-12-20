**EhViewer R2** は [EhViewer Revived v1.17.45](https://github.com/Hycnyl/EhViewer-Revived/tree/2f797282f7cfb7264680817422f2427073e3f42e) から派生し、独立して開発されている Android 向けリーダーです。[構成と保守の引き継ぎ資料（簡体字中国語）](../../HANDOVER.md)

アプリ名は **EhViewer** です。R2 と Revived はパッケージ名が同じため、同時にインストールできません。パッケージ名が異なる [FooIbar 版](https://github.com/FooIbar/EhViewer/releases)とは併用できます。

<p align="center">
  <a href="/README.md">
  English
  </a>
  <span> | </span>
  <a href="/docs/README/zh-cn.md">
  简体中文
  </a>
  <span> | </span>
  <a href="/docs/README/zh-tw.md">
  正體中文
  </a>
  <span> | </span>
  <strong>日本語</strong>
</p>

<h1 align="center">
  <img src="https://github.com/Hycnyl/EhViewer-Art/blob/main/launcher_icon-web.svg?raw=true" width="200" alt="EhViewer">
  <br>EhViewer R2<br>
</h1>

<div align="center">
  <h3>
    <a href="#変更点">
    変更点
    </a>
    <span> | </span>
    <a href="#ダウンロード">
    ダウンロード
    </a>
    <span> | </span>
    <a href="#スクリーンショット">
    スクリーンショット
    </a>
    <span> | </span>
    <a href="#謝辞">
    謝辞
    </a>
    <span> | </span>
    <a href="#ライセンス">
    ライセンス
    </a>
  </h3>
</div>

# 変更点

> 変更点は常に FooIbar 版 EhViewer 1.14.6 と比較したものであることにご注意ください。

## 追加

### 組み合わせ検索とお気に入りタグ

- 検索欄を開くか、「組み合わせ検索」サイドパネルの「＋」から検索条件を組み立てられます。上部でキーワードを入力するか、英語の検索式を貼り付けます。グループを選んでタグを追加し、「すぐに検索」で実行するか、名前を付けて保存できます。
- ギャラリー詳細でタグを長押しするか、「お気に入りタグ」タブで辞書を検索して追加できます。お気に入りタグは同じタブで JSON のインポートとエクスポートに対応し、保存した検索は通常のデータベースバックアップに含まれます。 サイドパネルでタグを選ぶと、一覧を開いたまま条件を編集したり、選んだタグをすべて含むギャラリーをすぐに検索したりできます。
- 保存した組み合わせをタップすると検索します。メニューから条件の編集、名前の変更、検索式のコピーができます。編集画面では別の組み合わせとして保存できます。[E-Hentai の検索式](https://ehwiki.org/wiki/Gallery_Searching)

### キャッシュ済みページのエクスポート

- 場所：ギャラリー詳細ページ → 右上の三点メニュー →「キャッシュ済みページのエクスポート」。

- 機能：ギャラリーが削除された、画像を正常に取得できないなどの場合に、端末内に残っているキャッシュ画像を個別の画像または CBZ としてエクスポートし、ギャラリーを標準のダウンロード管理一覧に追加することを試みられます。**常に個別の画像としてエクスポートすることをおすすめします。**

### [実験的] 閲覧キャッシュを削除

- 場所：設定 → その他の設定 → [実験的] 閲覧キャッシュを削除。

- 機能：一定の期間内のキャッシュデータをユーザーが手動で削除できます。**ギャラリーを最後に閲覧した日時ではなく、Coil のキャッシュファイルの最終更新日時に基づいて絞り込みます。**

### ギャラリーのバージョン履歴

- 場所：ギャラリー詳細ページ → 表紙の右側にある情報カード →「バージョン履歴」。

- 機能：最初のバージョン、親ギャラリー、表示中のバージョン、最新のバージョンをタイムラインで表示します。中間バージョンを展開して各バージョンの投稿日時、ページ数、サイズを確認でき、タイトルをタップするとそのギャラリーを開けます。読み込みが不完全な場合は、原因の確認と再試行ができます。

### バージョン履歴の読み込み方法

- 場所：設定 → その他の設定 →「Version chain loading」。

- 機能：既定の「GND first (recommended)」または「Parent Walk first」を選択できます。前者は最初のバージョンのページにあるバージョン一覧の取得を、後者は親ギャラリーを一段ずつたどる処理を優先し、中間バージョンを読み込んで関係を検証します。

## 調整

- ギャラリー別のキャッシュ削除は表紙を3列で表示し、画像利用枠のヒントとタグ操作のプレビューを追加しました。
- 閲覧キャッシュは指定日時より前の分を削除できるほか、一覧や表紙表示でギャラリーを長押しして一括削除できます。選択メニューでは、すべて選択、選択の反転、選択解除ができます。
- CBZ は指定した保存先に一時保存され、ビューアを開いたまま再試行できます。フォルダー削除前に所属を再確認します。
- ダウンロード一覧とサムネイルのどちらでも、長押しで複数選択と一括操作ができます。
- ダウンロードした画像は CBZ の検証後に削除します。復元したダウンロード先は不要フォルダーの削除対象から除外します。

### 閲覧キャッシュ容量のカスタム設定

- 場所：設定 → その他の設定 → 閲覧キャッシュ容量 → カスタム。

- 機能：より大きなキャッシュ容量を設定でき、小数の入力にも対応しています。**入力値に上限はありませんが、下限は5です。**

### ダウンロード一覧のタップ動作を統一

- 場所：該当なし。

- 機能：ダウンロード一覧で左側の画像と右側のタイトルのどちらをタップしても、まずギャラリーを開くようになりました。

### アーカイブのダウンロードリンクの処理

- 場所：該当なし。

- 機能：アーカイブのダウンロードをタップすると、リモートのダウンロード URL を application/zip ではなくウェブリンクとして開くようになりました。これにより、Android がダウンロード先の URL を音楽プレーヤーやファイルマネージャーなどの不適切なアプリに渡してしまう問題を解消します。

### ランキング画面の操作を改善

- 場所：該当なし。

- 機能：ランキングページの右上にあるブックマークアイコンを、ランキングの切り替えという役割により適した番号付きリストのアイコンに変更しました。

### ギャラリー情報画面の再設計

- 場所：ギャラリー詳細ページ → 表紙の右側にある情報カード。

- 機能：従来の行ごとの情報一覧を概要と基本情報のカードに変更し、タイトル、カテゴリ、言語、評価などをまとめて表示します。タイトル、GID、Token、リンクはタップしてコピーでき、アップロード者をタップするとその人のギャラリーを検索できます。ギャラリーや親ギャラリーのリンクは長押しで開けます。

### 新しいバージョンの通知操作を調整

- 場所：ギャラリー詳細ページ →「このギャラリーの新しいバージョンが利用可能です。」の通知。

- 機能：従来のバージョン選択ダイアログを下部から開くパネルに変更し、現在のギャラリーと新しいバージョンのタイトル、投稿日時、ページ数、サイズをタイムラインで表示します。表示中と最新のバージョンを明示し、バージョンカードまたはタイトルをタップするとそのギャラリーを開けます。

### ダウンロードの絞り込みへのアクセスとアイコンを改善

- 場所：ダウンロード一覧 → 右上の漏斗アイコン。

- 機能：絞り込みを三点メニューから独立したボタンに移し、アーティストやラベルで絞り込むサイドパネルを直接開けるようにしました。左右の矢印アイコンで絞り込み条件を切り替え、歯車付きのダウンロードアイコンで既定のダウンロードラベル設定を示します。

### 設定項目の分類を整理

- 場所：設定 → EH、テーマ、ダウンロード、プライバシー、その他の設定、このアプリについて。

- 機能：テーマ、アプリの言語、一覧の表示形式、コンテンツの表示などを独立した「テーマ」にまとめ、「デスクトップサイト」を EH に移し、区切り線で各設定ページを整理しました。ブラックダークテーマやサムネイルのカラム数などは、該当するモードでのみ表示されます。

### ギャラリー詳細ページのメニュー順序を調整

- 場所：ギャラリー詳細ページ → 右上の三点メニュー。

- 機能：ブラウザーで開く項目をメニューの末尾に移し、ダウンロードとエクスポートの操作をまとめて配置しました。

### ギャラリー情報と閲覧設定の端での効果を調整

- 場所：ギャラリー詳細ページ → 表紙の右側にある情報カード；閲覧画面 → 設定。

- 機能：ギャラリー情報一覧と閲覧設定のページ切り替えで、端までスクロールした際の引き伸ばし効果を無効にし、内容や操作部品の変形を抑えました。

## その他

- パンダの輪郭とカラースライダーを調整し、ギャラリーの共有ツールチップと閲覧ページの長押しメニューを改善しました。
- サイドバーのパンダをベクター化し、「設定 → テーマ」でテーマカラーに切り替えられるようにしました。
- テーマを4種類に整理し、ギャラリー表示設定の適用範囲、ダウンロードボタンとフローティングメニューの操作を改善。

- テーマパレットを統合し、複数のカスタム色、プリセットの削除・復元、グラデーション調整に対応。
- アイコンのツールチップとテーマ配色の選択を追加し、割当バーをテーマカラーに復元。

- ギャラリー表示の切り替えを追加し、警告色・設定・画像情報の大画面表示を改善。

- 警告色をテーマに調和させ、アーカイブカードと画像寸法表示を改善。
- リーダーに画像情報を追加し、画像制限の色とアーカイブのレイアウトを改善。
- Baseline Profile の自動生成を復元し、操作アニメーションを改善。

- LibChecker で Kotlin のビルド情報を識別できるよう修正。
- Android 16 の起動互換性を改善。
- アーカイブダウンロードの残高表示と大きな文字のレイアウトを改善。
- APK 配布時の整合性確認を強化。

- パッケージ名は `moe.hycnyl.ehviewer` です。

- アプリ情報ページ：関連リンクを変更し、このリポジトリを参照するようにしました。

# ダウンロード

Android 8.0（API 26）以降に対応し、ターゲットは Android 16（API 36）です。R2 の APK は[リリース一覧](https://github.com/Hycnyl/EhViewer-R2/releases)で配布します。端末の ABI が分からない場合は universal 版を選んでください。

**Revived からの移行**

バックアップを取ってから、同じ証明書で署名され、バージョンコードが大きい R2 正式版を上書きインストールしてください。Revived は元のリポジトリで更新を確認するため、初回のみ手動での移行が必要です。

署名検証に失敗した場合は、APK の SHA-256 を同じリリースの `SHA256SUMS.txt` と照合してください。一致しない場合は再ダウンロードしてください。

**旧 Hycnyl 版からの移行**

Hycnyl EhViewer 1.17.9 は直接更新できます。1.17.8 以前を Android 13 以降で使っている場合は、まず[旧リポジトリの 1.17.9](https://github.com/Hycnyl/EhViewer/releases/tag/v1.17.9) に更新してから R2 をインストールしてください。Android 8–12 では、データをエクスポートし、旧版をアンインストールしてから R2 をインストールし、バックアップをインポートしてください。アンインストール前に、バックアップ、ダウンロード済みファイル、書き出したキャッシュページをアプリ専用ディレクトリ（Android/data/moe.hycnyl.ehviewer を含む）の外側、例えば共有フォルダや PC にコピーしてください。専用ファイルはアンインストール時に削除されます。バックアップを確認し、インストール後にダウンロード先のアクセス権を再設定してインポートしてください。

<a href="https://github.com/Hycnyl/EhViewer-R2/releases">
<img alt="Get it on GitHub" src="https://github.com/Hycnyl/EhViewer-Art/blob/main/get-it-on-github.svg?raw=true" width="200px"/>
</a>

# スクリーンショット

![screenshots-01](https://github.com/Hycnyl/EhViewer-Art/blob/main/Screenshot-01.png?raw=true)
![screenshots-02](https://github.com/Hycnyl/EhViewer-Art/blob/main/Screenshot-02.png?raw=true)

# 謝辞

## 元のプロジェクトと開発者

- [FooIbar / EhViewer](https://codeberg.org/EhViewer/EhViewer) — Revived は FooIbar 版 1.14.6 を基にしています。FooIbar とすべての貢献者に感謝します。
- "Hippo Seven（seven332）/ EhViewer" (https://github.com/seven332/EhViewer)：EhViewer の元のプロジェクトと作者であり、アプリの基礎を築きました。
- "NekoInverter / EhViewer" (https://gitlab.com/NekoInverter/EhViewer)：EhViewer の重要な後継フォークであり、プロジェクトの継続的な開発と近代化に貢献しました。
- Tarsin Norbin：EhViewer のその後の開発と保守における重要な貢献者です。
- "EhViewer Overhauled" (https://github.com/EhViewer-NekoInverter/EhViewer-Overhauled)：EhViewer の近代化を進めるうえで重要なフォークであり、Material Design 3 などの技術やインターフェースの採用を推進しました。

## その他のプロジェクトとコミュニティの貢献

- "Tachiyomi" (https://github.com/tachiyomiorg)：リーダーの実装と関連コードを提供してくださった Tachiyomi のオープンソースコミュニティに感謝します。
- "EhTagTranslation" (https://github.com/EhTagTranslation/Database)：中国語のタグ翻訳に尽力してくださったプロジェクトのメンテナーと翻訳の貢献者に感謝します。
- "FooIbar / EhViewer-art" (https://github.com/FooIbar/EhViewer-art)：アプリアイコンと「Get it on GitHub」画像の元の提供元です。コピーは [Hycnyl / EhViewer-Art](https://github.com/Hycnyl/EhViewer-Art) に保存しています。
- EhViewer のすべての貢献者：歴代の開発者、翻訳者、問題の報告者、コミュニティメンバーの貢献に感謝します。

## 主なオープンソースの依存関係

- "Android Open Source Project（AOSP）" (https://source.android.com/)、"AndroidX と Jetpack Compose" (https://developer.android.com/jetpack)
- "Kotlin と KotlinX" (https://kotlinlang.org/)
- "Arrow" (https://arrow-kt.io/)
- "Ktor" (https://ktor.io/)
- "OkHttp" (https://github.com/square/okhttp) と "Okio" (https://github.com/square/okio)
- "Coil" (https://coil-kt.github.io/coil/)
- "Compose Destinations" (https://github.com/raamcosta/compose-destinations)
- "Material Icons" (https://github.com/google/material-design-icons) と "MaterialKolor" (https://github.com/jordond/materialkolor)
- "Telephoto" (https://github.com/saket/telephoto)
- "moko-resources" (https://github.com/icerockdev/moko-resources)
- "AboutLibraries" (https://github.com/mikepenz/AboutLibraries)
- "libarchive" (https://github.com/libarchive/libarchive)
- "libwebp" (https://github.com/webmproject/libwebp)
- "Nettle" (https://www.lysator.liu.se/~nisse/nettle/) と "XZ Utils" (https://github.com/tukaani-project/xz)
- "Rust" (https://www.rust-lang.org/) と "Corrosion" (https://github.com/corrosion-rs/corrosion)

上記は主なプロジェクトの一部であり、依存関係の完全な一覧ではありません。各コンポーネントの著作権、ライセンス、その他の関連する声明については、プロジェクトのソースコード、"LICENSE"、"NOTICE"、およびアプリ内のオープンソースライセンス情報をご確認ください。

EhViewer の誕生、継続、発展を支えてくださったすべての貢献者に、改めて感謝します。

# ライセンス

    Copyright 2014-2019 Hippo Seven
    Copyright 2020-2022 NekoInverter
    Copyright 2022-2023 Tarsin Norbin
    Copyright 2023-2024 Foolbar

    EhViewer is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version.

    EhViewer is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.

    You should have received a copy of the GNU General Public License along with EhViewer. If not, see <https://www.gnu.org/licenses/>.
