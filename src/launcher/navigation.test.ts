import { describe, expect, it } from "vite-plus/test";
import {
  applyExplicitHomeIntent,
  applyLaunchSuccessReset,
  closeDrawerState,
  createInitialNavigationState,
  getActiveLayer,
  isAtHomeScreen,
  openActionSheetState,
  openDrawerState,
  openMetadataFromSheetState,
  openSettingsState,
  resolveBackAction,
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
});
