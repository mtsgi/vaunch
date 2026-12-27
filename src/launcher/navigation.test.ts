import { describe, expect, it } from "vite-plus/test";
import {
  applyExplicitHomeIntent,
  applyLaunchSuccessReset,
  closeDrawerState,
  closeSettingsSubpageState,
  createInitialNavigationState,
  getActiveLayer,
  isAtHomeScreen,
  openActionSheetState,
  openDrawerState,
  openMetadataFromSheetState,
  openSettingsState,
  openSettingsSubpageState,
  reconcileNavigationWithApps,
  resolveBackAction,
  resolveWallpaperPreviewRenderPolicy,
  setSearchQueryState,
} from "./navigation";

describe("launcher navigation state machine", () => {
  it("starts on home screen and resolves Back as no-op on home", () => {
    const initial = createInitialNavigationState();
    expect(getActiveLayer(initial)).toBe("home");
    expect(isAtHomeScreen(initial)).toBe(true);

    const back = resolveBackAction(initial);
    expect(back.outcome).toBe("noop_home");
    expect(back.next).toBe(initial);
  });

  it("follows Back priority: action sheet -> metadata -> settings -> drawer -> home", () => {
    let state = createInitialNavigationState();
    state = openDrawerState(state);
    state = setSearchQueryState(state, "chrome");
    state = openActionSheetState(state, "com.android.chrome/.Main", "drawer");
    expect(getActiveLayer(state)).toBe("sheet");

    // 1. Back closes action sheet and returns to drawer keeping query
    let step = resolveBackAction(state);
    expect(step.outcome).toBe("closed_sheet");
    state = step.next;
    expect(getActiveLayer(state)).toBe("drawer");
    expect(state.query).toBe("chrome");

    // 2. Re-open sheet -> open metadata -> Back closes metadata and returns to drawer keeping query
    state = openActionSheetState(state, "com.android.chrome/.Main", "drawer");
    state = openMetadataFromSheetState(state);
    expect(getActiveLayer(state)).toBe("metadata");

    step = resolveBackAction(state);
    expect(step.outcome).toBe("closed_metadata");
    state = step.next;
    expect(getActiveLayer(state)).toBe("drawer");
    expect(state.query).toBe("chrome");
    expect(state.drawerScrollResetSeq).toBe(0);

    // 3. Back from drawer closes drawer and resets query & scroll
    step = resolveBackAction(state);
    expect(step.outcome).toBe("closed_drawer");
    state = step.next;
    expect(getActiveLayer(state)).toBe("home");
    expect(state.query).toBe("");
    expect(state.drawerScrollResetSeq).toBe(1);

    // 4. Settings -> Back returns to home
    state = openSettingsState(state);
    expect(getActiveLayer(state)).toBe("settings");
    step = resolveBackAction(state);
    expect(step.outcome).toBe("closed_settings");
    state = step.next;
    expect(getActiveLayer(state)).toBe("home");
  });

  it("returns to home when metadata was opened from a home favorite action sheet", () => {
    let state = createInitialNavigationState();
    state = openActionSheetState(state, "com.example.fav/.Main", "home");
    state = openMetadataFromSheetState(state);
    expect(getActiveLayer(state)).toBe("metadata");

    const step = resolveBackAction(state);
    expect(step.outcome).toBe("closed_metadata");
    expect(getActiveLayer(step.next)).toBe("home");
    expect(step.next.drawerOpen).toBe(false);
  });

  it("resets drawer, overlays, query, and scroll on successful app launch", () => {
    let state = createInitialNavigationState();
    state = openDrawerState(state);
    state = setSearchQueryState(state, "offtone");
    state = openActionSheetState(state, "org.chromium.webapk.offtone/.Main", "drawer");

    const reset = applyLaunchSuccessReset(state);
    expect(getActiveLayer(reset)).toBe("home");
    expect(reset.drawerOpen).toBe(false);
    expect(reset.settingsOpen).toBe(false);
    expect(reset.actionSheetComponent).toBeNull();
    expect(reset.metadataComponent).toBeNull();
    expect(reset.query).toBe("");
    expect(reset.drawerScrollResetSeq).toBe(state.drawerScrollResetSeq + 1);
  });

  it("handles explicit HOME Intent while deduplicating stale/duplicate seqs", () => {
    let state = createInitialNavigationState();
    state = openDrawerState(state);
    state = setSearchQueryState(state, "map");
    state = openSettingsState(state);

    const first = applyExplicitHomeIntent(state, { seq: 5 });
    expect(first.applied).toBe(true);
    expect(first.reason).toBe("reset_to_home");
    expect(getActiveLayer(first.next)).toBe("home");
    expect(first.next.query).toBe("");
    expect(first.next.lastHandledHomeIntentSeq).toBe(5);

    // Duplicate or lower seq after user re-opens drawer must be ignored
    const reopened = openDrawerState(first.next);
    const duplicate = applyExplicitHomeIntent(reopened, { seq: 5 });
    expect(duplicate.applied).toBe(false);
    expect(duplicate.reason).toBe("duplicate_or_stale_seq");
    expect(getActiveLayer(duplicate.next)).toBe("drawer");

    const older = applyExplicitHomeIntent(reopened, { seq: 3 });
    expect(older.applied).toBe(false);
    expect(getActiveLayer(older.next)).toBe("drawer");
  });

  it("prevents delayed pending-sync HOME Intent from resetting after user already navigated", () => {
    const initial = createInitialNavigationState();
    const snapshotNavSeq = initial.userNavigationSeq;

    // User opens drawer before async consumePendingHomeIntent() resolves
    const userOpenedDrawer = openDrawerState(initial);
    const synced = applyExplicitHomeIntent(userOpenedDrawer, {
      seq: 1,
      fromPendingSync: true,
      expectedUserNavigationSeq: snapshotNavSeq,
    });

    expect(synced.applied).toBe(false);
    expect(synced.reason).toBe("superseded_by_user_navigation");
    expect(getActiveLayer(synced.next)).toBe("drawer");
    expect(synced.next.lastHandledHomeIntentSeq).toBe(1);
  });

  it("supports closing drawer while preserving query when resetSearch is false", () => {
    let state = openDrawerState(createInitialNavigationState());
    state = setSearchQueryState(state, "test");
    const closed = closeDrawerState(state, { resetSearch: false });
    expect(closed.drawerOpen).toBe(false);
    expect(closed.query).toBe("test");
    expect(closed.drawerScrollResetSeq).toBe(0);
  });

  it("reconciles action sheet and metadata screen when target app disappears while preserving drawer search/scroll", () => {
    // 1. Action sheet opened from drawer with active search query
    let sheetState = openDrawerState(createInitialNavigationState());
    sheetState = setSearchQueryState(sheetState, "gone");
    sheetState = openActionSheetState(sheetState, "com.example.gone/.Main", "drawer");

    const available = new Set(["com.android.chrome/.Main"]);
    const reconciledSheet = reconcileNavigationWithApps(sheetState, available);
    expect(reconciledSheet.closedSheet).toBe(true);
    expect(reconciledSheet.closedMetadata).toBe(false);
    expect(getActiveLayer(reconciledSheet.next)).toBe("drawer");
    expect(reconciledSheet.next.drawerOpen).toBe(true);
    expect(reconciledSheet.next.query).toBe("gone");
    expect(reconciledSheet.next.drawerScrollResetSeq).toBe(0);

    // 2. Metadata screen opened from drawer with active search query
    let metaState = openMetadataFromSheetState(sheetState);
    const reconciledMeta = reconcileNavigationWithApps(metaState, available);
    expect(reconciledMeta.closedSheet).toBe(false);
    expect(reconciledMeta.closedMetadata).toBe(true);
    expect(getActiveLayer(reconciledMeta.next)).toBe("drawer");
    expect(reconciledMeta.next.drawerOpen).toBe(true);
    expect(reconciledMeta.next.query).toBe("gone");
    expect(reconciledMeta.next.drawerScrollResetSeq).toBe(0);

    // 3. Metadata opened from home favorite returns cleanly to home
    let homeMetaState = openActionSheetState(
      createInitialNavigationState(),
      "com.example.gone/.Main",
      "home",
    );
    homeMetaState = openMetadataFromSheetState(homeMetaState);
    const reconciledHomeMeta = reconcileNavigationWithApps(homeMetaState, available);
    expect(reconciledHomeMeta.closedMetadata).toBe(true);
    expect(reconciledHomeMeta.metadataTargetMissing).toBe(true);
    expect(getActiveLayer(reconciledHomeMeta.next)).toBe("home");
    expect(reconciledHomeMeta.next.drawerOpen).toBe(false);

    // 4. With keepMetadataOpenOnMissing=true (Issue #12 Q10), metadata screen stays open for dedicated unavailable view
    const keptMeta = reconcileNavigationWithApps(metaState, available, {
      keepMetadataOpenOnMissing: true,
    });
    expect(keptMeta.closedSheet).toBe(false);
    expect(keptMeta.closedMetadata).toBe(false);
    expect(keptMeta.metadataTargetMissing).toBe(true);
    expect(keptMeta.next.metadataComponent).toBe("com.example.gone/.Main");
    expect(getActiveLayer(keptMeta.next)).toBe("metadata");
  });

  it("keeps action sheet and metadata screen open when target app still exists", () => {
    let sheetState = openDrawerState(createInitialNavigationState());
    sheetState = setSearchQueryState(sheetState, "chrome");
    sheetState = openActionSheetState(sheetState, "com.android.chrome/.Main", "drawer");

    const available = new Set(["com.android.chrome/.Main"]);
    const reconciledSheet = reconcileNavigationWithApps(sheetState, available);
    expect(reconciledSheet.closedSheet).toBe(false);
    expect(reconciledSheet.next).toBe(sheetState);
    expect(getActiveLayer(reconciledSheet.next)).toBe("sheet");

    const metaState = openMetadataFromSheetState(sheetState);
    const reconciledMeta = reconcileNavigationWithApps(metaState, available);
    expect(reconciledMeta.closedMetadata).toBe(false);
    expect(reconciledMeta.next).toBe(metaState);
    expect(getActiveLayer(reconciledMeta.next)).toBe("metadata");
  });

  it("never leaves background layers inert when actionSheetApp or metadataApp cannot be resolved", () => {
    let sheetState = openDrawerState(createInitialNavigationState());
    sheetState = openActionSheetState(sheetState, "com.example.gone/.Main", "drawer");
    expect(getActiveLayer(sheetState, { hasActionSheetApp: false })).toBe("drawer");

    let metaState = openMetadataFromSheetState(sheetState);
    expect(getActiveLayer(metaState, { hasMetadataApp: false })).toBe("drawer");

    const homeMetaState = openMetadataFromSheetState(
      openActionSheetState(createInitialNavigationState(), "com.example.gone/.Main", "home"),
    );
    expect(getActiveLayer(homeMetaState, { hasMetadataApp: false })).toBe("home");
  });

  it("navigates settings subpage with Back priority (subpage -> settings -> home) and HOME Intent full reset", () => {
    let state = createInitialNavigationState();
    state = openSettingsState(state);
    expect(getActiveLayer(state)).toBe("settings");

    state = openSettingsSubpageState(state, "favorites");
    expect(getActiveLayer(state)).toBe("settings_subpage");
    expect(state.settingsOpen).toBe(true);
    expect(state.settingsSubpage).toBe("favorites");

    // 1st Back closes subpage and returns to settings top
    const back1 = resolveBackAction(state);
    expect(back1.outcome).toBe("closed_settings_subpage");
    expect(getActiveLayer(back1.next)).toBe("settings");
    expect(back1.next.settingsOpen).toBe(true);
    expect(back1.next.settingsSubpage).toBeNull();

    // 2nd Back closes settings top and returns to home
    const back2 = resolveBackAction(back1.next);
    expect(back2.outcome).toBe("closed_settings");
    expect(getActiveLayer(back2.next)).toBe("home");

    // Explicit HOME Intent from settings subpage resets straight to home
    const subpageAgain = openSettingsSubpageState(openSettingsState(back2.next), "favorites");
    const homeReset = applyExplicitHomeIntent(subpageAgain, { seq: 10 });
    expect(homeReset.applied).toBe(true);
    expect(homeReset.reason).toBe("reset_to_home");
    expect(getActiveLayer(homeReset.next)).toBe("home");
    expect(homeReset.next.settingsOpen).toBe(false);
    expect(homeReset.next.settingsSubpage).toBeNull();

    // closeSettingsSubpageState is a no-op when no subpage is open
    expect(closeSettingsSubpageState(homeReset.next)).toBe(homeReset.next);
  });

  it("increments userNavigationSeq on subpage transition to guard delayed pending HOME Intent", () => {
    const initial = createInitialNavigationState();
    const seqBefore = initial.userNavigationSeq;
    const inSubpage = openSettingsSubpageState(initial, "favorites");
    expect(inSubpage.userNavigationSeq).toBeGreaterThan(seqBefore);

    const synced = applyExplicitHomeIntent(inSubpage, {
      seq: 2,
      fromPendingSync: true,
      expectedUserNavigationSeq: seqBefore,
    });
    expect(synced.applied).toBe(false);
    expect(synced.reason).toBe("superseded_by_user_navigation");
    expect(getActiveLayer(synced.next)).toBe("settings_subpage");
  });

  it("supports appearance settings subpage with Back to settings top and HOME Intent reset", () => {
    let state = openSettingsState(createInitialNavigationState());
    state = openSettingsSubpageState(state, "appearance");
    expect(getActiveLayer(state)).toBe("settings_subpage");
    expect(state.settingsSubpage).toBe("appearance");

    const backToSettings = resolveBackAction(state);
    expect(backToSettings.outcome).toBe("closed_settings_subpage");
    expect(getActiveLayer(backToSettings.next)).toBe("settings");
    expect(backToSettings.next.settingsSubpage).toBeNull();

    const reopened = openSettingsSubpageState(backToSettings.next, "appearance");
    const homeReset = applyExplicitHomeIntent(reopened, { seq: 15 });
    expect(homeReset.applied).toBe(true);
    expect(getActiveLayer(homeReset.next)).toBe("home");
    expect(homeReset.next.settingsOpen).toBe(false);
    expect(homeReset.next.settingsSubpage).toBeNull();
  });

  it("supports background settings and real-wallpaper preview with Back stepping (preview -> background -> settings -> home) and HOME reset", () => {
    let state = openSettingsState(createInitialNavigationState());
    state = openSettingsSubpageState(state, "background");
    expect(getActiveLayer(state)).toBe("settings_subpage");
    expect(state.settingsSubpage).toBe("background");

    state = openSettingsSubpageState(state, "background_preview");
    expect(getActiveLayer(state)).toBe("wallpaper_preview");
    expect(state.settingsSubpage).toBe("background_preview");

    // 1st Back returns from preview to background settings
    const back1 = resolveBackAction(state);
    expect(back1.outcome).toBe("closed_wallpaper_preview");
    expect(getActiveLayer(back1.next)).toBe("settings_subpage");
    expect(back1.next.settingsSubpage).toBe("background");

    // 2nd Back returns from background settings to settings top
    const back2 = resolveBackAction(back1.next);
    expect(back2.outcome).toBe("closed_settings_subpage");
    expect(getActiveLayer(back2.next)).toBe("settings");
    expect(back2.next.settingsSubpage).toBeNull();

    // 3rd Back returns from settings top to home
    const back3 = resolveBackAction(back2.next);
    expect(back3.outcome).toBe("closed_settings");
    expect(getActiveLayer(back3.next)).toBe("home");

    // Explicit HOME Intent from wallpaper preview jumps directly to home
    const inPreviewAgain = openSettingsSubpageState(
      openSettingsSubpageState(openSettingsState(back3.next), "background"),
      "background_preview",
    );
    const homeReset = applyExplicitHomeIntent(inPreviewAgain, { seq: 20 });
    expect(homeReset.applied).toBe(true);
    expect(getActiveLayer(homeReset.next)).toBe("home");
    expect(homeReset.next.settingsOpen).toBe(false);
    expect(homeReset.next.settingsSubpage).toBeNull();

    // closeSettingsSubpageState steps background_preview -> background -> null
    const closedPreview = closeSettingsSubpageState(inPreviewAgain);
    expect(closedPreview.settingsSubpage).toBe("background");
    const closedBg = closeSettingsSubpageState(closedPreview);
    expect(closedBg.settingsSubpage).toBeNull();
  });

  it("unmounts background settings and hides underlying screens only while wallpaper preview is active", () => {
    const home = createInitialNavigationState();
    expect(resolveWallpaperPreviewRenderPolicy(home, { hasPreviewDraft: false })).toEqual({
      showBackgroundSettings: false,
      showWallpaperPreview: false,
      hideUnderlyingScreens: false,
    });

    const bgSettings = openSettingsSubpageState(openSettingsState(home), "background");
    expect(resolveWallpaperPreviewRenderPolicy(bgSettings, { hasPreviewDraft: false })).toEqual({
      showBackgroundSettings: true,
      showWallpaperPreview: false,
      hideUnderlyingScreens: false,
    });

    const preview = openSettingsSubpageState(bgSettings, "background_preview");
    expect(resolveWallpaperPreviewRenderPolicy(preview, { hasPreviewDraft: true })).toEqual({
      showBackgroundSettings: false,
      showWallpaperPreview: true,
      hideUnderlyingScreens: true,
    });

    // If preview draft is absent, underlying screens must not be hidden without a visible preview
    expect(resolveWallpaperPreviewRenderPolicy(preview, { hasPreviewDraft: false })).toEqual({
      showBackgroundSettings: false,
      showWallpaperPreview: false,
      hideUnderlyingScreens: false,
    });

    // Closing preview via Back / Cancel / Apply restores BackgroundSettingsScreen and unhides underlying screens
    const returnedToBg = resolveBackAction(preview).next;
    expect(resolveWallpaperPreviewRenderPolicy(returnedToBg, { hasPreviewDraft: false })).toEqual({
      showBackgroundSettings: true,
      showWallpaperPreview: false,
      hideUnderlyingScreens: false,
    });

    // Explicit HOME Intent from preview restores HomeScreen cleanly
    const returnedHome = applyExplicitHomeIntent(preview, { seq: 30 }).next;
    expect(resolveWallpaperPreviewRenderPolicy(returnedHome, { hasPreviewDraft: false })).toEqual({
      showBackgroundSettings: false,
      showWallpaperPreview: false,
      hideUnderlyingScreens: false,
    });
  });

  it("supports clock_target and date_target subpages with Back, HOME reset, launch reset, and wallpaper preview non-interference", () => {
    for (const subpage of ["clock_target", "date_target"] as const) {
      let state = openSettingsState(createInitialNavigationState());
      const seqBefore = state.userNavigationSeq;
      state = openSettingsSubpageState(state, subpage);
      expect(getActiveLayer(state)).toBe("settings_subpage");
      expect(state.settingsSubpage).toBe(subpage);
      expect(state.userNavigationSeq).toBeGreaterThan(seqBefore);
      expect(resolveWallpaperPreviewRenderPolicy(state, { hasPreviewDraft: false })).toEqual({
        showBackgroundSettings: false,
        showWallpaperPreview: false,
        hideUnderlyingScreens: false,
      });

      // Back 1 -> settings top
      const back1 = resolveBackAction(state);
      expect(back1.outcome).toBe("closed_settings_subpage");
      expect(getActiveLayer(back1.next)).toBe("settings");
      expect(back1.next.settingsSubpage).toBeNull();

      // Back 2 -> home
      const back2 = resolveBackAction(back1.next);
      expect(back2.outcome).toBe("closed_settings");
      expect(getActiveLayer(back2.next)).toBe("home");

      // Explicit HOME Intent from target subpage -> home
      const reopened = openSettingsSubpageState(openSettingsState(back2.next), subpage);
      const homeReset = applyExplicitHomeIntent(reopened, { seq: 40 });
      expect(homeReset.applied).toBe(true);
      expect(getActiveLayer(homeReset.next)).toBe("home");
      expect(homeReset.next.settingsOpen).toBe(false);
      expect(homeReset.next.settingsSubpage).toBeNull();

      // applyLaunchSuccessReset from target subpage -> home
      const launchReset = applyLaunchSuccessReset(reopened);
      expect(getActiveLayer(launchReset)).toBe("home");
      expect(launchReset.settingsOpen).toBe(false);
      expect(launchReset.settingsSubpage).toBeNull();
    }
  });
});
