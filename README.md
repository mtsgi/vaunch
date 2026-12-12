# Vaunch

Vaunch は Vue 3.6 Pure Vapor + Pure CSS + Capacitor（Android）で構成したミニマルな Android ホームランチャーです。
テキストと余白を主役とした日常利用向けのミニマル UI、通常アプリおよび Chromium WebAPK の列挙・起動・生メタデータ閲覧、ならびにホーム復帰時の再初期化診断基盤と起動パフォーマンス最適化を備えています。

- Application ID: `com.mtsgi.vaunch`
- アプリ名: `Vaunch`
- 対象 Issue: [#1](https://github.com/mtsgi/vaunch/issues/1), [#2](https://github.com/mtsgi/vaunch/issues/2), [#3](https://github.com/mtsgi/vaunch/issues/3), [#4](https://github.com/mtsgi/vaunch/issues/4), [#7](https://github.com/mtsgi/vaunch/issues/7)

## 採用バージョンと構成

| カテゴリ           | ツール / パッケージ                                       | 固定バージョン                                   | 備考                                                                                     |
| :----------------- | :-------------------------------------------------------- | :----------------------------------------------- | :--------------------------------------------------------------------------------------- |
| UI フレームワーク  | `vue`                                                     | `3.6.0-rc.16`                                    | Pure Vapor (`createVaporApp()`, `<script setup lang="ts" vapor>`)                        |
| 言語（Web）        | `typescript`                                              | `7.0.2`                                          | `strict: true`                                                                           |
| スタイリング       | Pure CSS                                                  | —                                                | CSS Custom Properties + `prefers-color-scheme` + CSS Grid/Flexbox（UI ライブラリ不使用） |
| 統合ツールチェーン | `vite-plus` (`vp`)                                        | `1.8.0`                                          | Vite 8.3.8 / Rolldown / Vitest 5.1.1 / Oxlint / Oxfmt                                    |
| Vue ツールチェーン | `@vizejs/vite-plugin` (`vize`)                            | `0.797.0`                                        | `@vizejs/vite-plugin/vite-plus` 経由で Vapor コンパイル・lint・型チェック・format        |
| パッケージ管理     | `npm`                                                     | Node 22 / npm 12                                 | `package-lock.json` をコミット                                                           |
| ネイティブブリッジ | `@capacitor/core`, `@capacitor/cli`, `@capacitor/android` | `8.6.2`                                          | Android のみ、ローカルバンドル (`webDir: 'dist'`)                                        |
| アプリ状態監視     | `@capacitor/app`                                          | `8.1.2`                                          | 復帰時 (`appStateChange`) の HOME 状態再取得・時計同期                                   |
| Android ビルド     | Gradle Wrapper / AGP / Kotlin                             | Gradle `8.14.3` / AGP `8.13.0` / Kotlin `2.2.21` | JDK 21 / `minSdk 24` / `compileSdk 36` / `targetSdk 36`                                  |
| CI                 | GitHub Actions (`voidzero-dev/setup-vp`)                  | `v1.22.0`                                        | PR / push / 手動実行で Debug APK を artifact 保存                                        |

### 画面構成と基本操作（Issue #3 / #4 / #7）

- **ホーム画面 (`HomeScreen`)**: 左揃えの大きな横並び時計（秒なし・分単位更新・バックグラウンド抑制）と曜日付き日付、お気に入り一覧（見出しなし・0 件時は非表示・配置は上寄り／中央／下寄りから設定可能・初期値下寄り、多数登録時は先頭見切れのない安全スクロール＋上スワイプ共存）、右上の歯車ボタン（設定）、下部中央の全アプリボタン。空白領域の上スワイプでアプリドロワー、空白領域の長押しで設定を開きます。600 CSS px 以上では時計・日付とお気に入りを 2 カラム横並びで配置します。ホームのお気に入りアイコンは最優先で非同期取得します。
- **全画面アプリドロワー (`AppsScreen`)**: 下から CSS `transform` でスライド表示（`prefers-reduced-motion` 対応）。ヘッダーはアプリ件数と閉じるボタンのみ、下部に検索欄を固定配置。通常時は `A〜Z`・`日本語`・`その他` のグループ分け（600 CSS px 以上はグループ内 2 列・行優先）、検索中は見出しを省略し `完全一致 > 前方一致 > 部分一致 > パッケージ名一致` でランク付けして先頭候補を強調表示します。`Enter` で先頭候補を起動（空クエリ・0 件・日本語 IME 変換確定中は起動しない）。起動成功時はホーム画面へ戻して検索状態をリセットし、起動失敗時はエラー表示＋一覧再取得で復旧します。ドロワーが実際に開いている間のみ `IntersectionObserver`（`rootMargin: 240px 0px`）で可視行・近傍行のアイコンをマイクロバッチ遅延取得します。
- **長押し操作シート (`AppActionSheet`)・生メタデータ閲覧画面 (`AppMetadataScreen`)**: アプリ行の長押し（またはキーボード `Shift+F10` / TalkBack 代替導線）で下部操作シートを開き、「お気に入りに追加／解除」（タップで即時反映＋シート自動閉じ・ドロワー状態維持）、Android 標準のアプリ情報画面（`LauncherApps.startAppDetailsActivity`）、Vaunch 独自の生メタデータ閲覧画面を実行できます。操作シート・メタデータ画面でも共通のアイコン表示（`32px`）を利用します。生メタデータ閲覧画面では通常アプリ・WebAPK 双方の基本情報、`PackageManager.GET_META_DATA` のキー・型・値、WebAPK 情報（`startUrl`/`scope`/`themeColor`）、および「取得成功（0 件）」「取得不可」「取得失敗」を区別して表示します。
- **設定画面 (`SettingsScreen`)・お気に入り管理画面 (`FavoritesSettingsScreen`)**: 実装済みのカテゴリ（`ホーム画面`、`ランチャー`、`開発・診断`、`Vaunch について`）を Vaunch 独自のミニマルデザインで提供します。`ホーム画面` ではお気に入り配置の 3 択切替と専用子画面「お気に入りの管理」（上へ／下へボタンによる並べ替え・即時解除・利用不可アプリの表示）を提供し、共通のバージョン付き設定永続化基盤（Android `SharedPreferences` 正本＋`localStorage` 初回描画ミラー、初期読込前操作キュー再適用、未来スキーマ保護、保存失敗時の再試行／復元）で端末内保存します。`開発・診断` ではアプリ一覧の手動更新に加え、「アイコンキャッシュをクリア」およびメモリ／ディスクキャッシュ使用量の確認を行えます。

### 設計上の意図的な調整点と互換性メモ

1. **Pure Vapor + Pure CSS 構成（Router / Pinia / UI フレームワーク不使用）**
   - バンドルサイズと起動時間を最小化するため、Vue 標準のリアクティビティと Pure CSS で画面遷移・テーマ・レスポンシブを実装しています。
2. **アプリアイコンの非同期・遅延取得と専用仮想ルート配信（#7）**
   - `getApps()` 時の全件アイコン一括取得や Base64 転送を避け、専用ネイティブスレッドプール（`vaunch-icon-worker` 2 スレッド）で `LauncherActivityInfo.getBadgedIcon()`（`DENSITY_XXXHIGH`）から `128×128 px` 透過付き WebP（品質 90）を生成します。
   - `@capacitor/android@8.6.2` の `Bridge.setWebViewClient` を利用した最小拡張 `VaunchBridgeWebViewClient` が、厳密な Origin（`scheme` / `host` / `port` / `userInfo`）・`GET`・非メインフレーム・ハッシュパス検証（`^/_vaunch_icon_/([0-9a-f]{32})\.webp$`）のもとでネイティブキャッシュから直接配信します（応答ヘッダ: `Cache-Control: private, max-age=86400`、404 は `no-store`）。URL に `?g=<cacheEpoch>&r=<entryRevision>` を付与することでキャッシュ削除・強制再生成・アプリ更新時の WebView キャッシュ整合を保証しています。
   - ネイティブ 2 層キャッシュ（L1: エンコード済み `ByteArray` `LruCache` 2 MB・`onTrimMemory` 連動解放 / L2: `cacheDir/vaunch_icons/` 8 MB・500 件・80% ウォーターマーク LRU ＋ ハッシュのみの軽量永続インデックス `index.v1`）と一時ファイル原子的リネーム（リネーム失敗時は完成ファイルへ直接上書きせず、配信時も WebP ヘッダとサイズ整合を検証）を備えています。
   - `AdaptiveIconDrawable` は既定で OS 標準マスク（`system`）を尊重しつつ、描画基盤・キャッシュキーは将来の `#9` 向けに `system` / `rounded` / `circle` に対応済みです。サイズ調整用 CSS 変数（`--icon-size-home: 24px` / `--icon-size-drawer: 22px` / `--icon-size-sheet: 32px`）を定義し、サイズ・形状の設定 UI と永続化は `#9` の責務としています。
3. **Vize Corsa 型チェッカーと `createVaporApp` の型互換性（暫定対応）**
   - `@vizejs/vite-plugin@0.797.0` のコンパイラは `<script setup lang="ts" vapor>` を `defineVaporComponent(__vapor: true)` として正しく Vapor 出力しますが、型チェッカー（Corsa 仮想プロジェクト）は `.vue` モジュールのエクスポート型を通常の VDOM コンポーネント型として生成します。
   - このため `src/main.ts` のみ `App as unknown as Parameters<typeof createVaporApp>[0]` の明示的な型適合を行っています。Vize 側の Vapor 型出力対応後に削除可能です。

## セットアップ

### 前提ツール

- Node.js 22 以上（npm 同梱）
- [Vite+ CLI (`vp`)](https://viteplus.dev/)
  ```bash
  curl -fsSL https://vite.plus | bash
  ```
- JDK 21（Android ビルド時）
- Android SDK Platform 36（`ANDROID_HOME` または `android/local.properties` を設定）

### 依存関係インストール

```bash
npm ci
```

## コマンド一覧

グローバルの `vp` CLI がない環境では `npx vp ...` でも実行できます。

| コマンド                                                  | 内容                                                                                                         |
| :-------------------------------------------------------- | :----------------------------------------------------------------------------------------------------------- |
| `vp dev`                                                  | ローカル Web 開発サーバー起動（非 Android では最小案内表示を確認可能）                                       |
| `vp run check`                                            | 型チェック（Vize Corsa）・Vize lint・Oxlint・フォーマット検査を一括実行                                      |
| `vp run fmt`                                              | Vue ファイル（Vize）とその他ファイル（Oxfmt）の自動フォーマット                                              |
| `vp test --run`                                           | Web ユニットテスト実行（検索順位・グループ分け・ナビゲーション・ジェスチャー・時計・キャッシュ・同期・Perf） |
| `vp build`                                                | 本番用 Web バンドルを `dist/` に出力（外部サーバー不要）                                                     |
| `npx cap sync android`                                    | `dist/` と Capacitor 設定・プラグインを `android/` へ同期                                                    |
| `cd android && ./gradlew testDebugUnitTest assembleDebug` | Android ユニットテストおよび Debug APK をビルド                                                              |

## APK インストール手順

### 1. CI の Artifact から取得する場合

1. GitHub Actions の `CI` ワークフロー実行画面を開く。
2. `vaunch-debug-apk` アーティファクトをダウンロードし、`app-debug.apk` を展開する。
3. 端末へインストールする（USB デバッグまたは端末上のファイルからインストール）。

### 2. ローカルでビルドして `adb` インストールする場合

```bash
vp build
npx cap sync android
cd android && ./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## 標準ホーム（HOME）の切替・解除方法

### 標準ホームに設定する

1. Vaunch を起動し、ホーム画面右上の歯車ボタン（または空白長押し）から「設定」を開く。
2. 「ランチャー」セクションの「標準ホームに設定」をタップし、Android の `RoleManager.ROLE_HOME` 承認ダイアログで Vaunch を選択する。
3. 承認・キャンセルいずれの場合も、ダイアログ終了後に `isDefaultHome()` を自動再取得して状態表示を更新します。
4. `RoleManager` が利用できない端末では設定手順の案内が表示されるため、同セクションの「ホームアプリ設定を開く」から Vaunch を選択してください。

### 元のホームアプリ（Pixel Launcher 等）に戻す

1. ホーム画面右上の歯車ボタン（または空白長押し）から「設定」を開く。
2. 「ランチャー」セクションの **「ホームアプリ設定を開く」** をタップし、元のホームアプリを選択する（ドロワーから端末の「設定」アプリを開いて変更することも可能です）。

## 既知の制約・設計仕様

- **Android Back / 明示的 HOME / 通常 Activity 復帰の区別**:
  - Back 操作は IME が表示中なら OS / `WindowInsetsControllerCompat` で IME のみを閉じ、IME 非表示時は JS 側へ通知して `操作シート → メタデータ閲覧画面 → 設定画面 → ドロワー` の順に閉じます。ホーム画面では何もしません（Activity を終了しません）。
  - 明示的な HOME Intent（`!isInOnCreate && CATEGORY_HOME`）のみホーム画面へ戻して検索・ドロワーをリセットします（JS リスナー登録前のイベントは短時間保留・初期同期で回収し、Activity 再生成や期限切れイベントによる不要リセットを防止）。
  - 通常の Activity 復帰（ロック解除、タスク切替、Android アプリ情報画面からの Back 等）では画面・検索・スクロールを維持し、一覧再取得は行いません。
- **一覧の更新タイミング**: 初回起動時（`onCreate` 先読み＋マウント時同期）・設定画面の手動更新押下時・アプリ起動失敗からの復旧時のみ `getApps()` を実行します。画面切替や画面サイズ変更（折りたたみ開閉等）ではアプリ一覧再取得や Vue 再マウントを行いません。
- **端末内キャッシュと WebAPK 再検証**: 軽量なアプリ一覧（`GET_META_DATA` を除いた基本情報と WebAPK サマリ）のみ `localStorage` (`vaunch.apps.cache.v1`) に保存し、再初期化時の初回描画を即時化します。スキーマ検証・有効期限（24 時間、ネイティブ確認成功時に 1 時間間隔で更新時刻をリフレッシュ）・破損時自動破棄を行い、初回描画後にインストール済み全 WebAPK の概要情報を再検証して更新・項目削除を反映します（一時失敗 `status=error` は既存キャッシュを保持し、正常な空メタデータ `status=ok` / 不在 `status=not_found` と区別）。世代管理 (`AppsSyncCoordinator`) により、非同期の概要取得・詳細取得と手動更新が競合しても古いレスポンスで新しい状態を上書きしません。
- **詳細メタデータの遅延取得**: 初回 `getApps()` では全アプリへの `PackageManager.GET_META_DATA` IPC を行わず、`LauncherApps.getActivityList()` のみ実行します。WebAPK の `startUrl` / `scope` / `themeColor` は初回描画後に WebAPK のみ対象で遅延再検証し、操作シートからメタデータ閲覧画面を開いた時のみ対象パッケージ単体の `GET_META_DATA` をオンデマンド取得します。
- **WebView レンダラー終了時の安全な復旧とクラッシュループ対策**: `WebViewListener.onRenderProcessGone` で常に `true` を返し、アプリプロセス強制終了→ホーム自動再起動による無限ループを防ぎます。終了済み `WebView` とそれに紐づく Capacitor `Bridge`（および `SystemBars` の Insets リスナー）を即座に切り離して破棄し、以後のライフサイクルが破棄済み `WebView` へアクセスしないようにします。OS によるメモリ回収 (`!didCrash`) は回数計上せず自動復旧し（フォアグラウンド時は即時 `recreate()`、バックグラウンド時は次回 `onStart()` まで遅延）、レンダラー自体のクラッシュ (`didCrash`) は `SharedPreferences` でプロセスをまたいで直近 60 秒間の発生回数を追跡します。連続クラッシュ上限（60 秒内に 3 回目）到達時は `BridgeActivity.load()` での WebView 起動も抑止し、WebView 非依存のネイティブフォールバック画面で「再試行」「ホームアプリ設定を開く」「Android 設定を開く」の脱出手段を提供します。
- **システム連動ライト／ダークテーマと背景色統一**: Android リソース（`values/colors.xml` Light `#F8F9FA`、`values-night/colors.xml` Dark `#0F1115`）・スプラッシュ画面・Activity ウィンドウ・`WebView`・システムバーアイコン色・`index.html` インラインスタイル・CSS (`prefers-color-scheme`) をシステム設定へ連動させています。
- **強制常駐の禁止**: Foreground Service やバッテリー最適化除外などによる強制常駐は行わず、Android によるプロセス／レンダラー終了を前提としています。
- **診断ログのプライバシー保護**: `VaunchPerf` および `VaunchWebApk` のいずれの診断ログにも、機微なアプリ名・パッケージ名・URL・メタデータ値・検索語・生の例外メッセージは出力しません（件数・有無フラグ・所要時間・成功/失敗・例外クラス名・識別子のみ記録）。また `PluginCall.reject` 経由で Capacitor ログへ例外詳細が漏れないよう例外オブジェクトや生メッセージを渡さない設計としています。
- **パッケージ可視性**: `QUERY_ALL_PACKAGES` は追加せず、`ACTION_MAIN` + `CATEGORY_LAUNCHER` の最小 `<queries>` のみを `AndroidManifest.xml` に宣言しています。実機で列挙漏れが発生した場合は記録して見直します。
- **WebAPK 識別**: `org.chromium.webapk.` プレフィックスによるヒューリスティック識別です。`PackageManager.GET_META_DATA` の具体的なキー・型・値は操作シートの「メタデータを表示」から確認できます。
- **後続 Issue の対象範囲**: お気に入り登録・編集・永続化（#4）、アプリ追加/削除/更新の自動検知（#5）、システムバー・Edge-to-Edge 詳細最適化（#6）、実アプリアイコン取得・キャッシュ（#7）、テーマ・サイズ・アクセント選択（#9）、Android 壁紙表示（#10）、時計・カレンダーアプリ起動（#11）、メタデータ閲覧拡張（#12）、ジェスチャーカスタマイズ・通知パネル連携（#13）。

### `AndroidManifest.xml` 設定の調査と方針（Issue #2 / #3）

| 属性                          | 設定値                                                                                                                                                                                                                            | Android / Capacitor 仕様上の挙動と判断                                                                                                                                                                                                                                                                                                                                                       |
| :---------------------------- | :-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | :------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `android:launchMode`          | `singleTask`                                                                                                                                                                                                                      | 維持。HOME Intent を既存タスクの `onNewIntent()` にルーティングし、Activity の重複生成を防ぐ。Capacitor `BridgeActivity.onNewIntent` は WebView を再読み込みしない。                                                                                                                                                                                                                         |
| `android:clearTaskOnLaunch`   | `true`                                                                                                                                                                                                                            | 維持。ルート Activity (`MainActivity`) の上に積まれた同一タスク内サブ Activity（例: `RoleManager` ダイアログ等）をホーム復帰時に整理する。ルート `MainActivity` 自体は再生成されない（AOSP `Launcher3` と同一）。                                                                                                                                                                            |
| `android:stateNotNeeded`      | `true`                                                                                                                                                                                                                            | 維持。ホーム画面向け標準設定。`onSaveInstanceState` を省略しクラッシュループを防ぐ。Capacitor 8 の `BridgeActivity` は `savedInstanceState == null` で正常起動し、`LauncherPlugin.requestDefaultHome` も AndroidX `ActivityResultLauncher` を利用するため互換性あり。なお `savedState` が常に `false` となるため、診断では `pid` / `proc` / `act` 連番でコールドスタートと再生成を識別する。 |
| `android:windowSoftInputMode` | `adjustResize`                                                                                                                                                                                                                    | 追加（#3）。ドロワー下部固定の検索欄が IME 表示時にキーボード直上へ収まり、結果リストをスクロール可能にする（Capacitor `SystemBars` の IME Insets 調整と併用し二重余白を回避）。                                                                                                                                                                                                             |
| `android:configChanges`       | `orientation\|keyboardHidden\|keyboard\|screenSize\|locale\|smallestScreenSize\|screenLayout\|uiMode\|navigation\|density\|mcc\|mnc\|fontScale\|fontWeightAdjustment\|layoutDirection\|colorMode\|touchscreen\|grammaticalGender` | 拡張維持。折りたたみ開閉やシステムライト／ダーク切替 (`uiMode`) 等で不要な `MainActivity` / `WebView` 再生成を抑止し、`onConfigurationChanged` でシステムバー・背景色を再同期する。発生した構成変更は `activity.onConfigurationChanged` に diff ビット付きで記録される。                                                                                                                     |

## ライフサイクル診断ログ（`VaunchPerf`）の読み方

Android ネイティブ（`VaunchApplication` / `MainActivity` / `LauncherPlugin`）および JS / Vue 側（`Launcher.logPerfEvent` 経由）のイベントをすべて単一の Logcat タグ `VaunchPerf` に統合出力します。各行は共通ヘッダ `event=... pid=... proc=... act=... wv=... upMs=... ts=...` を持ちます。

| 現象（切り分け対象）                  | `pid` / `proc` | `act`                    | `wv`                | `jsBoot` / `vueMount`                 | `VaunchPerf` 上の判別ポイント                                                                                                                                                                                                                                                       |
| :------------------------------------ | :------------- | :----------------------- | :------------------ | :------------------------------------ | :---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| **1. 通常のホーム復帰**               | 同一           | 同一 (`a1@...`)          | 同一 (`w1@...`)     | 同一 (`j-...` / `1`)                  | `activity.onNewIntent(fromOnCreate=false)` → `activity.onRestart` → `activity.onStart` → `activity.onResume(isNormalReturn=true)` → `js.resume`。`activity.onCreate` / `webview.pageStarted` / `js.boot` / `getApps` は**出ない**。                                                 |
| **2. Android プロセスの再起動**       | **変化**       | `a1@...` へリセット      | `w1@...` へリセット | 新規 `jsBoot` / `vueMount=1`          | `process.onCreate` + `process.exitHistory`（`ApplicationExitInfo`: `LOW_MEMORY`, `SIGNALED`, `DEPENDENCY_DIED` 等）→ `activity.onCreate(startKind=cold_process)` → `webview.init` → `js.boot` → `js.vue.mounted`。                                                                  |
| **3. `MainActivity` の再生成**        | **同一**       | **更新** (`a2@...`)      | **更新** (`w2@...`) | 新規 `jsBoot` / `vueMount=1`          | 旧 `act` の `activity.onDestroy(isFinishing=..., isChangingConfigs=...)` の後に `activity.onCreate(startKind=activity_recreate)` が続く（または同時存在時は `startKind=concurrent_activity`）。                                                                                     |
| **4. WebView レンダラー終了・再生成** | **同一**       | `a1` → `a2` (`recreate`) | `w1` → `w2`         | 新規 `jsBoot` / `vueMount=1`          | `webview.renderProcessGone(didCrash=..., priorityAtExit=..., action=recreate_now\|defer_until_start\|show_fallback_now\|defer_fallback_until_start)`。自動復旧時は `webview.recoverPending` → `activity.onCreate(recovery=...)`、連続クラッシュ抑止時は `webview.fallbackUiShown`。 |
| **5. Web コンテンツの再読み込み**     | **同一**       | **同一** (`a1@...`)      | **同一** (`w1@...`) | **新規 `jsBoot`** / `vueMount=1`      | 同一 `act`・同一 `wv` のまま `webview.pageStarted(pageStartSeq>=2, isReload=true)` と新規 `js.boot(navType=reload\|navigate)` が出る。                                                                                                                                              |
| **6. Vue アプリの再マウント**         | **同一**       | **同一** (`a1@...`)      | **同一** (`w1@...`) | **同一 `jsBoot`** / **`vueMount>=2`** | `webview.pageStarted` が出ず、同一 `jsBoot` のまま `js.vue.unmounted` → `js.vue.mounted(vueMount=2)` が出る。                                                                                                                                                                       |

## 実機検証手順（Pixel 10 Pro Fold / Pixel 6a）

### 機能チェックリスト

- [ ] アプリアイコン表示（#7）: ホーム（24px）・ドロワー（22px）・操作シート/メタデータ画面（32px）・お気に入り管理画面で通常アプリおよび WebAPK（例: Offtone 等）のオリジナルカラーアイコンが表示され、`AdaptiveIconDrawable` が端末標準マスク（Pixel なら円形等）で余計なグレー背景枠なく描画されること、WebAPK はアイコンと控えめな `WEB` ラベルが併用されること
- [ ] アイコンの遅延取得・優先取得・折りたたみ追従（#7）: ホームお気に入りアイコンが最優先で表示され、ドロワーを閉じた状態ではドロワー用アイコン取得が走らないこと。ドロワーを開くと可視範囲から順に読み込まれ、Pixel 10 Pro Fold の開閉（1 列↔2 列・画面密度変化）でキャッシュ再生成やちらつきなく 2 列可視分が補完されること
- [ ] アイコンキャッシュ整合性・失敗フォールバック（#7）: 取得失敗・不在時はレイアウトシフトなくモノグラムを維持したままアプリ起動・メタデータ閲覧が可能なこと。アプリ更新・アンインストール後のコールドスタート／「設定 > 開発・診断 > アプリ一覧を手動更新」／「アイコンキャッシュをクリア」で最新アイコンへ更新され、`アイコンキャッシュ` 診断値も整合すること
- [ ] アイコン配信のプライバシー・復旧互換（#7）: `adb logcat -s VaunchPerf VaunchWebApk Capacitor/Plugin Capacitor/Console Capacitor` にパッケージ名・コンポーネント名・アプリ名・生パスが出力されないこと、および `chrome://crash` による WebView レンダラー復旧後もアイコンが継続表示されること
- [ ] お気に入りの登録・解除・起動: 全アプリ一覧およびホーム画面の長押し操作シートから通常アプリ・WebAPK 双方を追加／解除でき、シート自動閉じ・ドロワー状態維持・重複防止・タップ起動が動作すること
- [ ] お気に入り管理画面と配置設定: 「設定 > ホーム画面」から配置（上寄り／中央／下寄り）を切替・即時反映でき、「お気に入りの管理」で上へ／下へ並べ替え・即時解除できること。Back 1 回目で設定トップ、2 回目でホームへ戻り、明示的 HOME ジェスチャーでは一括でホームへ戻ること
- [ ] お気に入りの永続化と異常系: `adb shell am force-stop com.mtsgi.vaunch` や端末再起動後もお気に入り順序と配置が復元されること、多数お気に入り登録時に上寄り／中央／下寄りいずれでも先頭切れなくスクロールできて空白上スワイプと競合しないこと、対象アプリのアンインストール後にホームでは非表示・管理画面では「現在利用できません」と表示され再インストールで元位置へ復帰すること
- [ ] APK のインストール、通常起動、標準ホーム候補への表示
- [ ] ホーム画面: 左揃えの時計（分単位更新・復帰同期）・曜日付き日付、お気に入り未登録時に見出し・空状態案内が表示されないこと
- [ ] ホーム画面のジェスチャー: 空白領域の上スワイプでアプリドロワー、空白長押しまたは右上歯車ボタンで設定が開くこと（OS 端ジェスチャーと競合しないこと）
- [ ] 設定画面: 「標準ホームに設定」の承認・キャンセル、および「ホームアプリ設定を開く」から元のホームアプリ（Pixel Launcher 等）へ戻せること
- [ ] アプリドロワー: 下からのスライド開閉、A〜Z・日本語・その他のグループ分け、大画面（Pixel 10 Pro Fold 展開時など 600 CSS px 以上）でのホーム 2 カラム・ドロワー 2 列表示、開閉・回転時の検索・画面状態維持
- [ ] 検索と起動: 日本語を含むアプリ名・パッケージ名検索、優先順位（完全一致 > 前方一致 > 部分一致 > パッケージ名一致）、先頭候補強調、`Enter` 起動、空クエリ・0 件・日本語 IME 変換確定中に誤起動しないこと
- [ ] IME と Back 操作: 検索欄フォーカス中の 1 回目 Back で IME のみ閉じ、2 回目 Back でドロワーが閉じること。下部検索欄がキーボード直上に収まり二重余白がないこと。ホーム画面で Back を押しても何もしないこと
- [ ] 明示的 HOME vs 通常復帰: アプリ起動成功時はホーム復帰＋検索リセット、明示的 HOME ジェスチャー時はホーム復帰、ロック解除・アプリ情報からの Back 等の通常復帰時は現在画面・検索・スクロールを維持すること
- [ ] 長押し操作シートと生メタデータ閲覧: 長押し後に誤ってアプリ起動しないこと、次の正常タップが抑止されないこと、操作シートから「アプリ情報（Android 標準）」と「メタデータを表示（Vaunch 独自）」を区別して開けること
- [ ] 通常アプリ（メタデータあり・0 件）および WebAPK（例: Offtone 等）の双方で `GET_META_DATA` のキー・型・値および WebAPK 情報（`startUrl` / `scope` / `themeColor`）が表示され、取得不可・取得失敗時に再取得できること
- [ ] システムのライト／ダーク切替時に起動画面・背景・テキスト・システムバーアイコン色が一致し、不要な Activity/WebView 再生成が起きないこと
- [ ] 他アプリのインストール / アンインストール / WebAPK 更新後に、コールドスタート後の再検証または設定画面の手動更新で古い情報が消えて最新状態になること、および削除済みアプリをタップした際にクラッシュせずエラー表示＋一覧再取得で復旧すること
- [ ] プロセス終了・端末再起動・折りたたみ開閉（Pixel 10 Pro Fold）・機内モード（オフライン）後の起動・復帰
- [ ] WebView レンダラー終了時の自動復旧（1〜2 回目）および連続クラッシュ抑止時のネイティブフォールバック画面（「再試行」「ホームアプリ設定を開く」「Android 設定を開く」）が動作すること

### 実機再現・計測コマンド（`adb`）

#### 1. ログ監視（検証中は別ターミナルで常時実行）

```bash
# 既存ログをクリアして開始
adb logcat -c

# VaunchPerf のみを時系列監視（全層統合ログ）
adb logcat -v time -s VaunchPerf

# VaunchWebApk（機微情報を含まない取得件数・有無・所要時間・例外クラスのみ）も同時に見る場合
adb logcat -v time -s VaunchPerf VaunchWebApk

# プライバシー確認（機微なパッケージ名や URL が Logcat に出ていないか確認）
adb logcat -v time -s VaunchPerf VaunchWebApk Capacitor/Plugin Capacitor/Console Capacitor

# OS 側のプロセス終了・LMK・WebView レンダラー終了と突き合わせる場合
adb logcat -v time -s VaunchPerf ActivityManager ActivityTaskManager lmkd cr_ChildProcessLauncher
```

#### 2. シナリオ別の再現・計測手順

```bash
# (A) コールドスタート計測（プロセス停止後に起動）
adb shell am force-stop com.mtsgi.vaunch
adb shell am start -W -n com.mtsgi.vaunch/.MainActivity

# (B) バックグラウンド時のプロセス終了再現（他アプリを前面に出した状態で実行後、ホームジェスチャーで復帰）
adb shell am kill com.mtsgi.vaunch

# (C) 直近のプロセス終了理由 (ApplicationExitInfo) を OS から直接確認（Android 11+）
adb shell dumpsys activity exit-info com.mtsgi.vaunch

# (D) メモリ逼迫コールバック (onTrimMemory) の再現・確認（L1 アイコンキャッシュ解放ログ native.iconCacheTrim も確認）
adb shell am send-trim-memory com.mtsgi.vaunch UI_HIDDEN
adb shell am send-trim-memory com.mtsgi.vaunch RUNNING_CRITICAL
adb shell am send-trim-memory com.mtsgi.vaunch COMPLETE

# (E) メモリ使用量計測（メインプロセス＋WebView 関連の確認）
adb shell dumpsys meminfo com.mtsgi.vaunch
adb shell ps -A -o PID,PPID,RSS,NAME | grep -E 'vaunch|webview'

# (F) ドロワースクロール性能計測（Janky frames %・90th/95th/99th フレーム時間）
adb shell dumpsys gfxinfo com.mtsgi.vaunch reset
# ↑実行後、ドロワーを開いて先頭〜末尾まで上下に素早くスクロール（1列・2列、コールド／ウォームキャッシュ双方）
adb shell dumpsys gfxinfo com.mtsgi.vaunch framestats

# (G) タスク・Activity スタック構成の確認（複数 MainActivity が生成されていないか確認）
adb shell dumpsys activity activities | grep -E 'Task\{|com\.mtsgi\.vaunch'
```

#### 3. 推奨検証シナリオと記録項目

以下の条件で `VaunchPerf` ログ、`dumpsys gfxinfo`、および `dumpsys meminfo` を採取し、通常復帰・再初期化・アイコン有無（ベースライン `main` APK vs `#7` 実装版 APK）を比較記録してください。

1. **アイコン有無の 2 ビルド比較（ベースライン `main` APK vs `#7` APK）**:
   - 同一端末・同一お気に入り構成で、コールドスタート（`am start -W`、`js.ui.firstPaint`、`js.ui.listRendered`、`js.icons.favoritesReady`）、通常 HOME 復帰 10 回（`isNormalReturn=true` で `native.iconBatch` / `getApps` が走らないこと）、ドロワー全件スクロール（`dumpsys gfxinfo` の Janky frames %・フレーム時間パーセンタイル、キャッシュクリア直後のコールドキャッシュおよび 2 回目のウォームキャッシュ）、およびメモリ消費（`dumpsys meminfo` の TOTAL PSS / Native Heap / WebView レンダラー RSS）を比較記録。
2. **短時間の切替（通常復帰）**: 他アプリを起動 → 数秒後にホーム復帰を 10 回繰り返し、`isNormalReturn=true` で `onCreate` / `pageStarted` / `getApps` / `webApkSummaries` / `native.iconBatch` が発生しないことを確認。
3. **長時間の別アプリ利用・メモリ負荷**: カメラ・Chrome・地図・ゲーム等を連続使用した後にホーム復帰し、再読み込みが発生した瞬間の `VaunchPerf`（`pid`/`proc`/`act`/`wv`/`jsBoot`、`process.exitHistory`、`process.onTrimMemory`、`native.iconCacheTrim`、`webview.renderProcessGone`、`activity.onConfigurationChanged`）を保存。
4. **端末開閉・画面回転・構成変更**: Pixel 10 Pro Fold の開閉、回転、ダーク/ライト切替、機内モード ON/OFF を行い、`activity.onConfigurationChanged` のみで `activity.onDestroy` や既存アイコンの再生成が発生しないことを確認。
5. **ロック解除・プロセス終了後**: 画面ロック解除、`am kill` 後、`am force-stop` 後の復帰で、キャッシュ即時描画（`js.ui.firstPaint` / `js.ui.listRendered` `source=cache`）、ネイティブ先読み（`native.getApps` `source=prefetch_hit|prefetch_inflight`）、お気に入りアイコンのディスクキャッシュヒット（`native.iconBatch` `diskHits`）、および初回描画後の WebAPK 概要再検証（`js.webApkSummaries`）を記録。
6. **WebView レンダラー終了・連続クラッシュフォールバック確認（Debug ビルド限定）**:
   - PC の Chrome で `chrome://inspect/#devices` を開き、Vaunch の WebView に対して `inspect` → コンソールで `window.location.href = "chrome://crash"` を実行して `onRenderProcessGone(didCrash=true)` を再現。
   - 1〜2 回目は `action=recreate_now` で自動復旧し、復旧後もアイコンが正常配信・表示されること。60 秒以内の 3 回目でプロセスが終了せず `action=show_fallback_now` → `webview.fallbackUiShown` でネイティブフォールバック画面が表示されることを確認。
   - フォールバック画面表示中に `adb shell am force-stop com.mtsgi.vaunch` → 再起動しても 60 秒以内なら `crashLoopLocked=true` で即フォールバック画面に留まり無限ループしないことを確認。
   - 「ホームアプリ設定を開く」「Android 設定を開く」で設定画面へ脱出できること、および「再試行」タップで履歴クリア後に通常復旧することを確認。
   - バックグラウンド状態の再現: 他アプリを前面にした状態で `chrome://inspect` から同様にクラッシュさせ、`action=defer_until_start`（または 3 回目で `defer_fallback_until_start`）となり、ホーム復帰時の `onStart` で復旧／フォールバック遷移することを確認。

### 計測結果と未解決事項の記録

#### 既存の実測事実（Issue #1 時点）

- 標準ホーム（`ROLE_HOME`）への設定および実機動作に成功。
- アプリ一覧取得の単一実測例: `113件 / 46ms`（全件 `GET_META_DATA` 導入前の測定）。
- 通常のホーム復帰速度は体感上問題なし。
- ホーム復帰時に時々画面の再読み込みが発生し、復帰が遅くなる事象を確認（発生頻度は不定、原因未特定）。

#### Issue #2 / #3 / #4 / #7 実装後の実測結果

- **未確認（実機計測待ち）**: ベースライン（`main` APK）と `#7` 実装版 APK の起動時間・通常 HOME 復帰時間・`js.icons.favoritesReady`・`native.iconBatch`・ドロワースクロール（`dumpsys gfxinfo`）・メモリ消費（`dumpsys meminfo` / `ps`）の比較実測値、ならびに実機での `AdaptiveIconDrawable` / WebAPK アイコン視認性・折りたたみ開閉・WebView 復旧後配信は、実機（Pixel 10 Pro Fold / Pixel 6a）へ APK を導入して計測した後に記録します。

#### 未解決事項・次回実機検証で確認すること

- 実機で発生していた「ホーム復帰時の時々の再読み込み」の主因が、以下のいずれに該当するかの確定:
  1. `configChanges` 未指定項目（`mcc`/`mnc`/`colorMode` 等）による `MainActivity` 再生成
  2. WebView レンダラープロセス終了（従来の未処理 `onRenderProcessGone` によるプロセス道連れ終了を含む）
  3. Android OS（LMK / メモリ制限等）によるアプリプロセス自体の終了（`process.exitHistory` で理由確定）
  4. 同一 WebView 内でのリロードや別タスク重複（`pageStartSeq` / `startKind=concurrent_activity` / `taskId` で判別）
- `onRenderProcessGone` のフォアグラウンド／バックグラウンド復旧および連続クラッシュ抑止時のネイティブフォールバック UI（「再試行」「ホームアプリ設定」「Android 設定」）と、復旧後の `VaunchBridgeWebViewClient` アイコン配信の実機動作確認。
- ベースライン（`main` APK）vs `#7` 実装版 APK における起動・HOME 復帰・ドロワースクロール・メモリ消費の実測比較、およびログ出力に機微情報が含まれないことの実機確認。
- 実機 Android IME（Gboard 等）・予測型 Back ジェスチャー・OS 端スワイプ・システムライト／ダーク切替時のステータスバー／ナビゲーションバー視認性と二重余白の有無。

## 確認状況

### 確認済み（開発環境 / 自動チェック / ブラウザモック統合検証）

- `vp run check`（Vize Corsa 型チェック・Vize lint・Oxlint・Vize fmt・Oxfmt）
- `vp test --run`（検索順位・グループ分け・IME/Enter ガード・ナビゲーション/設定子画面/Back/HOME・ジェスチャー・時計・キャッシュ・同期・Perf サニタイズ・共通設定スキーマ/移行/部分復旧/お気に入り操作・設定競合制御・`IconLoader` 優先取得/マイクロバッチ/並列上限/複数スコープ重複防止とキャンセル/クリアバリア競合/世代破棄/強制再生成 URL・トークン更新/古い load・error 無視/クールダウン付き有界リトライ/`#5` 向けパッケージ無効化/消失アプリ掃除）
- `vp build`（Vue 3.6 Pure Vapor ローカルバンドル出力）
- ブラウザモック環境（Playwright + Chromium）での実ビルド Vue コンポーネント統合回帰検証（ホームお気に入り最優先取得、ドロワー閉鎖中の非取得、ドロワー開放時の `IntersectionObserver` 遅延取得、2 列展開時の自動補完、WebAPK `WEB` ラベル＋操作シート＋生メタデータ閲覧の非退行、画像エラー 1 回自動再生成復旧および 2 連続エラー時のモノグラム確定、設定画面のアイコンキャッシュ表示・キャッシュクリア後の新エポック再取得、`VaunchPerf` プライバシー非漏洩）
- `npx cap sync android`
- `./gradlew testDebugUnitTest assembleDebug`（Android JUnit テスト：ログ無害化・クラッシュループ判定・HOME Intent 保留制御・夜間モード判定・`SettingsStore` 直列 I/O・`IconCacheCoreTest` の厳密 Origin/Path ルート検証/クリア競合の非復活/無効化・孤立掃除競合の書き戻し防止/強制再生成 URL 更新/リネーム失敗時の直接上書き禁止と不完全ファイル配信防止/破損インデックス復旧/アプリ更新・アンインストール整合と WebView 復旧後配信/LRU 80% スイープ、および Debug APK 生成）

### 未確認（Android 実機での検証待ち）

- Pixel 10 Pro Fold / Pixel 6a 実機での全実機検証項目（実機 `LauncherActivityInfo` からの通常アプリ・WebAPK アイコン描画および `AdaptiveIconDrawable` マスク視認性、ベースライン `main` APK vs `#7` APK の起動・HOME 復帰・`dumpsys gfxinfo` スクロール・`dumpsys meminfo` メモリ比較実測、折りたたみ開閉・密度変化時の表示安定性、アプリ更新・アンインストール後の手動更新／キャッシュクリア整合、`am send-trim-memory` 時の `native.iconCacheTrim` 解放挙動、`VaunchPerf` / `Capacitor` Logcat プライバシー確認、`chrome://crash` による WebView レンダラー終了復旧後のアイコン継続配信およびネイティブフォールバック脱出、お気に入り永続化・IME・予測型 Back・OS 端ジェスチャー・システムライト／ダーク切替・生 `GET_META_DATA` 実機確認）
