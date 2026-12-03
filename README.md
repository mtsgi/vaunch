# Vaunch (PoC)

Vaunch は Vue 3.6 Pure Vapor + Capacitor（Android）で構成したミニマルな Android ホームアプリの PoC です。
WebView ベースのアプリを Android の標準ホーム（ランチャー）として利用できるか、通常アプリおよび Chromium WebAPK を列挙・起動できるか、またホーム復帰時の再初期化原因と起動パフォーマンスを実機で検証することを目的としています。

- Application ID: `com.mtsgi.vaunch`
- アプリ名: `Vaunch`
- 対象 Issue: [#1](https://github.com/mtsgi/vaunch/issues/1), [#2](https://github.com/mtsgi/vaunch/issues/2)

## 採用バージョンと構成

| カテゴリ           | ツール / パッケージ                                       | 固定バージョン                                   | 備考                                                                              |
| :----------------- | :-------------------------------------------------------- | :----------------------------------------------- | :-------------------------------------------------------------------------------- |
| UI フレームワーク  | `vue`                                                     | `3.6.0-rc.16`                                    | Pure Vapor (`createVaporApp()`, `<script setup lang="ts" vapor>`)                 |
| 言語（Web）        | `typescript`                                              | `7.0.2`                                          | `strict: true`                                                                    |
| スタイリング       | Pure CSS                                                  | —                                                | Nuxt UI / Tailwind CSS 不使用（下記参照）                                         |
| 統合ツールチェーン | `vite-plus` (`vp`)                                        | `1.8.0`                                          | Vite 8.3.8 / Rolldown / Vitest 5.1.1 / Oxlint / Oxfmt                             |
| Vue ツールチェーン | `@vizejs/vite-plugin` (`vize`)                            | `0.797.0`                                        | `@vizejs/vite-plugin/vite-plus` 経由で Vapor コンパイル・lint・型チェック・format |
| パッケージ管理     | `npm`                                                     | Node 22 / npm 12                                 | `package-lock.json` をコミット                                                    |
| ネイティブブリッジ | `@capacitor/core`, `@capacitor/cli`, `@capacitor/android` | `8.6.2`                                          | Android のみ、ローカルバンドル (`webDir: 'dist'`)                                 |
| アプリ状態監視     | `@capacitor/app`                                          | `8.1.2`                                          | 復帰時 (`appStateChange`) の HOME 状態再取得                                      |
| Android ビルド     | Gradle Wrapper / AGP / Kotlin                             | Gradle `8.14.3` / AGP `8.13.0` / Kotlin `2.2.21` | JDK 21 / `minSdk 24` / `compileSdk 36` / `targetSdk 36`                           |
| CI                 | GitHub Actions (`voidzero-dev/setup-vp`)                  | `v1.22.0`                                        | PR / push / 手動実行で Debug APK を artifact 保存                                 |

### Issue #1 原案からの意図的な調整点と互換性メモ

1. **Nuxt UI・Tailwind CSS の不採用（Pure Vapor + Pure CSS 化）**
   - 本 PoC ではバンドルサイズとランタイムを最小化し、Vue 3.6 Pure Vapor (`createVaporApp()`) の素の挙動を検証するため、Nuxt UI および Tailwind CSS を導入せず Pure CSS を採用しました。
2. **アプリアイコン取得・表示の省略**
   - 本 PoC では列挙・起動・WebAPK 検証に集中するため、ネイティブ側での `Drawable` / `AdaptiveIconDrawable` 画像変換と UI 上のアイコン表示を省略しています（`LauncherApp.icon` は `null` を返却）。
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

| コマンド                                                  | 内容                                                                           |
| :-------------------------------------------------------- | :----------------------------------------------------------------------------- |
| `vp dev`                                                  | ローカル Web 開発サーバー起動（非 Android では非対応表示を確認可能）           |
| `vp run check`                                            | 型チェック（Vize Corsa）・Vize lint・Oxlint・フォーマット検査を一括実行        |
| `vp run fmt`                                              | Vue ファイル（Vize）とその他ファイル（Oxfmt）の自動フォーマット                |
| `vp test --run`                                           | Web ユニットテスト実行（検索・並べ替え・WebAPK 判定・キャッシュ・Perf ヘルパ） |
| `vp build`                                                | 本番用 Web バンドルを `dist/` に出力（外部サーバー不要）                       |
| `npx cap sync android`                                    | `dist/` と Capacitor 設定・プラグインを `android/` へ同期                      |
| `cd android && ./gradlew testDebugUnitTest assembleDebug` | Android ユニットテストおよび Debug APK をビルド                                |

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

1. Vaunch を起動する。
2. ヘッダーの「標準ホームに設定」ボタンをタップし、Android の `RoleManager.ROLE_HOME` 承認ダイアログで Vaunch を選択する。
3. 承認・キャンセルいずれの場合も、ダイアログ終了後に `isDefaultHome()` を自動再取得して状態表示を更新します。
4. `RoleManager` が利用できない端末では設定手順の案内が表示されるため、端末の「設定」アプリから手動で切り替えてください。

### 元のホームアプリ（Pixel Launcher 等）に戻す

1. Vaunch のアプリ一覧で「設定」（または `settings`）を検索して起動する。
2. `アプリ → デフォルトのアプリ → ホームアプリ` を開き、元のホームアプリを選択する。

## 既知の制約・設計仕様

- **戻る操作の無効化**: `MainActivity` で戻る操作を常に消費し、標準ホームとして画面が閉じない最小挙動としています（検索文字列のクリアも行いません）。
- **一覧の更新タイミング**: 初回起動時（`onCreate` 先読み＋マウント時同期）・手動更新ボタン押下時・アプリ起動失敗からの復旧時のみ `getApps()` を実行します。通常のホーム復帰時はアプリ一覧や WebAPK メタデータを再取得せず、`isDefaultHome()` のみ重複抑止付きで再確認し、検索状態やスクロール位置を妨げません。
- **端末内キャッシュと WebAPK 再検証**: 軽量なアプリ一覧（`GET_META_DATA` を除いた基本情報と WebAPK サマリ）のみ `localStorage` (`vaunch.apps.cache.v1`) に保存し、再初期化時の初回描画を即時化します。スキーマ検証・有効期限（24 時間、ネイティブ確認成功時に 1 時間間隔で更新時刻をリフレッシュ）・破損時自動破棄を行い、初回描画後にインストール済み全 WebAPK の概要情報を再検証して更新・項目削除を反映します（一時失敗 `status=error` は既存キャッシュを保持し、正常な空メタデータ `status=ok` / 不在 `status=not_found` と区別）。世代管理 (`AppsSyncCoordinator`) により、非同期の概要取得・詳細取得と手動更新が競合しても古いレスポンスで新しい状態を上書きしません。
- **詳細メタデータの遅延取得**: 初回 `getApps()` では全アプリへの `PackageManager.GET_META_DATA` IPC を行わず、`LauncherApps.getActivityList()` のみ実行します。WebAPK の `startUrl` / `scope` / `themeColor` は初回描画後に WebAPK のみ対象で遅延再検証し、各行の「詳細」トグル展開時にのみ対象パッケージ単体の `GET_META_DATA` をオンデマンド取得します。
- **WebView レンダラー終了時の安全な復旧とクラッシュループ対策**: `WebViewListener.onRenderProcessGone` で常に `true` を返し、アプリプロセス強制終了→ホーム自動再起動による無限ループを防ぎます。終了済み `WebView` とそれに紐づく Capacitor `Bridge`（および `SystemBars` の Insets リスナー）を即座に切り離して破棄し、以後のライフサイクルが破棄済み `WebView` へアクセスしないようにします。OS によるメモリ回収 (`!didCrash`) は回数計上せず自動復旧し（フォアグラウンド時は即時 `recreate()`、バックグラウンド時は次回 `onStart()` まで遅延）、レンダラー自体のクラッシュ (`didCrash`) は `SharedPreferences` でプロセスをまたいで直近 60 秒間の発生回数を追跡します。連続クラッシュ上限（60 秒内に 3 回目）到達時は `BridgeActivity.load()` での WebView 起動も抑止し、WebView 非依存のネイティブフォールバック画面で「再試行」「ホームアプリ設定を開く」「Android 設定を開く」の脱出手段を提供します。
- **起動画面と Web UI の背景色統一**: Android 12+ スプラッシュ画面（`android:windowSplashScreenBackground`）・Activity ウィンドウ（`android:windowBackground`）・`CapacitorWebView`（`capacitor.config.ts` の `android.backgroundColor`）・`index.html` インラインスタイル・CSS すべてを `#0f1115` に統一しています。
- **強制常駐の禁止**: Foreground Service やバッテリー最適化除外などによる強制常駐は行わず、Android によるプロセス／レンダラー終了を前提としています。
- **診断ログのプライバシー保護**: `VaunchPerf` および `VaunchWebApk` のいずれの診断ログにも、機微なアプリ名・パッケージ名・URL・メタデータ値・検索語・生の例外メッセージは出力しません（件数・有無フラグ・所要時間・成功/失敗・例外クラス名・識別子のみ記録）。また `PluginCall.reject` 経由で Capacitor ログへ例外詳細が漏れないよう例外オブジェクトや生メッセージを渡さない設計としています。
- **パッケージ可視性**: `QUERY_ALL_PACKAGES` は追加せず、`ACTION_MAIN` + `CATEGORY_LAUNCHER` の最小 `<queries>` のみを `AndroidManifest.xml` に宣言しています。実機で列挙漏れが発生した場合は記録して見直します。
- **WebAPK 識別**: `org.chromium.webapk.` プレフィックスによるヒューリスティック識別です。`PackageManager.GET_META_DATA` の具体的なキー・型・値はアプリ内の各行「詳細」トグル展開時に確認できます（`adb logcat -s VaunchWebApk` には機微情報を含まない取得状態・件数・有無フラグ・所要時間・例外クラスのみ出力されます）。
- **対象外**: お気に入り、グリッド配置、アイコン表示、時計、ウィジェット、ジェスチャー、テーマ変更、仕事用プロファイル、プライベートスペース、ピン留め Web ショートカット、iOS、Google Play 公開。

### `AndroidManifest.xml` 設定の調査と方針（Issue #2）

| 属性                        | 設定値                                                                                                                                                                                                                            | Android / Capacitor 仕様上の挙動と判断                                                                                                                                                                                                                                                                                                                                                                                                         |
| :-------------------------- | :-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | :--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `android:launchMode`        | `singleTask`                                                                                                                                                                                                                      | 維持。HOME Intent を既存タスクの `onNewIntent()` にルーティングし、Activity の重複生成を防ぐ。Capacitor `BridgeActivity.onNewIntent` は WebView を再読み込みしない。                                                                                                                                                                                                                                                                           |
| `android:clearTaskOnLaunch` | `true`                                                                                                                                                                                                                            | 維持。ルート Activity (`MainActivity`) の上に積まれた同一タスク内サブ Activity（例: `RoleManager` ダイアログ等）をホーム復帰時に整理する。ルート `MainActivity` 自体は再生成されない（AOSP `Launcher3` と同一）。                                                                                                                                                                                                                              |
| `android:stateNotNeeded`    | `true`                                                                                                                                                                                                                            | 維持。ホーム画面向け標準設定。`onSaveInstanceState` を省略しクラッシュループを防ぐ。Capacitor 8 の `BridgeActivity` は `savedInstanceState == null` で正常起動し、`LauncherPlugin.requestDefaultHome` も AndroidX `ActivityResultLauncher` を利用するため互換性あり。なお `savedState` が常に `false` となるため、診断では `pid` / `proc` / `act` 連番でコールドスタートと再生成を識別する。                                                   |
| `android:configChanges`     | `orientation\|keyboardHidden\|keyboard\|screenSize\|locale\|smallestScreenSize\|screenLayout\|uiMode\|navigation\|density\|mcc\|mnc\|fontScale\|fontWeightAdjustment\|layoutDirection\|colorMode\|touchscreen\|grammaticalGender` | 拡張。従来の 10 項目に加え、キャリア/SIM 変化 (`mcc\|mnc`, AOSP `Launcher3` も指定)・折りたたみ端末の表示切替等で変わり得る `colorMode`・`touchscreen`・フォント/レイアウト系 (`fontScale\|fontWeightAdjustment\|layoutDirection\|grammaticalGender`) を追加し、Web UI が自動追従できる構成変更による不要な `MainActivity` / `WebView` 再生成を抑制する。発生した構成変更は `activity.onConfigurationChanged` に diff ビット付きで記録される。 |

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

- [ ] APK のインストール、通常起動、標準ホーム候補への表示
- [ ] 「標準ホームに設定」での承認・キャンセル、ホームジェスチャーでの復帰
- [ ] 一覧から「設定」を起動して元のホームアプリへ戻せること
- [ ] 日本語を含むアプリ名の表示、インクリメンタル検索（全角/半角・大小無視・パッケージ名検索）、手動更新
- [ ] 通常アプリおよび WebAPK（例: Offtone 等）の起動
- [ ] 各行の「詳細」トグル展開時にオンデマンドで `GET_META_DATA` が表示されること、および WebAPK 行の `startUrl` 表示を確認
- [ ] `adb logcat -s VaunchPerf VaunchWebApk Capacitor/Plugin Capacitor/Console` にパッケージ名・アプリ名・URL・メタデータ値・生例外メッセージが出力されないことを確認
- [ ] 他アプリのインストール / アンインストール / WebAPK 更新後に、コールドスタート後の再検証または手動更新で古い情報が消えて最新状態になること、および削除済みアプリをタップした際にクラッシュせずエラー表示＋一覧再取得で復旧すること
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
adb logcat -v time -s VaunchPerf VaunchWebApk Capacitor/Plugin Capacitor/Console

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

# (D) メモリ逼迫コールバック (onTrimMemory) の再現・確認
adb shell am send-trim-memory com.mtsgi.vaunch RUNNING_CRITICAL
adb shell am send-trim-memory com.mtsgi.vaunch COMPLETE

# (E) メモリ使用量計測（メインプロセス＋WebView 関連の確認）
adb shell dumpsys meminfo com.mtsgi.vaunch
adb shell ps -A -o PID,PPID,RSS,NAME | grep -E 'vaunch|webview'

# (F) タスク・Activity スタック構成の確認（複数 MainActivity が生成されていないか確認）
adb shell dumpsys activity activities | grep -E 'Task\{|com\.mtsgi\.vaunch'
```

#### 3. 推奨検証シナリオと記録項目

以下の条件で `VaunchPerf` ログおよび `dumpsys meminfo` を採取し、通常復帰と再初期化を分けて記録してください。

1. **短時間の切替（通常復帰）**: 他アプリを起動 → 数秒後にホーム復帰を 10 回繰り返し、`isNormalReturn=true` で `onCreate` / `pageStarted` / `getApps` / `webApkSummaries` が発生しないことを確認。
2. **長時間の別アプリ利用・メモリ負荷**: カメラ・Chrome・地図・ゲーム等を連続使用した後にホーム復帰し、再読み込みが発生した瞬間の `VaunchPerf`（`pid`/`proc`/`act`/`wv`/`jsBoot`、`process.exitHistory`、`process.onTrimMemory`、`webview.renderProcessGone`、`activity.onConfigurationChanged`）を保存。
3. **端末開閉・画面回転・構成変更**: Pixel 10 Pro Fold の開閉、回転、ダーク/ライト切替、機内モード ON/OFF を行い、`activity.onConfigurationChanged` のみで `activity.onDestroy` が発生しないことを確認。
4. **ロック解除・プロセス終了後**: 画面ロック解除、`am kill` 後、`am force-stop` 後の復帰で、キャッシュ即時描画（`js.ui.firstPaint` / `js.ui.listRendered` `source=cache`）、ネイティブ先読み（`native.getApps` `source=prefetch_hit|prefetch_inflight`）、および初回描画後の WebAPK 概要再検証（`js.webApkSummaries` `okCount` / `notFoundCount` / `errorCount`）を記録。
5. **WebView レンダラー終了・連続クラッシュフォールバック確認（Debug ビルド限定）**:
   - PC の Chrome で `chrome://inspect/#devices` を開き、Vaunch の WebView に対して `inspect` → コンソールで `window.location.href = "chrome://crash"` を実行して `onRenderProcessGone(didCrash=true)` を再現。
   - 1〜2 回目は `action=recreate_now` で自動復旧し、60 秒以内の 3 回目でプロセスが終了せず `action=show_fallback_now` → `webview.fallbackUiShown` でネイティブフォールバック画面が表示されることを確認。
   - フォールバック画面表示中に `adb shell am force-stop com.mtsgi.vaunch` → 再起動しても 60 秒以内なら `crashLoopLocked=true` で即フォールバック画面に留まり無限ループしないことを確認。
   - 「ホームアプリ設定を開く」「Android 設定を開く」で設定画面へ脱出できること、および「再試行」タップで履歴クリア後に通常復旧することを確認。
   - バックグラウンド状態の再現: 他アプリを前面にした状態で `chrome://inspect` から同様にクラッシュさせ、`action=defer_until_start`（または 3 回目で `defer_fallback_until_start`）となり、ホーム復帰時の `onStart` で復旧／フォールバック遷移することを確認。

### 計測結果と未解決事項の記録

#### 既存の実測事実（Issue #1 時点）

- 標準ホーム（`ROLE_HOME`）への設定および実機動作に成功。
- アプリ一覧取得の単一実測例: `113件 / 46ms`（全件 `GET_META_DATA` 導入前の測定）。
- 通常のホーム復帰速度は体感上問題なし。
- ホーム復帰時に時々画面の再読み込みが発生し、復帰が遅くなる事象を確認（発生頻度は不定、原因未特定）。

#### Issue #2 改善後の実測結果

- **未確認（実機検証待ち）**: 改善前後の初回描画時間・操作可能までの時間・一覧取得時間・`dumpsys meminfo`・再読み込み頻度および実機での真因（プロセス LMK / WebView レンダラー終了 / 構成変更 / その他）は、本 PR の APK を実機（Pixel 10 Pro Fold / Pixel 6a）へ導入して計測した後に記録します。

#### 未解決事項・次回実機検証で確認すること

- 実機で発生していた「ホーム復帰時の時々の再読み込み」の主因が、以下のいずれに該当するかの確定:
  1. `configChanges` 未指定項目（`mcc`/`mnc`/`colorMode` 等）による `MainActivity` 再生成
  2. WebView レンダラープロセス終了（従来の未処理 `onRenderProcessGone` によるプロセス道連れ終了を含む）
  3. Android OS（LMK / メモリ制限等）によるアプリプロセス自体の終了（`process.exitHistory` で理由確定）
  4. 同一 WebView 内でのリロードや別タスク重複（`pageStartSeq` / `startKind=concurrent_activity` / `taskId` で判別）
- `onRenderProcessGone` のフォアグラウンド／バックグラウンド復旧および連続クラッシュ抑止時のネイティブフォールバック UI（「再試行」「ホームアプリ設定」「Android 設定」）の実機動作確認。
- キャッシュ併用＋`onCreate` 先読み＋WebAPK 概要再検証＋メタデータ遅延取得によるコールドスタート／再初期化時の体感および数値改善効果、ならびにログ出力に機微情報が含まれないことの実機確認。

## 確認状況

### 確認済み（開発環境 / 自動チェック）

- `vp run check`（Vize Corsa 型チェック・Vize lint・Oxlint・Vize fmt・Oxfmt）
- `vp test --run`（検索・並べ替え・WebAPK 判定・重複実行ガード・ローカルキャッシュ整合性・非同期競合制御・Perf サニタイズのユニットテスト）
- `vp build`（Vue 3.6 Pure Vapor ローカルバンドル出力）
- `npx cap sync android`
- `./gradlew testDebugUnitTest assembleDebug`（Android JUnit テスト：ログ無害化・プロセス横断クラッシュループ判定含む、および Debug APK 生成）

### 未確認（開発者による実機検証待ち）

- Pixel 10 Pro Fold / Pixel 6a 実機での全実機検証項目（通常復帰・長時間利用・メモリ負荷・折りたたみ開閉・ロック解除・プロセス終了後の `VaunchPerf` 実測、`chrome://crash` 等を用いた WebView レンダラー終了復旧・ネイティブフォールバック脱出確認、実機 Logcat のプライバシー確認、メモリ使用量計測、WebAPK 更新・削除時の再検証および遅延 `GET_META_DATA` 取得確認）
