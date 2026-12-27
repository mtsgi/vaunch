# Vaunch

Vaunch は Vue 3.6 Pure Vapor + Pure CSS + Capacitor（Android）で構成したミニマルな Android ホームランチャーです。
テキストと余白を主役とした日常利用向けのミニマル UI、通常アプリおよび Chromium WebAPK の列挙・起動・生メタデータ閲覧、ならびにホーム復帰時の再初期化診断基盤と起動パフォーマンス最適化を備えています。

- Application ID: `com.mtsgi.vaunch`
- アプリ名: `Vaunch`
- 対象 Issue: [#1](https://github.com/mtsgi/vaunch/issues/1), [#2](https://github.com/mtsgi/vaunch/issues/2), [#3](https://github.com/mtsgi/vaunch/issues/3), [#4](https://github.com/mtsgi/vaunch/issues/4), [#5](https://github.com/mtsgi/vaunch/issues/5), [#6](https://github.com/mtsgi/vaunch/issues/6), [#7](https://github.com/mtsgi/vaunch/issues/7), [#9](https://github.com/mtsgi/vaunch/issues/9), [#10](https://github.com/mtsgi/vaunch/issues/10), [#11](https://github.com/mtsgi/vaunch/issues/11), [#12](https://github.com/mtsgi/vaunch/issues/12)

## 採用バージョンと構成

| カテゴリ           | ツール / パッケージ                                       | 固定バージョン                                   | 備考                                                                                     |
| :----------------- | :-------------------------------------------------------- | :----------------------------------------------- | :--------------------------------------------------------------------------------------- |
| UI フレームワーク  | `vue`                                                     | `3.6.0-rc.16`                                    | Pure Vapor (`createVaporApp()`, `<script setup lang="ts" vapor>`)                        |
| 言語（Web）        | `typescript`                                              | `7.0.2`                                          | `strict: true`                                                                           |
| スタイリング       | Pure CSS                                                  | —                                                | CSS Custom Properties + `prefers-color-scheme` + CSS Grid/Flexbox（UI ライブラリ不使用） |
| 統合ツールチェーン | `vite-plus` (`vp`)                                        | `1.8.0`                                          | Vite 8.3.8 / Rolldown / Vitest 5.1.1 / Oxlint / Oxfmt                                    |
| Vue ツールチェーン | `@vizejs/vite-plugin` (`vize`)                            | `0.797.0`                                        | `@vizejs/vite-plugin/vite-plus` 経由で Vapor コンパイル・lint・型チェック・format        |
| パッケージ管理     | `npm`                                                     | Node 22 / npm 12                                 | `package-lock.json` をコミット                                                           |
| ネイティブブリッジ | `@capacitor/core`, `@capacitor/cli`, `@capacitor/android` | `8.6.2`                                          | Android のみ、ローカルバンドル (`webDir: 'dist'`)、`loggingBehavior: "none"`             |
| アプリ状態監視     | `@capacitor/app`                                          | `8.1.2`                                          | 復帰時 (`appStateChange`) の HOME 状態再取得・時計同期                                   |
| Android ビルド     | Gradle Wrapper / AGP / Kotlin                             | Gradle `8.14.3` / AGP `8.13.0` / Kotlin `2.2.21` | JDK 21 / `minSdk 24` / `compileSdk 36` / `targetSdk 36`                                  |
| CI                 | GitHub Actions (`voidzero-dev/setup-vp`)                  | `v1.22.0`                                        | PR / push / 手動実行で Debug APK を artifact 保存                                        |

### 画面構成と基本操作（Issue #3 / #4 / #5 / #6 / #7 / #9 / #10 / #11 / #12）

- **ホーム画面 (`HomeScreen`)**: 左揃えの大きな横並び時計（秒なし・分単位更新・バックグラウンド抑制）と曜日付き日付（それぞれ独立してタップ起動可能。外観は変えず押下中のみ控えめな視覚フィードバック、長押し／スワイプ／マルチタッチ／領域外離しでの誤起動を防止、無効設定時や壁紙プレビュー内は完全非操作。起動不能・失敗時は既存のインラインバナーで「設定を開く」「閉じる」を案内）、お気に入り一覧（見出しなし・0 件時は非表示・配置は上寄り／中央／下寄りから設定可能・初期値下寄り、多数登録時は先頭見切れのない安全スクロール＋上スワイプ共存）、右上の歯車ボタン（設定）、下部中央の全アプリボタン。空白領域の上スワイプでアプリドロワー、空白領域の長押しで設定を開きます。600 CSS px 以上では時計・日付とお気に入りを 2 カラム横並びで配置します。ホームのお気に入りアイコンは最優先で非同期取得します。背景モードは「単色（初期値）」と「Android 壁紙」を切替可能で、Android 壁紙表示時は壁紙用文字色（自動／白／黒）とオーバーレイ（自動／手動 0〜100%）を適用します。
- **全画面アプリドロワー (`AppsScreen`)**: 下から CSS `transform` でスライド表示（`prefers-reduced-motion` 対応）。常に不透明なテーマ背景を使用します。ヘッダーはアプリ件数と閉じるボタンのみ、下部に検索欄を固定配置。通常時は `A〜Z`・`日本語`・`その他` のグループ分け（600 CSS px 以上はグループ内 2 列・行優先）、検索中は見出しを省略し `完全一致 > 前方一致 > 部分一致 > パッケージ名一致` でランク付けして先頭候補を強調表示します。`Enter` で先頭候補を起動（空クエリ・0 件・日本語 IME 変換確定中は起動しない）。起動成功時はホーム画面へ戻して検索状態をリセットし、起動失敗時はエラー表示＋一覧再取得で復旧します。ドロワーが実際に開いている間のみ `IntersectionObserver`（`rootMargin: 240px 0px`）で可視行・近傍行のアイコンをマイクロバッチ遅延取得します。
- **長押し操作シート (`AppActionSheet`)・アプリメタデータインスペクター画面 (`AppMetadataScreen`)**: アプリ行の長押し（またはキーボード `Shift+F10` / TalkBack 代替導線）で下部操作シートを開き、「お気に入りに追加／解除」（タップで即時反映＋シート自動閉じ・ドロワー状態維持）、Android 標準のアプリ情報画面（`LauncherApps.startAppDetailsActivity`）、Vaunch 独自の開発者向けメタデータインスペクター画面を実行できます。ホーム画面起点の操作シートでは背面に壁紙を維持しつつ操作シート本体を不透明とし、メタデータ閲覧画面は不透明なテーマ背景へ切り替えます。操作シート・メタデータ画面でも共通のアイコン表示（`32px`）を利用します。メタデータ画面は「基本情報」「メタデータ」「WebAPK（対象のみ）」「JSON」のタブ構成で、バージョン名／コード・Min/Target SDK・初回インストール／最終更新日時・インストール元・型付き `GET_META_DATA`（600 CSS px 未満は縦積みリスト、600 CSS px 以上はテーブル表示）・大小文字無視の検索＋型フィルター・長い値の個別展開／折りたたみ・項目単位（キー／値／項目 JSON）および全体統合 JSON のコピー・WebAPK 拡張情報と妥当な色値のみの色見本を提供します。閲覧中に対象アプリが更新された場合は選択タブ・検索・型フィルターを維持して自動再取得し（他アプリ更新では再取得しない）、対象アプリが削除・無効化・起動 Activity 変更・可視性制約により利用不可となった場合は専用画面に理由を表示して旧データをクリア・コピー等を無効化します。
- **設定画面 (`SettingsScreen`)・お気に入り管理画面 (`FavoritesSettingsScreen`)・時計/日付のタップ動作設定画面 (`HomeTargetSettingsScreen`)・背景設定画面 (`BackgroundSettingsScreen`)・壁紙プレビュー画面 (`WallpaperPreviewScreen`)・外観設定画面 (`AppearanceSettingsScreen`)**: 実装済みのカテゴリ（`ホーム画面`、`外観`、`ランチャー`、`開発・診断`、`Vaunch について`）を Vaunch 独自のミニマルデザインで提供します。`ホーム画面` ではお気に入り配置の 3 択切替、専用子画面「お気に入りの管理」（上へ／下へボタンによる並べ替え・即時解除・利用不可アプリの表示）、専用子画面「時計のタップ動作」および「日付のタップ動作」（`自動`／`アプリ指定`／`無効`、手動指定は通常アプリ・WebAPK を含む全起動可能アプリから検索選択、指定アプリ利用不可時は設定保持＋自動選択フォールバック＋再インストール時自動復帰）、および専用子画面「背景」（単色／Android 壁紙の切替、実際の壁紙を使った専用プレビュー画面での文字色・オーバーレイ調整、Android 標準の壁紙変更画面への導線）を提供します。プレビュー中の調整はドラフトとして扱い、適用押下時のみ永続化します（キャンセル／Back／明示的 HOME で破棄、通常復帰や回転・折りたたみ開閉では維持）。`外観` では専用子画面「設定 > 外観」からテーマ（システム連動／ライト／ダーク）、ホーム・アプリ一覧の個別サイズ（小／中／大）、アダプティブアイコンのマスク形状（端末標準／角丸／円形）、アクセントカラー（8 色プリセット・カラーピッカー・HEX `#RRGGBB` 入力・既定色 `#42B883` 戻し）、および外観一括リセット（2 段階確認、お気に入り・背景・時計/日付設定は保持）を即時反映・永続化できます。共通設定永続化基盤はスキーマ `v4`（`v1/v2/v3 → v4` 自動移行、Android `SharedPreferences` 正本＋`localStorage` 初回描画ミラー、初期読込前操作キュー再適用、未来バージョン `v5+` 保護、破損復旧、保存失敗時の再試行／元に戻す）で端末内保存します。`開発・診断` ではアプリ一覧の手動更新に加え、「アイコンキャッシュをクリア」、メモリ／ディスクキャッシュ使用量、「自動更新」の監視状態・自動同期回数、および非機微な「壁紙状態」を確認できます。

### 設計上の意図的な調整点と互換性メモ

1. **Pure Vapor + Pure CSS 構成（Router / Pinia / UI フレームワーク不使用）**
   - バンドルサイズと起動時間を最小化するため、Vue 標準のリアクティビティと Pure CSS で画面遷移・テーマ・レスポンシブを実装しています。
2. **アプリアイコンの非同期・遅延取得と専用仮想ルート配信（#7 / #9）**
   - `getApps()` 時の全件アイコン一括取得や Base64 転送を避け、専用ネイティブスレッドプール（`vaunch-icon-worker` 2 スレッド）で `LauncherActivityInfo.getBadgedIcon()`（`DENSITY_XXXHIGH`）から `128×128 px` 透過付き WebP（品質 90）を生成します。
   - `@capacitor/android@8.6.2` の `Bridge.setWebViewClient` を利用した最小拡張 `VaunchBridgeWebViewClient` が、厳密な Origin（`scheme` / `host` / `port` / `userInfo`）・`GET`・非メインフレーム・ハッシュパス検証（`^/_vaunch_icon_/([0-9a-f]{32})\.webp$`）のもとでネイティブキャッシュから直接配信します（応答ヘッダ: `Cache-Control: private, max-age=86400`、404 は `no-store`）。URL に `?g=<cacheEpoch>&r=<entryRevision>` を付与することでキャッシュ削除・強制再生成・アプリ更新時の WebView キャッシュ整合を保証しています。
   - ネイティブ 2 層キャッシュ（L1: エンコード済み `ByteArray` `LruCache` 2 MB・`onTrimMemory` 連動解放 / L2: `cacheDir/vaunch_icons/` 8 MB・500 件・80% ウォーターマーク LRU ＋ ハッシュのみの軽量永続インデックス `index.v1`）と一時ファイル原子的リネーム（リネーム失敗時は完成ファイルへ直接上書きせず、配信時も WebP ヘッダとサイズ整合を検証）を備えています。
   - `AdaptiveIconDrawable` は既定で OS 標準マスク（`system`）を尊重しつつ、「設定 > 外観」から `system` / `rounded` / `circle` を切替・永続化できます（起動時は設定ミラーの形状で `IconLoader` を初期化し二重取得を防止、サイズ・テーマ・アクセント変更時はアイコンキャッシュを再生成しません）。サイズ調整は CSS 変数（ホーム `20/24/28px`・ドロワー `18/22/26px`・操作シート `32px`）で行い、オリジナルカラーアイコン自体は変更しません。
3. **Vize Corsa 型チェッカーと `createVaporApp` の型互換性（暫定対応）**
   - `@vizejs/vite-plugin@0.797.0` のコンパイラは `<script setup lang="ts" vapor>` を `defineVaporComponent(__vapor: true)` として正しく Vapor 出力しますが、型チェッカー（Corsa 仮想プロジェクト）は `.vue` モジュールのエクスポート型を通常の VDOM コンポーネント型として生成します。
   - このため `src/main.ts` のみ `App as unknown as Parameters<typeof createVaporApp>[0]` の明示的な型適合を行っています。Vize 側の Vapor 型出力対応後に削除可能です。
4. **アプリの追加・削除・更新の自動検知と配信保証（#5）**
   - `VaunchApplication.onCreate()` でプロセス単位シングルトン（`PackageChangeMonitor`）として `LauncherApps.Callback`（`Added` / `Removed` / `Changed` / `Available` / `Unavailable` / `Suspended` / `Unsuspended`、現在のユーザープロファイル限定・自パッケージ除外）を 1 回登録します。常駐サービスや定期ポーリングは導入せず、登録失敗時は限定的なライフサイクル境界でのみ再試行します。
   - ネイティブ側で Ack 付き未反映ジャーナル（`PackageChangeAggregator`）を保持し、`notifyListeners("appsChanged", ...)` の成功だけを反映完了とみなさず、JS 側で一覧反映・キャッシュ無効化が完了した後の `ackAppsChanged({ seq })` まで未反映変更を保持します。WebView レンダラー終了・再生成や `onStart()` 非経由の復旧、Push と初期回収（`consumePendingAppsChanged`）の順序逆転でも変更パッケージを取りこぼしません。
   - フォアグラウンド中（`onStart`〜`onStop`、折りたたみマルチウィンドウ含む）は 350ms デバウンス（最大待機 1500ms、`onPackagesUnavailable(replacing=true)` 単独時は 1000ms 猶予）で 1 バッチへ集約して Push し、バックグラウンド中は WebView を起こさずネイティブ側に集約保留して復帰時に 1 回だけ同期します（変更なしの通常 HOME 復帰では一切再取得しません）。
   - 一覧本体は single-flight の正規全件再同期（`getApps`）としつつ、アイコンキャッシュはネイティブ 2 段階無効化（同期の世代加算・旧 L2 再利用/配信遮断＋非同期の旧世代限定 L2 削除）と JS のパッケージ単位無効化（`IconLoader.invalidatePackages`）、WebAPK 概要と生メタデータも変更パッケージ単位に限定します（`AppsSyncCoordinator` が未完了 WebAPK 再検証を保持するため、無関係な通常アプリ更新による途中破棄でも漏れなく再開し、通常アプリのみの変更時は不要な WebAPK 再取得を行いません）。
   - 自動更新失敗時は既存一覧を保持したままフォアグラウンド中のみ最大 2 回（1s → 3s）バックオフ再試行し、全失敗時のみエラーバナー表示＋未反映状態を保持して次回フォアグラウンド復帰時に 1 回再同期します。
5. **システムバー・Edge-to-Edge・WindowInsets の一元制御（#6）**
   - Capacitor 8.6.2 の組み込み `SystemBars` は `insetsHandling: "disable"` とし、API 24〜36 全域の Edge-to-Edge 有効化・バー配色/コントラスト・`WindowInsets` 計算・WebView CSS 注入を Vaunch 独自の `SystemUiCore` / `SystemUiController` へ一元化しています（`SystemBars.initSystemBars()` / `handleOnConfigurationChanged()` の固定スタイル上書きに対して同一フレーム／直後キューで確定再同期）。
   - XML テーマ（`values/bools.xml`, `values-night/bools.xml`, `values/colors.xml`, `values-night/colors.xml`, `values/styles.xml`〜`values-v31/styles.xml` の `Base.VXX.*` 継承）と `MainActivity.load()` 内の `super.load()` 前段での `WebView` 背景色設定により、起動直後〜初回描画の白／黒点滅を防いでいます。API 24〜25 のライトモード（OS 仕様により白ナビアイコン固定）では保護スクリム `#B30F1115`（70% 白アイコンで WCAG AA 4.58:1）を適用し、ライトモード操作シートの `--scrim` は `rgba(15, 17, 21, 0.25)`（AOSP 60% 黒アイコンで 4.64:1）としてアイコン色フリッカーなしで視認性を確保しています。
   - `android.R.id.content` 上の単一リスナーでドック IME 高さのみネイティブ bottom パディングへ適用し（API 24〜29 / OEM 側で `DecorView` と `contentRoot` の一方または双方が事前縮小された場合も含め `osAlreadyShrunkPx` を差し引いて二重パディングを防止）、子 WebView へは OS 事前縮小分＋ネイティブパディング分の `insets.inset(...)` と API 29+ `Type.ime()` 非可視化を再計算時も含めて整合配信します。これにより WebView >= 139 の `visualViewport` 二重縮小と浮動 IME 時のナビバー余白消失を回避します。Web 側（`src/launcher/viewport.ts`）は Native 優先・ピンチズーム除外・IME 閉鎖直後の遅延抑止（残留余白ゼロ）を維持しつつ、Native IME 検出失敗による継続的な `visualViewport` 縮小時はフォールバックを有効化します。
   - `InsetsInjectionCoordinator` が `(webViewGen, pageGen, attemptId)` で注入を追跡するため、同一 Insets 値でも新ページ・WebView 復旧時は必ず再注入し、DOM 準備前（`"no_dom"`）や有効な WebView での一時的な `evaluateJavascript` 例外時は `inFlight` を解除して限定リトライ（破棄済み WebView への再試行は抑止）、古い非同期コールバックは破棄します。OS の `Type.systemGestures()` / `systemBars()` / `displayCutout()` 由来の動的端除外インセット（`--vaunch-gesture-*`）を `HomeScreen` へ連携し、`setSystemGestureExclusionRects` を使わずに OS 端ジェスチャーを尊重します。
   - ネイティブフォールバック UI も保存済みテーマ（システム連動／ライト／ダーク）および補正済みアクセントカラーと `onConfigurationChanged`・Edge-to-Edge Insets・最大カード幅（560dp）へ追従します。壁紙透過モードは `#10`、ジェスチャー割当・通知パネル連携は `#13` の責務とし、`SystemUiAppearanceSpec` / `SystemUiController.setSurfaceOverrides` / `getEdgeInsets` を拡張境界として維持しています。
6. **外観カスタマイズ・コントラスト自動補正・非再生成テーマ同期（#9）**
   - テーマ切替には `AppCompatDelegate.setDefaultNightMode` や `UiModeManager.setApplicationNightMode` を使用せず、`SystemUiController.setThemeMode`（`SYSTEM` / `LIGHT` / `DARK`）と CSS `data-theme` / カスタムプロパティ更新のみで即時反映することで、Activity・WebView・Vue の再生成とアプリ一覧再取得を完全に防いでいます。`applyNativeAppearance` は UI スレッド上での実適用完了後にのみ resolve し（Activity 利用不可時は `ACTIVITY_UNAVAILABLE` で reject）、JS 側の単一フライト制御（`nativeAppearanceSync.ts`）が成功後のみ同期済みキーを更新して高速切替・元に戻す操作・通常復帰時の再試行でも最新外観へ収束させます。
   - コールドスタート時は `VaunchApplication.onCreate()` で `SharedPreferences` を事前ウォームアップし、`MainActivity.onCreate()` で `#2` のバックグラウンド先読みを先行開始した上で `SettingsStore` 正本から外観設定を同期抽出（`native.bootAppearance` で `readUs`/`parseUs`/`totalUs` を計測）します。抽出した正本外観をネイティブ起動背景・WebView 背景・システムバーへ適用すると同時に、`WebViewCompat.addDocumentStartJavaScript`（非対応 WebView は `onPageCommitVisible` フォールバック）経由で WebView へ連携するため、`localStorage` ミラーの欠損・破損・ズレ時でも初回描画テーマを一致させます。なお Android の OS 仕様により、`Activity.onCreate()` より前に OS が描画するスプラッシュ画面（`windowSplashScreenBackground`）のみ OS テーマ連動となり、それ以降の描画から保存済みテーマへ一致します。
   - アクセントカラーはユーザーの指定色（`#RRGGBB`、既定 `#42B883`）を生値保存しつつ、Web（`src/launcher/appearance.ts`）および Android（`SystemUiCore.resolveAccentPalette`）で同一の HSL 明度二分探索を行い、通常背景・サーフェス背景・エラー/警告バナー背景および押下時の `--accent-soft` 合成背景とボタン文字（`--accent-text`）で 4.5:1 以上、非テキスト UI 識別（`--surface-hover` 等）で 3:1 以上を満たすよう自動補正します。カラーピッカーはドラッグ中即時プレビューし確定時（`change`）のみ永続化、HEX 入力は `maxlength` による暗黙の切り詰めを行わず 8 桁 HEX 等の不正値をエラー表示して保存しません。
7. **Android 壁紙表示・透過ウィンドウ制御・API 24〜36 OS 差への対応（#10）**
   - 壁紙画像の直接取得・保存・追加 Android 権限（`READ_EXTERNAL_STORAGE` / `READ_MEDIA_IMAGES` / `SET_WALLPAPER` / `QUERY_ALL_PACKAGES` 等）は一切導入せず、`FLAG_SHOW_WALLPAPER` と `PixelFormat.TRANSLUCENT`、および `Window` / `DecorView` / `contentRoot` / Capacitor `CoordinatorLayout` / `WebView` の背景透過を組み合わせて、OS が描画する静止画壁紙・ライブ壁紙を背後に直接表示します（起動テーマへ `android:windowIsTranslucent` は付与しません）。
   - **保存設定・プレビュードラフト・ネイティブ実効状態の 3 層分離**: `settings.background`（永続化正本）、`wallpaperPreviewDraft`（未適用のプレビュー編集中状態）、およびネイティブ側 `applyNativeAppearance` の戻り値（`effectiveSurfaceMode` / `wallpaperSupported` / `unavailableReason`）を分離しています。壁紙非対応端末・Web 環境・実行時ウィンドウ透過エラー時は保存設定を消去せず、Web 側も含めて即座に安全な不透明単色背景へフォールバックします。また起動直後の非同期壁紙色取得前の暫定配色（`WallpaperCore.resolveBootWallpaperUi` ↔ `wallpaper.ts`）をネイティブ側システムバーと Web 側初回描画で一致させています。
   - **壁紙種別 3 状態と自動オーバーレイ視認性**: `getWallpaperInfo()` の `null` や例外を静止画と断定せず、`static` / `live` / `unknown` の 3 状態で管理します（API 34+ は `<queries>` に `WallpaperService` を宣言して判定し、取得失敗時も壁紙表示自体は継続）。自動オーバーレイは色情報取得可能時は輝度・分散に応じて調整し、色情報取得不能時（API 24〜26 または `WallpaperColors == null`）は白文字 `#FFFFFF` に対して純白壁紙上でも WCAG 2.1 AA 4.5:1 以上を確保する黒 `54%`（手動黒文字 `#111317`＋自動オーバーレイ時は純黒壁紙上で 5.8:1 以上の白 `56%`）＋控えめな文字影へフォールバックします（手動指定 `0〜100%` は尊重）。ただし写真等の局所的な高コントラスト箇所までは OS 色情報単体で保証できないため、設定画面および 0% 手動指定時に注意案内を表示します。
   - **ドロワー遷移と監視ライフサイクルの堅牢化**: `DrawerSurfaceTransitionController` により、ドロワー開閉アニメーション中は透過を維持し展開完了後は不透明へ切り替えつつ、`transitionend` 未発火時の安全タイマー、`prefers-reduced-motion` 即時確定、高速開閉キャンセル、画面回転・折りたたみ開閉・IME 時の強制確定で透過状態の取り残しを防ぎます。`WallpaperMonitorCoordinator` は `monitorEpoch` / `requestGen` / 破棄フラグで Activity 再生成・WebView 復旧・監視停止後の遅延コールバックを破棄します。

   | Android API 範囲                         | 壁紙色情報・明暗ヒント                                                                               | 壁紙変更検知                                                                                           | ライブ壁紙タッチ転送制御                                                                                                                                       | 壁紙種別判定（`static`/`live`/`unknown`）                                                                       | 既知の制約・挙動                                                                   |
   | :--------------------------------------- | :--------------------------------------------------------------------------------------------------- | :----------------------------------------------------------------------------------------------------- | :------------------------------------------------------------------------------------------------------------------------------------------------------------- | :-------------------------------------------------------------------------------------------------------------- | :--------------------------------------------------------------------------------- |
   | **API 24〜26**                           | `WallpaperColors` 非公開のため利用不可（安全既定の自動オーバーレイ 54%/56%＋文字影へフォールバック） | フォアグラウンド中のみ動的 `ACTION_WALLPAPER_CHANGED` レシーバー＋通常復帰時 `getWallpaperId` 差分取得 | 公開 API なし。プライバシー優先で不透明画面（設定・メタデータ・展開完了後ドロワー）では `FLAG_SHOW_WALLPAPER` を解除（ホーム／プレビュー表示中は OS 既定挙動） | `getWallpaperInfo()` 非 null → `live`、非例外 null かつ有効 ID → `static`、その他 → `unknown`                   | API 24〜25 の白ナビアイコン固定端末では `#6` の保護スクリム `#B30F1115` を継続適用 |
   | **API 27〜29**                           | `getWallpaperColors(FLAG_SYSTEM)` の `primary` / `secondary` / `tertiary` 重み付き輝度・分散から判定 | `OnColorsChangedListener`（`FLAG_SYSTEM` 限定、120ms デバウンス）＋復帰時差分更新                      | 同上（不透明画面では `FLAG_SHOW_WALLPAPER` を解除してタッチ転送を抑止）                                                                                        | 同上                                                                                                            | 色ヒント未導入 API のため代表色パレットから明暗を推定                              |
   | **API 30〜33**                           | API 31+ は `HINT_SUPPORTS_DARK_TEXT` を優先（API 30 はパレット輝度判定）                             | 同上                                                                                                   | 同上（不透明画面では `FLAG_SHOW_WALLPAPER` を解除）                                                                                                            | パッケージ可視性制約（`QUERY_ALL_PACKAGES` 不使用）のため、非 null のみ `live`、null/例外は保守的に `unknown`   | 種別が `unknown` でも壁紙表示・色判定は正常継続                                    |
   | **API 34〜36**（Pixel 10 Pro Fold 含む） | `HINT_SUPPORTS_DARK_TEXT`＋パレット輝度・分散                                                        | 同上                                                                                                   | 公開 API `WindowManager.LayoutParams.setWallpaperTouchEventsEnabled(false)` でタッチ転送を無効化                                                               | `<queries>` の `WallpaperService` 宣言＋`getWallpaperInfo(FLAG_SYSTEM)` により `static`/`live`/`unknown` を判定 | `Activity.onCreate()` 前の OS スプラッシュ画面のみ XML テーマ色（OS 仕様）         |

8. **ホーム画面の時計・日付タップによる時計・カレンダーアプリ連携（#11）**
   - **オンデマンド解決・初回描画非ブロック**: 時計・カレンダーの候補検出はタップ時のみ実行し、起動時・初回描画・通常復帰時の負荷を増やしません。特定メーカー／特定アプリのパッケージ名ハードコード、非公開 API、追加権限（`QUERY_ALL_PACKAGES` / `SET_ALARM` / カレンダー権限等）、常駐サービスは一切使用しません。
   - **Android API 24〜36 公開 Intent による候補検出と通常ランチャー起動限定**:
     - カレンダー候補: Tier 0 `ACTION_MAIN` + `CATEGORY_APP_CALENDAR`（selector 併用）、Tier 1 `ACTION_VIEW` + `content://com.android.calendar/time/0`（API 33+ は `PackageManager.ResolveInfoFlags` を使用）。
     - 時計候補: Tier 0 `AlarmClock.ACTION_SHOW_ALARMS`、Tier 1 `AlarmClock.ACTION_SHOW_TIMERS`（API 26+）、Tier 2 `AlarmClock.ACTION_SET_ALARM` を候補パッケージ検出のみに使用。
     - いずれも `android` / `ResolverActivity` / `ChooserActivity` 等のシステムリゾルバを除外し、検出したパッケージを `LauncherApps.getActivityList(packageName, userHandle)` で通常ランチャー Activity（`CATEGORY_LAUNCHER`）へ変換した上で `LauncherApps.startMainActivity()` により起動します。アラーム画面への直接遷移は行わず、通常ランチャー Activity が見つからない場合は候補なし（`NO_CANDIDATE`）としてホーム画面インラインバナーから手動設定を案内します。
     - 複数候補がある自動選択時もアプリ選択ダイアログは表示せず、`既定ハンドラ > システムアプリ > 決定論的順（packageName / componentName）` で 1 件を決定します。
   - **手動指定のネイティブ最終確認と最大 1 回の自動フォールバック**: 手動指定（`mode: "app"`）時は JS 側のキャッシュ状態（`available` / `unavailable` / `unknown`）にかかわらず常に `preferredComponentName` をネイティブ側へ渡し、`LauncherApps` の実在確認を最終正本とします。存在確認で不在（`NotFound`）が確定した場合、および存在確認直後にアプリが消失した競合（`APP_NOT_FOUND`）に対してのみ設定を保持したまま最大 1 回自動選択へフォールバックし、同一 `componentName` が再インストールされた際は元の指定先へ自動復帰します。存在確認・起動時の `SecurityException`（`SECURITY_ERROR`）や一時的なシステムエラー（`TARGET_CHECK_FAILED`）、`ACTIVITY_NOT_FOREGROUND` / `LAUNCH_CANCELLED` では自動フォールバックしません。
   - **誤起動防止・ネイティブキャンセル・起動競合制御**: 時計・日付は外観を変えず独立したタップ対象（`createSafeTapController`）とし、日付の `::after` 透過拡張領域も含めたヒット境界整合（`computeExpandedHitRect`）を保ちつつ、長押し（500ms 以上）・領域外離し・移動・別要素またぎマルチタッチ・`pointercancel`・`lostpointercapture` での誤起動を防止します。時計領域からの上スワイプでドロワーを開いた際は既存のゴーストクリック保護を再利用し、全起動経路を単一の `AppLaunchCoordinator` で排他制御します。さらにネイティブ側では候補解決を専用ワーカースレッドで実行し、解決中の設定・ドロワー遷移（`cancelHomeTargetLaunch`）や明示的 HOME Intent（`dispatchHomeIntent`）で `HomeTargetLaunchCancelGate` を即時キャンセルした上で、最終キャンセル判定・Activity 適格判定（`RESUMED` かつ `hasWindowFocus`）・`startMainActivity` をメインスレッド上で原子的に実行します。なお JVM 単体テスト（`HomeTargetCoreTest`）はフレームワーク非依存の候補選定・キャンセル・フォールバック判定ロジックのみを検証しており、実際の `PackageManager` / `LauncherApps` / `<queries>` 挙動は Android 実機での検証が必要です。

9. **アプリメタデータ閲覧機能の拡張・開発者向けインスペクター（#12）**
   - **オンデマンド取得と単一セッション解放**: メタデータ詳細は閲覧画面を開いた時のみバックグラウンドワーカーで取得し、`getApps()` の初回一覧取得や起動クリティカルパスへは追加しません。`MetadataSessionController` により現在閲覧中の単一セッションのみ保持し、閉じる／Back／明示的 HOME／対象アプリ切替／アンマウント時に取得結果・検索語・型フィルター・展開状態・コピー通知を即座に解放します（履歴・永続キャッシュは追加しません）。
   - **型付き構造化データ・精度保護・安全上限**: `MetadataInspectorCore` により `String` / `CharSequence` / `Boolean` / `Byte` / `Short` / `Integer` / `Character` / `Long`（64-bit 10 進文字列で JS 精度損失を防止）/ `Float`・`Double`（`NaN`・`±Infinity` を非有限状態＋`raw` 文字列で安全表現）/ `null` / 配列・List・`ByteArray` / ネスト `Bundle` を配列エントリ形式で構造化し、`__proto__` / `constructor` 等の特殊キー衝突を構造上排除しています。未知型には `toString()` を呼ばず `unsupported`、読取例外や循環参照は `unavailable`、Bundle 全体 unparcel 失敗は空メタデータと区別して `status: "unavailable"` で表現します。
   - **リソース参照の厳密照合**: `PackageManager.getResourcesForApplication`＋`AssetManager.openXmlResourceParser("AndroidManifest.xml")`（公開 API・20,000 イベント上限）で `<application>` 直下 `<meta-data>` の一意な `android:resource`（`android:value` なし）を解析し、実際の `Bundle` 内 `Int` 値と完全一致する場合のみ `resourceRef` を補足します（重複宣言・split APK 差分・値不一致・偶然の一致では元の `Integer` のみ保持）。
   - **安全上限と表示折りたたみの分離**: 従来の 512 文字無言切り詰めを撤廃し、明示的な取得上限（1 文字列 `16,384` 文字・サロゲートペア非分断、トップレベル `500` 件、ネスト Bundle `100` 件、配列/List `100` 要素、`ByteArray` `256` バイト、深度 `6`、最終シリアライズ JSON `262,144` bytes UTF-8、WebAPK ワイヤ重複なし、クリップボード転送 `393,216` bytes UTF-8・超過時は圧縮 JSON 自動フォールバック）を適用し、上限到達位置と省略件数を UI・JSON の双方に明示します。表示上の折りたたみ（`160` 文字超または `3` 行超／構造化 `3` 項目超）はプレゼンテーション専用であり、コピーおよび統合 JSON には常に取得済み全文を使用します。
   - **更新・削除・競合制御とプライバシー保護**: `AppsSyncCoordinator` の `metadataGlobalGeneration` 分離により他アプリ更新時の進行中メタデータ誤破棄とローディング固着を防止し、閲覧中対象アプリの更新時のみ選択タブ・検索・型フィルター・展開状態を維持して自動再取得します。対象コンポーネントが正規一覧から消失した際は `checkPackageAvailability` により `uninstalled` / `removed_or_restricted` / `disabled` / `activity_changed` / `no_launcher_activity` / `visibility_restricted` を区別して専用画面へ遷移し旧データをクリアします（一覧取得失敗や一時エラーは削除と誤判定しません）。さらに `capacitor.config.ts` で `loggingBehavior: "none"` を設定し、Debug ビルドを含めて Capacitor 標準ブリッジログから生メタデータ・クリップボード内容が出力されないようにしています。

   | Android API 範囲                         | バージョンコード                               | Min SDK                                    | インストール元 (`installSource`)                                      | 削除・利用不可判定の境界                                                                                           |
   | :--------------------------------------- | :--------------------------------------------- | :----------------------------------------- | :-------------------------------------------------------------------- | :----------------------------------------------------------------------------------------------------------------- |
   | **API 24〜27**                           | `PackageInfo.versionCode`（32-bit→文字列）     | `ApplicationInfo.minSdkVersion`（API 24+） | `getInstallerPackageName` のみ                                        | `NameNotFoundException` を `uninstalled` 判定可                                                                    |
   | **API 28〜29**                           | `PackageInfo.longVersionCode`（64-bit 文字列） | 同上                                       | 同上                                                                  | 同上                                                                                                               |
   | **API 30〜32**                           | 同上                                           | 同上                                       | `getInstallSourceInfo`（`installing` / `initiating` / `originating`） | パッケージ可視性制約のため `onPackageRemoved` なしの `NameNotFoundException` は `removed_or_restricted` として明示 |
   | **API 33**                               | 同上（`PackageInfoFlags` 使用）                | 同上                                       | 同上＋`packageSource`                                                 | 同上（クリップボードは OS 標準確認表示と併用）                                                                     |
   | **API 34〜36**（Pixel 10 Pro Fold 含む） | 同上                                           | 同上                                       | 同上＋`updateOwnerPackageName`                                        | 同上（折りたたみ開閉 `<600px` ↔ `>=600px` で状態維持）                                                             |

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
  - Back 操作は IME が表示中なら OS / `WindowInsetsControllerCompat` で IME のみを閉じ、IME 非表示時は JS 側へ通知して `操作シート → メタデータ閲覧画面 → 壁紙プレビュー → 背景設定／お気に入り管理／時計・日付のタップ動作設定／外観設定 → 設定画面 → ドロワー` の順に閉じます（壁紙プレビューから Back した場合は未適用ドラフトを破棄します）。ホーム画面では何もしません（Activity を終了しません）。
  - 明示的な HOME Intent（`!isInOnCreate && CATEGORY_HOME`）のみホーム画面へ戻して検索・ドロワー・未適用プレビュードラフトをリセットします（JS リスナー登録前のイベントは短時間保留・初期同期で回収し、Activity 再生成や期限切れイベントによる不要リセットを防止）。
  - 通常の Activity 復帰（ロック解除、タスク切替、Android アプリ情報画面や OS 壁紙変更画面からの復帰等）では画面・検索・スクロール・壁紙プレビューの編集中ドラフトを維持し、アプリ一覧再取得は行いません（壁紙利用中・背景設定／プレビュー表示中のみ壁紙状態を 1 回同期します）。
- **一覧の更新タイミング**: 初回起動時（`onCreate` 先読み＋マウント時同期）・`LauncherApps.Callback` によるアプリ追加/削除/更新/利用可能状態変化の検知時（デバウンス集約＋バックグラウンド保留）・設定画面の手動更新押下時・アプリ起動失敗からの復旧時のみ `getApps()` を実行します。変更のない通常の HOME 復帰・画面切替・背景切替・画面サイズ変更（折りたたみ開閉等）ではアプリ一覧再取得や Vue 再マウントを行いません。
- **端末内キャッシュと WebAPK 再検証**: 軽量なアプリ一覧（`GET_META_DATA` を除いた基本情報と WebAPK サマリ）のみ `localStorage` (`vaunch.apps.cache.v1`) に保存し、再初期化時の初回描画を即時化します。スキーマ検証・有効期限（24 時間、ネイティブ確認成功時に 1 時間間隔で更新時刻をリフレッシュ）・破損時自動破棄を行い、初回描画後にインストール済み全 WebAPK の概要情報を再検証して更新・項目削除を反映します（一時失敗 `status=error` は既存キャッシュを保持し、正常な空メタデータ `status=ok` / 不在 `status=not_found` と区別）。自動検知時は変更・追加された WebAPK のみを対象に再検証し、無関係な通常アプリ更新で進行中の再検証が破棄された場合も未完了ターゲットを保持して次回完了時に自動再開します。世代管理 (`AppsSyncCoordinator`) により、非同期の概要取得・詳細取得と手動更新・自動同期が競合しても古いレスポンスで新しい状態を上書きしません。
- **詳細メタデータの遅延取得**: 初回 `getApps()` では全アプリへの `PackageManager.GET_META_DATA` IPC を行わず、`LauncherApps.getActivityList()` のみ実行します。WebAPK の `startUrl` / `scope` / `themeColor` は初回描画後に WebAPK のみ対象で遅延再検証し、操作シートからメタデータ閲覧画面を開いた時のみ対象パッケージ単体の `GET_META_DATA` をオンデマンド取得します。
- **WebView レンダラー終了時の安全な復旧とクラッシュループ対策**: `WebViewListener.onRenderProcessGone` で常に `true` を返し、アプリプロセス強制終了→ホーム自動再起動による無限ループを防ぎます。終了済み `WebView` とそれに紐づく Capacitor `Bridge`・`SystemUiController` の参照・パディングおよび `WallpaperMonitor` の監視を即座に切り離して破棄し、以後のライフサイクルが破棄済み `WebView` へアクセスしないようにします。OS によるメモリ回収 (`!didCrash`) は回数計上せず自動復旧し（フォアグラウンド時は即時 `recreate()`、バックグラウンド時は次回 `onStart()` まで遅延）、レンダラー自体のクラッシュ (`didCrash`) は `SharedPreferences` でプロセスをまたいで直近 60 秒間の発生回数を追跡します。連続クラッシュ上限（60 秒内に 3 回目）到達時は `BridgeActivity.load()` での WebView 起動も抑止し、壁紙透過フラグを強制解除した不透明なネイティブフォールバック画面（システム／保存済みライト・ダーク連動）で「再試行」「ホームアプリ設定を開く」「Android 設定を開く」の脱出手段を提供します。
- **システム連動および明示ライト／ダークテーマと背景色・システムバー統一（#6 / #9 / #10）**: Android リソース（`values/colors.xml` Light `#F8F9FA`、`values-night/colors.xml` Dark `#0F1115`、`values/bools.xml`・`values-night/bools.xml`、`values/styles.xml`〜`values-v31/styles.xml`）・`MainActivity.onCreate()`/`load()` の `SettingsStore` 同期復元・`SystemUiController.setThemeMode` / `setSurfaceOverrides`・`WebView` 背景色・システムバーアイコン色・フォールバック画面・`index.html` 同期スクリプト・CSS (`data-theme` / `data-surface` / `prefers-color-scheme`) を一貫連携させています。なお `UiModeManager.setApplicationNightMode` は使用しないため、OS テーマと異なるテーマや Android 壁紙を設定している場合でも `Activity.onCreate()` 前の OS スプラッシュ画面のみ XML テーマ色となります。
- **強制常駐の禁止**: Foreground Service やバッテリー最適化除外などによる強制常駐は行わず、Android によるプロセス／レンダラー終了を前提としています。
- **診断ログのプライバシー保護**: `VaunchPerf` および `VaunchWebApk` のいずれの診断ログにも、機微なアプリ名・パッケージ名・URL・メタデータ値・クリップボード内容・検索語・壁紙画像・生の例外メッセージは出力しません（件数・有無フラグ・所要時間・成功/失敗・省略フラグ・例外クラス名・識別子・非機微 Insets 数値・テーマ／背景モード名・壁紙種別区分・時計/日付ターゲット区分のみ記録）。また `capacitor.config.ts` で `loggingBehavior: "none"` を指定して Capacitor 標準ブリッジログによる引数・戻り値出力（メタデータ・クリップボード内容等）を抑止し、`PluginCall.reject` 経由でも例外オブジェクトや生メッセージを渡さない設計としています。
- **パッケージ可視性**: `QUERY_ALL_PACKAGES` や外部ストレージ／メディア／`SET_WALLPAPER`／`SET_ALARM`／カレンダー権限は一切追加せず、`ACTION_MAIN` + `CATEGORY_LAUNCHER`、OS 標準壁紙変更用 `ACTION_SET_WALLPAPER` / `ACTION_LIVE_WALLPAPER_CHOOSER`、API 34+ でのライブ壁紙種別確認用 `android.service.wallpaper.WallpaperService`、および時計・カレンダー候補検出用の最小公開 Intent（`CATEGORY_APP_CALENDAR` / `content://com.android.calendar` / `SHOW_ALARMS` / `SHOW_TIMERS` / `SET_ALARM`）の `<queries>` のみを `AndroidManifest.xml` に宣言しています。実機で列挙・候補検出漏れが発生した場合は記録して見直します。
- **WebAPK 識別**: `org.chromium.webapk.` プレフィックスによるヒューリスティック識別です。`PackageManager.GET_META_DATA` の具体的なキー・型・値および WebAPK 拡張項目は操作シートの「メタデータを表示」から確認できます。
- **後続 Issue の対象範囲**: ジェスチャーカスタマイズ・通知パネル連携（#13）。

### `AndroidManifest.xml` 設定の調査と方針（Issue #2 / #3 / #6）

| 属性                          | 設定値                                                                                                                                                                                                                            | Android / Capacitor 仕様上の挙動と判断                                                                                                                                                                                                                                                                                                                                                       |
| :---------------------------- | :-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | :------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `android:launchMode`          | `singleTask`                                                                                                                                                                                                                      | 維持。HOME Intent を既存タスクの `onNewIntent()` にルーティングし、Activity の重複生成を防ぐ。Capacitor `BridgeActivity.onNewIntent` は WebView を再読み込みしない。                                                                                                                                                                                                                         |
| `android:clearTaskOnLaunch`   | `true`                                                                                                                                                                                                                            | 維持。ルート Activity (`MainActivity`) の上に積まれた同一タスク内サブ Activity（例: `RoleManager` ダイアログ等）をホーム復帰時に整理する。ルート `MainActivity` 自体は再生成されない（AOSP `Launcher3` と同一）。                                                                                                                                                                            |
| `android:stateNotNeeded`      | `true`                                                                                                                                                                                                                            | 維持。ホーム画面向け標準設定。`onSaveInstanceState` を省略しクラッシュループを防ぐ。Capacitor 8 の `BridgeActivity` は `savedInstanceState == null` で正常起動し、`LauncherPlugin.requestDefaultHome` も AndroidX `ActivityResultLauncher` を利用するため互換性あり。なお `savedState` が常に `false` となるため、診断では `pid` / `proc` / `act` 連番でコールドスタートと再生成を識別する。 |
| `android:windowSoftInputMode` | `adjustResize`                                                                                                                                                                                                                    | 維持（#3 / #6）。`SystemUiController` が `android.R.id.content` の bottom パディング（OS 事前縮小分を差し引き）と子 `WindowInsets` での `Type.ime()` クリアを一元制御し、ドロワー下部検索欄をキーボード直上へ密着させつつ浮動 IME 時のナビバー余白と二重縮小回避を両立。                                                                                                                     |
| `android:configChanges`       | `orientation\|keyboardHidden\|keyboard\|screenSize\|locale\|smallestScreenSize\|screenLayout\|uiMode\|navigation\|density\|mcc\|mnc\|fontScale\|fontWeightAdjustment\|layoutDirection\|colorMode\|touchscreen\|grammaticalGender` | 拡張維持。折りたたみ開閉・システムライト／ダーク切替 (`uiMode`)・表示/フォントサイズ変更等で不要な `MainActivity` / `WebView` 再生成を抑止し、`onConfigurationChanged` で `SystemUiController` によりシステムバー・背景色・新 density の Insets を同一フレームで再同期する。                                                                                                                 |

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

- [ ] アプリメタデータ閲覧タブ構成・基本情報・API 別取得（#12）: 操作シート「メタデータを表示」から通常アプリは 3 タブ（`基本情報` / `メタデータ` / `JSON`）、WebAPK は 4 タブ（`基本情報` / `メタデータ` / `WebAPK` / `JSON`）で開き、初期表示・別アプリ切替時は常に `基本情報` となること。アイコン・アプリ名・パッケージ名・コンポーネント名・Target SDK・Min SDK・バージョン名・バージョンコード（64 bit `longVersionCode` 精度維持）・初回インストール日時・最終更新日時・インストール元（Play ストア・`adb install`・システムプリインストール等）が正しく表示され、未対応・取得不可時は明示表示となること
- [ ] 型付き構造化メタデータ・リソース参照・検索・型フィルター・折りたたみ（#12）: `String` / `Boolean` / `Integer` / `Long`（64 bit 精度維持）/ `Float` / `Double`（`NaN`/`±Infinity` 含む）/ `null` / 配列・リスト・`ByteArray` / ネスト `Bundle` / 未知型（`未対応型`）・読取不可項目（`取得不可`）が元の型を保って表示され、マニフェスト `android:resource` と一致する項目のみリソース参照（`0x...`・`@pkg:type/name`）が補足されること（Split APK 等の不確定ケースで誤付与されないこと）。検索・型フィルター（件数表示・クリア・0 件/0 一致の区別）および長い値の個別展開／折りたたみと安全上の取得上限バナーが混同されずに機能すること
- [ ] WebAPK 拡張項目・色見本・レスポンシブ・コピー・統合 JSON（#12）: WebAPK タブで `startUrl` / `scope` / `themeColor` に加え `manifestUrl` / `backgroundColor` / `displayMode` / `orientation` / `runtimeHost` 等の実在項目と追加 `org.chromium.webapk.*` キー一覧が表示され、有効色のみ色見本を描画し無効センチネル（`2147483648L` 等）や生文字列を破壊しないこと。600 CSS px 未満は縦積みリスト・600 CSS px 以上（Pixel 10 Pro Fold 展開・横画面）は 4 列テーブルへ検索・型フィルター・個別展開状態を維持したまま切替わり、フォントサイズ最大でも横スクロールが発生しないこと。キー・値（折りたたみ中でも取得済み全文）・項目 JSON・全体統合 JSON（`basicInfo` + 未フィルター `metadata` + `webApk`）をネイティブ `ClipboardManager` で正確にコピーでき、384 KB 上限時の安全ガードが機能すること
- [ ] 閲覧時のみ取得・更新追従・削除／無効化区別・プライバシー（#12）: 起動時・通常復帰時に全アプリの `GET_META_DATA` が走らず起動性能が退行しないこと。閲覧中に対象アプリを `adb install -r` 更新するとタブ・検索・フィルター・展開状態を維持して自動再取得され、無関係なアプリの更新では再取得や進行中リクエスト破棄が起きないこと。対象アプリのアンインストール・`pm disable-user`・Activity 変更時は原因別の専用案内画面へ切り替わり古い表示とコピー・再取得が無効化されること。閉じる／Back／明示的 HOME でセッション解放され、Logcat（`VaunchPerf` / `VaunchWebApk` / `Capacitor*`）にメタデータ値やクリップボード内容が出力されないこと

- [ ] 時計・日付タップ自動選択と通常ランチャー起動（#11）: ホーム画面の時計タップで時計アプリ、日付タップでカレンダーアプリが通常のランチャー Activity（トップ画面）から起動すること（アラーム画面への直接遷移にならないこと）。複数候補インストール時でもアプリ選択ダイアログが表示されず決定論的に 1 件が起動し、起動成功後はホーム画面へ戻ること。起動時・通常復帰時に候補解決による遅延が発生しないこと
- [ ] 時計・日付の個別設定・手動指定（通常アプリ／WebAPK）・無効化（#11）: 「設定 > ホーム画面 > 時計のタップ動作 / 日付のタップ動作」で `自動` / `アプリ指定` / `無効` を独立して切替・永続化・`am force-stop` 後復元できること。アプリ指定では通常アプリ・Chrome WebAPK を含む全起動可能アプリから検索選択でき、アプリを選ばずに Back で戻った場合は従来の設定が保持されること。無効設定時は外観が変わらず、押下フィードバック・起動・失敗バナーのいずれも発生しないこと
- [ ] 指定アプリのアンインストール・再インストール・候補なし／失敗バナー（#11）: 手動指定したアプリをアンインストール／`pm disable-user` した際、設定が消えず「設定 > ホーム画面」に利用不可と表示され、ホームタップ時は自動選択へフォールバックすること。同一アプリを再インストール／`pm enable` すると元の手動指定先へ自動復帰すること。候補なし／起動失敗時はトーストや強制遷移にならず、ホーム画面インラインバナーで「設定を開く」（該当子画面へ遷移）と「閉じる」が機能すること
- [ ] 外観非変化・誤起動防止・ジェスチャー・TalkBack・壁紙プレビュー（#11）: 時計・日付のボタン化前後で表示位置・文字サイズ・文字色・余白が変わらず、押下中のみ控えめな視覚フィードバックがあること。長押し（500ms 以上）・領域外ドラッグ離し・時計/日付/ホーム空白またぎマルチタッチ・連打・時計とお気に入りの同時タップで誤起動・二重起動しないこと。時計領域からの上スワイプでドロワーが開きゴーストクリックが発生せず、OS 端ジェスチャーやお気に入りスクロールが退行しないこと。TalkBack で現在時刻・日付と起動操作が読み上げられ、壁紙プレビュー内の時計・日付は完全に非操作であること。ライト／ダーク・壁紙表示・大画面（Pixel 10 Pro Fold 展開）・横画面低画面高・最大フォントサイズで時計と日付のタップ領域が重ならないこと
- [ ] v1/v2/v3→v4 設定移行・未来バージョン保護・Logcat プライバシー（#11 / #4）: 既存 v1/v2/v3 設定からの上書きインストールでお気に入り・外観・背景設定を保持したまま v4 へ移行され、未来バージョン（v5+）では設定が保護されること。`adb logcat -s VaunchPerf VaunchWebApk Capacitor/Plugin Capacitor/Console Capacitor` に時計・カレンダーのパッケージ名・コンポーネント名・アプリ名・生の例外メッセージが出力されないこと

- [ ] 背景切り替え・透過表示・コールドスタート復元（#10）: 「設定 > ホーム画面 > 背景」で単色（初期値）／Android 壁紙を切り替え、Android 壁紙モード時に現在のホーム壁紙（静止画壁紙およびライブ壁紙双方）がホーム画面背面に透過表示され、`am force-stop` や端末再起動後のコールドスタートでも設定どおり復元されること。背景切替時に Activity / WebView / Vue の再生成・`js.getApps`・アイコンキャッシュ再生成が起きず、単色へ戻しても壁紙用の文字色・オーバーレイ設定が保持されること
- [ ] 実壁紙プレビュー・ドラフト適用/破棄・お気に入り 0 件見本（#10）: 単色モード中・壁紙モード中いずれからも「実際の壁紙でプレビュー・調整」が開け、お気に入り登録時は実お気に入り（最大 4 件）、0 件時はサンプル項目 3 件が表示されること。文字色（自動／白／黒）とオーバーレイ（自動／手動 0〜100%）の調整中は保存されず、「適用」押下時のみ永続化され（単色モード起点の適用で背景モードが単色のまま維持されることも確認）、「キャンセル」・Back・明示的 HOME ジェスチャーで未適用変更が破棄され、通常のタスク切替復帰・画面回転・折りたたみ開閉ではドラフトが維持されること
- [ ] 壁紙変更への追従・OS 壁紙変更画面導線・3 状態壁紙種別（#10）: 「Android の壁紙を変更」から Android 標準壁紙選択画面が開き、明るい壁紙↔暗い壁紙・静止画壁紙↔ライブ壁紙を切り替えて戻った際に再起動なしで文字色・オーバーレイ・システムバーアイコン明暗が即時追従すること。設定画面および「開発・診断 > 壁紙状態」で `static` / `live` / `unknown` と色情報種別が正しく表示され、種別取得失敗時も壁紙表示が継続すること
- [ ] 画面間遷移・不透明性・ライブ壁紙タッチ転送抑止（#10）: 壁紙モードのホーム画面から開いた操作シートでは背面に壁紙を維持しつつシート本体は不透明であること。アプリドロワー（高速開閉・`prefers-reduced-motion`・折りたたみ開閉・回転含む）・設定画面・背景設定・外観設定・お気に入り管理・生メタデータ閲覧画面では完全不透明の `#9` テーマ背景とテーマ準拠のシステムバーへ戻り透過が取り残されないこと。Pixel 10 Pro Fold（API 34+）ではライブ壁紙表示中でも Vaunch 操作がライブ壁紙へ誤転送されないこと（API 24〜33 端末がある場合は不透明画面で `FLAG_SHOW_WALLPAPER` が解除されタッチが漏れないことも確認）
- [ ] 視認性・システムバー・折りたたみ・横画面・3 ボタン/ジェスチャーナビ・WebView 復旧（#10 / #6 / #9）: 明るい壁紙・暗い壁紙・写真壁紙・手動 0%／100% において時計・日付・アプリ名・右上歯車・下部全アプリボタン・ステータスバー・ナビゲーションバー（3 ボタン／ジェスチャー双方）の視認性が確保され、`#9` のライト／ダークテーマ・アクセントカラー・サイズ・アイコン形状設定と独立して動作すること（外観一括リセットで背景設定が消えないことも確認）。Pixel 10 Pro Fold の折りたたみ開閉・横画面（低画面高での 2 カラムプレビュー）・カットアウト・IME・OS 端ジェスチャー除外が退行しないこと。`chrome://crash` による WebView 復旧後も壁紙表示と変更監視が継続し、連続クラッシュ時のネイティブフォールバック画面は不透明な単色背景で表示されること
- [ ] v1/v2→v3 設定移行・異常系保護・プライバシー（#10 / #4）: 既存 v1 / v2 設定からの上書きインストールでお気に入り・外観設定を保持したまま v3 へ移行され、未来バージョン（v4+）時は背景コントロールが無効化され元データが保護されること。壁紙非対応環境では設定を消去せず単色フォールバックとなること。`adb logcat -s VaunchPerf VaunchWebApk Capacitor/Plugin Capacitor/Console Capacitor` に壁紙画像や機微情報が出力されないこと

- [ ] テーマ切替・非再生成・システムバー・フォールバック整合（#9）: 「設定 > 外観 > テーマ」でシステム連動／ライト／ダークを切替・保存・`am force-stop` 後復元でき、切替時に Activity / WebView / Vue の再生成や `js.getApps` が起きないこと。システム連動時は OS ダーク設定切替に即時追従し、明示設定時は OS 変更を無視して背景・システムバーアイコン・ネイティブフォールバック画面を維持すること（OS テーマと逆の明示設定時は `onCreate()` 前の OS スプラッシュのみ OS 連動となる既知制約を確認）
- [ ] ホーム・ドロワー個別サイズ・フォント拡大・折りたたみ対応（#9）: ホームとアプリ一覧それぞれを小／中／大で個別設定・復元でき、アイコンキャッシュ再生成や一覧再取得が起きないこと。最大サイズ＋Android フォントサイズ最大＋長いアプリ名・多数お気に入りでも 48px 以上のタップ領域・省略表示・先頭見切れなしスクロール・空白上スワイプ共存・折りたたみ開閉が崩れないこと
- [ ] アイコン形状とキャッシュ整合（#9 / #7）: 「設定 > 外観 > アイコン形状」で端末標準／角丸／円形を切り替え、ホーム・ドロワー・お気に入り管理・操作シート・メタデータ画面のアダプティブアイコンがオリジナルカラーを保ったまま切り替わり、再起動後・アイコンキャッシュ削除後も現在設定中の形状で復元されること
- [ ] アクセントカラー・コントラスト補正・不正値拒否・リセット（#9）: プリセット 8 色・カラーピッカー・HEX 入力（`#RRGGBB` / 先頭 `#` 省略 6 桁）がいずれも反映・保存・復元され、不正 HEX（`#123`, `#GGG`, 空文字）はエラー表示され保存されないこと。極端な色（`#FFFF00`, `#FFFFFF`, `#000000`, `#1E3A8A` 等）でもライト／ダーク双方で見出し・ボタン文字・フォーカス枠・検索先頭候補が判読でき、補正時は適用色案内が表示されること。「既定色に戻す」および 2 段階確認の「外観設定を初期値に戻す」で、お気に入り一覧・配置・背景設定を消さずに外観のみ初期化されること
- [ ] v1→v2→v3 設定移行・異常系保護（#9 / #4 / #10）: 既存 v1 / v2 設定（お気に入り・配置・外観あり）からの上書きインストールでお気に入り・外観を保持したまま v3 へ移行され、破損 JSON 時は初期値復旧、未来バージョン（v4+）時は設定コントロールが無効化され元データが保護されること

- [ ] システムバー・Edge-to-Edge・起動点滅防止（#6）: ライト／ダーク双方で `am force-stop` からのコールドスタート時にスプラッシュ〜初回描画の白／黒点滅やバーアイコン色反転が起きないこと。全画面（ホーム／ドロワー／設定／お気に入り管理／外観／メタデータ）で Android 実ステータスバーが常時表示され、ライト時は暗アイコン・ダーク時は明アイコンで明確に視認できること
- [ ] 操作シートコントラスト・横画面・大フォント（#6）: ライト（`--scrim: 0.25`）／ダーク双方で操作シート表示中のステータスバー・ナビバー視認性が維持され、開閉時に不要なアイコン色フリッカーがないこと。横画面・フォントサイズ最大でも操作シートがカットアウト・サイド 3 ボタンナビと重ならずスクロール可能であること
- [ ] 安全領域・IME・浮動キーボード・フォーカス維持（#6）: ジェスチャー／3 ボタンナビ双方で二重余白やボタン・検索欄の隠れがないこと。ドック IME 表示時に下部検索欄がキーボード直上へ密着し、IME を閉じた後に残留余白が残らないこと。浮動キーボード時に検索欄がナビバー裏へ沈まないこと。クリアボタン押下・回転・折りたたみ開閉で検索欄フォーカスとクエリが維持されること
- [ ] OS 端ジェスチャー競合防止・フォールバック画面（#6）: 左右戻るジェスチャー（感度「高」含む）・下端ホーム／履歴・上端通知シェードが Vaunch 独自ジェスチャーに妨害されないこと。ネイティブフォールバック画面がライト／ダーク設定と `onConfigurationChanged` に追従し、WebView 復旧後も Insets と配色が正常に再適用されること

- [ ] アプリの追加・更新・削除・状態変化の自動検知（#5）: Play ストアや `adb install` / `adb install -r` / `adb uninstall` / `pm disable-user` / `pm enable` による通常アプリ・WebAPK の変更が、手動更新なしで A〜Z・日本語・その他グループ、検索順位、2 列/1 列レイアウト、アイコン（変更対象のみ再生成）、WebAPK 概要、お気に入り（アンインストールでホーム非表示・管理画面で利用不可、再インストールで元位置復活）に自動反映されること
- [ ] バックグラウンド集約と通常 HOME 復帰の無再取得（#5）: バックグラウンド中に複数アプリをインストール／更新した後にホーム復帰すると 1 回だけ自動同期（`js.getApps trigger=auto`）が走り、設定画面「開発・診断 > 自動更新」の回数が増えること。一方、変更のない通常の他アプリ切替↔HOME 復帰を 10 回繰り返しても `js.getApps` が走らず自動同期回数が増えないこと
- [ ] フォアグラウンド自動更新時の UI 維持・シート/詳細整合（#5）: Pixel 10 Pro Fold の画面分割（マルチウィンドウ）や `adb` 操作でフォアグラウンド中にアプリが追加・更新・削除されても、ドロワーの検索クエリ・スクロール位置がリセットされないこと。操作シート・生メタデータ画面の対象アプリが削除されると安全に閉じ、生メタデータ閲覧中に対象アプリが更新されると最新メタデータが自動再取得されること
- [ ] 自動検知の復旧・プライバシー（#5）: `chrome://crash` による WebView レンダラー復旧後もリスナー重複や取りこぼしなく自動検知が継続し、`adb logcat -s VaunchPerf VaunchWebApk Capacitor/Plugin Capacitor/Console Capacitor` にパッケージ名・アプリ名・URL 等の機微情報が出力されないこと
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

# (H) アプリ追加・更新・削除・状態変化の自動検知確認 (#5)
# 任意の検証用 APK を使った追加・上書き更新・削除（フォアグラウンド表示中およびバックグラウンド双方で確認）
adb install /path/to/sample.apk
adb install -r /path/to/sample-v2.apk
adb uninstall com.example.sample

# 既存アプリの一時無効化・再有効化（利用可能状態変化の自動反映確認）
adb shell pm disable-user --user 0 <target_package>
adb shell pm enable <target_package>

# (I) システムバー・ライト／ダーク起動同期・WindowInsets 確認 (#6)
adb shell cmd uimode night no
adb shell am force-stop com.mtsgi.vaunch && adb shell am start -W -n com.mtsgi.vaunch/.MainActivity
adb shell cmd uimode night yes
adb shell am force-stop com.mtsgi.vaunch && adb shell am start -W -n com.mtsgi.vaunch/.MainActivity
adb shell dumpsys window windows | grep -E "Window #|mAttrs|mFrame|insets"
```

#### 3. 推奨検証シナリオと記録項目

以下の条件で `VaunchPerf` ログ、`dumpsys gfxinfo`、および `dumpsys meminfo` を採取し、通常復帰・再初期化・自動検知・アイコン有無を比較記録してください。

1. **アイコン有無の 2 ビルド比較（ベースライン `main` APK vs `#7` APK）**:
   - 同一端末・同一お気に入り構成で、コールドスタート（`am start -W`、`js.ui.firstPaint`、`js.ui.listRendered`、`js.icons.favoritesReady`）、通常 HOME 復帰 10 回（`isNormalReturn=true` で `native.iconBatch` / `getApps` が走らないこと）、ドロワー全件スクロール（`dumpsys gfxinfo` の Janky frames %・フレーム時間パーセンタイル、キャッシュクリア直後のコールドキャッシュおよび 2 回目のウォームキャッシュ）、およびメモリ消費（`dumpsys meminfo` の TOTAL PSS / Native Heap / WebView レンダラー RSS）を比較記録。
2. **短時間の切替（通常復帰）**: 他アプリを起動 → 数秒後にホーム復帰を 10 回繰り返し、`isNormalReturn=true` で `onCreate` / `pageStarted` / `getApps` / `webApkSummaries` / `native.iconBatch` が発生せず、設定画面「自動更新」カウントも増えないことを確認。
3. **長時間の別アプリ利用・メモリ負荷**: カメラ・Chrome・地図・ゲーム等を連続使用した後にホーム復帰し、再読み込みが発生した瞬間の `VaunchPerf`（`pid`/`proc`/`act`/`wv`/`jsBoot`、`process.exitHistory`、`process.onTrimMemory`、`native.iconCacheTrim`、`webview.renderProcessGone`、`activity.onConfigurationChanged`）を保存。
4. **端末開閉・画面回転・構成変更**: Pixel 10 Pro Fold の開閉、回転、ダーク/ライト切替、機内モード ON/OFF を行い、`activity.onConfigurationChanged` のみで `activity.onDestroy` や既存アイコンの再生成が発生しないことを確認。
5. **ロック解除・プロセス終了後**: 画面ロック解除、`am kill` 後、`am force-stop` 後の復帰で、キャッシュ即時描画（`js.ui.firstPaint` / `js.ui.listRendered` `source=cache`）、ネイティブ先読み（`native.getApps` `source=prefetch_hit|prefetch_inflight`）、お気に入りアイコンのディスクキャッシュヒット（`native.iconBatch` `diskHits`）、および初回描画後の WebAPK 概要再検証（`js.webApkSummaries`）を記録。
6. **アプリの追加・更新・削除・WebAPK 自動検知（#5）**:
   - バックグラウンドで Play ストア更新・`adb install` / `adb uninstall`・Chrome WebAPK 追加/削除を行った後、Vaunch へ戻った際に `native.pkgBatchDispatch trigger=foreground_flush` → `js.getApps trigger=auto` が 1 回だけ走り、未変更アプリのアイコン再生成や通常アプリ更新時の不要な `webApkSummaries` が起きないことを確認。
   - Pixel 10 Pro Fold の画面分割（マルチウィンドウ）で Vaunch を表示したまま別アプリを削除／更新し、検索・スクロール位置が維持されること、および操作シート・メタデータ画面の安全な閉じ／自動再取得を確認。
7. **WebView レンダラー終了・連続クラッシュフォールバック確認（Debug ビルド限定）**:
   - PC の Chrome で `chrome://inspect/#devices` を開き、Vaunch の WebView に対して `inspect` → コンソールで `window.location.href = "chrome://crash"` を実行して `onRenderProcessGone(didCrash=true)` を再現。
   - 1〜2 回目は `action=recreate_now` で自動復旧し、復旧後もアイコン配信とアプリ変更自動検知（#5）および Edge-to-Edge / Insets 制御（#6）が正常継続すること。60 秒以内の 3 回目でプロセスが終了せず `action=show_fallback_now` → `webview.fallbackUiShown` でシステムテーマ追従のネイティブフォールバック画面が表示されることを確認。
   - フォールバック画面表示中に `adb shell am force-stop com.mtsgi.vaunch` → 再起動しても 60 秒以内なら `crashLoopLocked=true` で即フォールバック画面に留まり無限ループしないことを確認。
   - 「ホームアプリ設定を開く」「Android 設定を開く」で設定画面へ脱出できること、および「再試行」タップで履歴クリア後に通常復旧することを確認。
   - バックグラウンド状態の再現: 他アプリを前面にした状態で `chrome://inspect` から同様にクラッシュさせ、`action=defer_until_start`（または 3 回目で `defer_fallback_until_start`）となり、ホーム復帰時の `onStart` で復旧／フォールバック遷移することを確認。

### 計測結果と未解決事項の記録

#### 既存の実測事実（Issue #1 時点）

- 標準ホーム（`ROLE_HOME`）への設定および実機動作に成功。
- アプリ一覧取得の単一実測例: `113件 / 46ms`（全件 `GET_META_DATA` 導入前の測定）。
- 通常のホーム復帰速度は体感上問題なし。
- ホーム復帰時に時々画面の再読み込みが発生し、復帰が遅くなる事象を確認（発生頻度は不定、原因未特定）。

#### Issue #2 / #3 / #4 / #5 / #6 / #7 / #9 / #10 / #11 / #12 実装後の実測結果

- **未確認（実機計測待ち）**: ベースライン（`main` APK）と実装版 APK の起動時間・通常 HOME 復帰時間・自動検知のデバウンス/再同期所要時間・`js.icons.favoritesReady`・`native.iconBatch`・ドロワースクロール（`dumpsys gfxinfo`）・メモリ消費（`dumpsys meminfo` / `ps`）の比較実測値、ならびに実機でのアプリメタデータ閲覧拡張（API 24〜36 の `PackageInfo`/`InstallSourceInfo`/マニフェスト `android:resource` 解析・Split APK 挙動・WebAPK 拡張項目・`ClipboardManager` コピー・折りたたみ 600px 切替・`pm disable-user`/アンインストール/更新追従・`Capacitor` を含む Logcat 非漏洩）・時計・カレンダー候補検出・Android 壁紙透過描画・システムバー／Edge-to-Edge／IME／操作シート視認性・自動反映・`AdaptiveIconDrawable` 視認性・WebView 復旧は、実機（Pixel 10 Pro Fold / Pixel 6a）へ APK を導入して計測した後に記録します。

#### 未解決事項・次回実機検証で確認すること

- 実機で発生していた「ホーム復帰時の時々の再読み込み」の主因が、以下のいずれに該当するかの確定:
  1. `configChanges` 未指定項目（`mcc`/`mnc`/`colorMode` 等）による `MainActivity` 再生成
  2. WebView レンダラープロセス終了（従来の未処理 `onRenderProcessGone` によるプロセス道連れ終了を含む）
  3. Android OS（LMK / メモリ制限等）によるアプリプロセス自体の終了（`process.exitHistory` で理由確定）
  4. 同一 WebView 内でのリロードや別タスク重複（`pageStartSeq` / `startKind=concurrent_activity` / `taskId` で判別）
- 実機での `LauncherApps.Callback` 発火挙動（Play ストア連続更新、Chrome WebAPK の追加・更新・削除、`pm disable-user` / `pm suspend`、Android Cached App Freezer 解除後のイベント到達、バックグラウンド集約後の復帰時 1 回同期、通常 HOME 復帰での無再取得）。
- `onRenderProcessGone` のフォアグラウンド／バックグラウンド復旧および連続クラッシュ抑止時のネイティブフォールバック UI（「再試行」「ホームアプリ設定」「Android 設定」）と、復旧後の `VaunchBridgeWebViewClient` アイコン配信・`PackageChangeMonitor` 自動検知・`SystemUiController` Insets 再適用・`WallpaperMonitor` 壁紙監視継続の実機動作確認。
- ベースライン（`main` APK）vs 実装版 APK における起動・HOME 復帰・ドロワースクロール・メモリ消費の実測比較、およびログ出力に機微情報が含まれないことの実機確認。
- 実機 Android IME（Gboard ドック／フローティング）・予測型 Back ジェスチャー・OS 端スワイプ・ジェスチャー／3 ボタンナビ・システムライト／ダーク切替時および壁紙表示時のステータスバー／ナビゲーションバー視認性・起動点滅有無・二重余白の有無。
- 実機 Android 壁紙表示（#10）：Pixel 10 Pro Fold（API 34〜36）および旧 API 端末での静止画／ライブ壁紙透過描画、`setWallpaperTouchEventsEnabled(false)`（API 34+）および不透明画面での `FLAG_SHOW_WALLPAPER` 解除（API 24〜33）によるタッチ非転送、標準壁紙選択アプリからの復帰反映、折りたたみ開閉・横画面プレビュー、明るい写真／複雑な壁紙での自動オーバーレイ視認性。
- 実機での時計・カレンダーアプリ連携（#11）：API 24〜36 実機における `PackageManager` / `LauncherApps` / `<queries>` による候補検出（Google 時計・メーカー標準時計・Google カレンダー・複数候補インストール時・候補 0 件時）、通常ランチャー Activity 起動（アラーム画面直接遷移にならないこと）、手動指定（通常アプリ・WebAPK）のアンインストール→自動フォールバック→再インストール復帰、実機タッチ操作での長押し／マルチタッチ／時計上スワイプ／TalkBack 読み上げ、および `VaunchPerf` / `Capacitor` Logcat に機微情報が出ないこと。
- 実機でのアプリメタデータ閲覧拡張（#12）：API 24〜36 実機における `PackageInfo`（`longVersionCode` / `minSdkVersion` / `firstInstallTime` / `lastUpdateTime`）・`InstallSourceInfo`（API 30+/33+/34+）/ `getInstallerPackageName`（API 24–29）・ベース `AndroidManifest.xml` の `<meta-data android:resource="...">` 解決および Split APK 非誤判定、Chrome 生成 WebAPK 実機での拡張キー・色見本表示、Pixel 10 Pro Fold 開閉時の `<600px` リスト↔`>=600px` 4 列テーブル切替とフォント最大時の非横スクロール、ネイティブ `ClipboardManager` での長文・JSON コピー、対象アプリ更新／無関係アプリ更新／アンインストール／`pm disable-user`／Activity 変更時の挙動、および `loggingBehavior: "none"` を含む Logcat プライバシー確認。

## 確認状況

### 確認済み（開発環境 / 自動チェック・単体テスト・APK/実ブラウザモック統合検証）

- `vp run check`（Vize Corsa 型チェック 64 ファイル・Vize lint 63 ファイル 0 警告・Oxlint 62 ファイル 0 警告・Vize fmt・Oxfmt）
- `vp test --run`（18 ファイル・210 テスト：検索順位・グループ分け・IME/Enter ガード・ナビゲーション/設定子画面/`keepMetadataOpenOnMissing`/Back/HOME・ジェスチャー・`viewport.ts`・時計・キャッシュ/`isAuthoritativeAppMetadataDetailForWebApkSummary` による省略/取得不可/部分詳細時の WebAPK 概要キャッシュ非上書き・同期/`metadataGlobalGeneration` 分離・`AutoSyncRetryController`・Perf サニタイズ・共通設定スキーマ v1〜v4・`homeTargets.ts`・`IconLoader`・`appearance.ts`・`nativeAppearanceSync.ts`・`wallpaper.ts`・`metadataInspector.ts` 8 件（型保持・64 bit `Long`・`NaN`/`±Infinity`・`__proto__`・色見本/センチネル除外・検索/型フィルター・統合 JSON・コンパクト JSON フォールバック・全件省略と実 0 件の区別）・`metadataSession.ts` 10 件（世代制御・遅延破棄・手動全更新失敗および世代無効化後のローディング非固着・利用不可確認の要求単位世代管理および変更イベント受信時即時無効化・`already_applied`/`invalid_seq`/順序逆転イベントでの有効確認および削除シグナル保護・キャッシュ無効化のみ経路での不在対象再確認・混在バッチでのパッケージ単位削除追跡・無効化/Activity 変更/アンインストール状態遷移・タブ/検索/展開状態保持））
- `vp build`（Vue 3.6 Pure Vapor ローカルバンドル `dist/` 出力）
- `npx cap sync android`（`loggingBehavior: "none"` および `SystemBars.insetsHandling: "disable"` を含む Android 同期）
- `./gradlew testDebugUnitTest assembleDebug`（Android JUnit テスト全 96 件：`MetadataInspectorCoreTest` 10 件の UTF-16 サロゲート安全切り詰め・64 bit `Long` 精度保持・`NaN`/`±Infinity`・未知型 `unsupported`・循環参照/読取不可 `unavailable`・マニフェスト `android:resource` 厳格一致と Split APK 等曖昧時の非付与・最終フォールバックを含む全返却経路での UTF-8 256 KB 厳密保証および最小エンベロープ超過時 `PayloadSizeLimitExceededException`・WebAPK 拡張項目/色センチネル非破壊・API 別バージョン/インストール元・利用不可原因分類・クリップボード 384 KB 上限ガード、`PackageChangeCoreTest` 12 件（混在バッチでのパッケージ単位 `removedPackages` 追跡・再インストール上書き消去含む）、`HomeTargetCoreTest` 10 件、`SystemUiCoreTest` 20 件、`WallpaperCoreTest` 9 件、`SettingsStoreTest`・`IconCacheCoreTest`・`PerfDiagnosticsTest` 12 件、および Debug APK 生成。なお `MetadataInspectorCoreTest` / `HomeTargetCoreTest` はフレームワーク非依存ロジックのみを対象とし、実 `PackageManager` / `LauncherApps` / `AssetManager` / `ClipboardManager` 挙動は含みません）
- 本番ビルド（`dist/`）ブラウザモック統合検証（Headless Chromium 上で実 `dist/` バンドル＋モック Android Capacitor 8.6.2 ブリッジにより Issue #12 全 17 シナリオを検証：①通常アプリ 3 タブ構成＆初期 `基本情報`（`versionName`/`longVersionCode`/SDK/インストール元）、②`メタデータ` タブの型表示（`__proto__`/64 bit `Long`/検証済みリソース参照/`NaN`/`未対応型`/ネスト `Bundle`/安全上の取得上限バナー）と折りたたみ中の取得済み全文コピー、③390px 縦積みリスト↔840px 4 列テーブル切替での検索・型フィルター・個別展開状態維持および 390px/600px/840px/200% フォントでの横スクロールなし、④検索フィルター適用中でも `JSON` タブが全取得項目を統合出力・コピーすること、⑤WebAPK 4 タブ構成＆タブ初期化＆有効色のみ色見本表示（無効センチネル `2147483648L` 非描画）＆追加 `org.chromium.webapk.*` 表示、⑥無関係アプリ更新での非再取得と対象アプリ更新での状態維持自動再取得、⑦`getApps()` 失敗時の非削除扱い、⑧無効化 (`disabled`) 時の専用案内画面・古い表示破棄・コピー/再取得無効化、⑨Activity 変更 (`activity_changed`)・手動再取得・アンインストール (`uninstalled`) の区別表示、⑩再インストール・再取得後および一覧取得完了前に遅延到着した古い `checkPackageAvailability` 結果で正常画面を上書きしないこと、⑪全エントリ省略時に「メタデータなし」ではなく元件数・省略件数・省略理由を表示し WebAPK 概要キャッシュを上書きしないこと、⑫他アプリ削除と混在した変更バッチで `observedRemovedEvent=false` となり誤ってアンインストール断定しないこと、⑬利用可否確認中の重複 `already_applied`・古い seq・`invalid_seq`・無関係アプリ更新で有効な確認を破棄・重複再実行しないこと、⑭キャッシュ無効化のみのイベントで一覧不在の閲覧対象に対して新しい `verifyMissingMetadataTargetAvailability` が開始され古い確認が破棄されること、⑮順序逆転イベント（`seq < appliedListChangeSeq`）に含まれる未反映ターゲットパッケージを取りこぼさず再取得すること、⑯Back/明示的 HOME でのセッション解放と遅延レスポンス破棄、⑰コンソールログへの生メタデータ・URL・クリップボード内容非漏洩）

### 未検証（Android エミュレーター）

- 実行環境に `/dev/kvm`・Android Emulator バイナリ・システムイメージが未導入のため、Android エミュレーター上での実行検証は未実施。

### 未確認（Android 実機での検証待ち）

> [!NOTE]
> 上記「確認済み」はユニットテスト・APK ビルド・本番ビルドのブラウザモック統合検証の結果です。実際の Android OS の `PackageManager` / `LauncherApps` / `AssetManager` / `ClipboardManager` / `<queries>` 解決、ウィンドウ合成・壁紙描画・実機センサー／折りたたみ挙動は未検証であり、以下の項目は実機（Pixel 10 Pro Fold 等）での確認が必要です。

- Pixel 10 Pro Fold（API 34〜36）および旧 API 端末（API 24〜33）・WebView < 140 等での実機検証項目:
  - **アプリメタデータ閲覧機能の拡張（#12）**: Android 実機（API 24〜36）における `PackageInfo`（`longVersionCode` / `minSdkVersion` / `firstInstallTime` / `lastUpdateTime`）・`InstallSourceInfo`（API 30+/33+/34+）と `getInstallerPackageName`（API 24–29）・ベース `AndroidManifest.xml` 解析による `android:resource` 厳格補足（Split APK 等で誤付与しないこと）、Chrome WebAPK 実機での拡張キー・色見本・生値保持、Pixel 10 Pro Fold 開閉時の `<600px` リスト↔`>=600px` 4 列テーブル切替および最大フォントサイズ時の非横スクロール、ネイティブ `ClipboardManager` でのコピー、閲覧中の対象アプリ更新・無関係アプリ更新・アンインストール・`pm disable-user`・Activity 変更時の挙動、起動性能の非退行、および `VaunchPerf` / `VaunchWebApk` / `Capacitor*` Logcat プライバシー確認
  - **時計・カレンダーアプリ連携（#11）**: Android 実機（API 24〜36）における `PackageManager` / `LauncherApps` / `<queries>` での時計・カレンダー候補検出（複数候補時・候補 0 件時・特定メーカー依存なし）、通常ランチャー Activity 起動（アラーム画面直接遷移にならないこと）、手動指定（通常アプリ／Chrome WebAPK）のアンインストール／`pm disable-user` 時の自動フォールバックと再インストール／`pm enable` 時の自動復帰、実機タッチでの長押し・領域外離し・マルチタッチ・時計上スワイプ・連打防止、TalkBack 読み上げ、壁紙表示／ライト・ダーク／折りたたみ展開・横画面・最大フォントでの視認性、および `VaunchPerf` / `Capacitor` Logcat プライバシー確認
  - **Android 壁紙表示・背景切り替え（#10）**: 静止画壁紙・ライブ壁紙双方の実機透過描画（`FLAG_SHOW_WALLPAPER` + `PixelFormat.TRANSLUCENT` + WebView 透過）、`am force-stop` 後のコールドスタート点滅有無と `onCreate()` 前スプラッシュの視覚確認、OS 標準壁紙変更画面（`ACTION_SET_WALLPAPER` / `ACTION_LIVE_WALLPAPER_CHOOSER`）の起動と変更後復帰時の自動反映、Pixel 10 Pro Fold（API 34+）での `setWallpaperTouchEventsEnabled(false)` によるライブ壁紙タッチ非転送、API 24〜33 端末での不透明画面 `FLAG_SHOW_WALLPAPER` 解除、ホーム起点操作シート／ドロワー開閉アニメーション／設定／メタデータ間の透過・不透明遷移と残像・透過取り残しがないこと、明るい写真・暗い写真・高コントラスト壁紙での自動文字色・自動オーバーレイ・手動 0〜100%・3 ボタン／ジェスチャーナビ視認性、折りたたみ開閉・横画面低画面高プレビュー、`chrome://crash` 復旧後の壁紙表示／監視継続および連続クラッシュ時ネイティブフォールバック画面の不透明表示
  - **外観カスタマイズ・テーマ設定（#9）**: OS テーマと異なる明示ライト／ダーク設定でのコールドスタート時挙動（`onCreate()` 前の OS スプラッシュ仕様制約 vs `onCreate()` 以降の起動背景・WebView 背景・システムバー・`DOCUMENT_START_SCRIPT` 初回描画の一致）、`native.bootAppearance` の実測 `readUs`/`parseUs`/`totalUs` と `#2` 先読みの非退行、テーマ切替時の非再生成、`AdaptiveIconDrawable` マスク形状（`system`/`rounded`/`circle`）の実機描画、ネイティブフォールバック画面のテーマ・補正アクセント適用、大画面・最大フォントサイズ・TalkBack での操作性
  - **システムバー・Edge-to-Edge・IME（#6）**: ライト／ダーク起動時のスプラッシュ〜WebView 点滅防止、全画面および操作シート表示時の実システムバー視認性、横画面カットアウト・3 ボタン／ジェスチャーナビ・Gboard ドック／フローティング IME・予測型 Back・OS 端スワイプ・折りたたみ開閉・表示/フォントサイズ変更・フォールバック画面テーマ追従・WebView 復旧後の Insets 同期
  - **アプリ一覧自動同期・アイコン・診断（#2 / #4 / #5 / #7）**: 通常アプリおよび Chrome WebAPK の実機インストール／更新／削除／無効化・有効化・一時停止における `LauncherApps.Callback` 自動検知と画面反映、Play ストア連続更新やバックグラウンド変更後の HOME 復帰時 1 回同期、変更なし通常 HOME 復帰 10 回で `getApps` / 自動同期回数が増えないこと、Pixel 10 Pro Fold の画面分割（マルチウィンドウ）でのフォアグラウンド即時反映、Android Cached App Freezer やプロセス終了・`chrome://crash` 復旧後の継続動作、起動・HOME 復帰・`dumpsys gfxinfo`・`dumpsys meminfo` 実測比較、`VaunchPerf` / `Capacitor` Logcat プライバシー確認、お気に入り永続化・生 `GET_META_DATA` 実機確認
