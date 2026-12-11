<script setup lang="ts" vapor>
import { ref, watch } from "vue";
import type { SettingsPersistenceSnapshot } from "../launcher/settingsSync";

const { snapshot, showCorruptNotice = false } = defineProps<{
  snapshot: SettingsPersistenceSnapshot;
  showCorruptNotice?: boolean;
}>();

const emit = defineEmits<{
  retryLoad: [];
  retrySave: [];
  revert: [];
  resetUnsupported: [];
}>();

const confirmingReset = ref(false);

watch(
  () => snapshot.hydrationPhase,
  (phase) => {
    if (phase !== "unsupported_version") {
      confirmingReset.value = false;
    }
  },
);

function handleRequestReset(): void {
  confirmingReset.value = true;
}

function handleCancelReset(): void {
  confirmingReset.value = false;
}

function handleConfirmReset(): void {
  emit("resetUnsupported");
}
</script>

<template>
  <div
    v-if="snapshot.hydrationPhase === 'unsupported_version'"
    class="inline-banner inline-banner--warning"
    data-home-non-blank
    role="alert"
  >
    <div class="inline-banner-stack">
      <span class="inline-banner-text">
        新しい形式（v{{ snapshot.detectedSchemaVersion ?? "?" }}）の設定データが保存されています。
        既存データを保護するため自動保存を停止し、初期値で表示しています。
      </span>
      <span v-if="snapshot.resetError" class="inline-banner-suberror">
        初期化に失敗しました: {{ snapshot.resetError }}
      </span>
    </div>
    <div class="inline-banner-actions">
      <template v-if="!confirmingReset">
        <button
          type="button"
          class="text-btn"
          :disabled="snapshot.isResettingUnsupported"
          @click="handleRequestReset"
        >
          設定を初期化
        </button>
      </template>
      <template v-else>
        <button
          type="button"
          class="text-btn text-btn--danger"
          :disabled="snapshot.isResettingUnsupported"
          @click="handleConfirmReset"
        >
          {{ snapshot.isResettingUnsupported ? "初期化中..." : "本当に初期化する" }}
        </button>
        <button
          type="button"
          class="text-btn"
          :disabled="snapshot.isResettingUnsupported"
          @click="handleCancelReset"
        >
          キャンセル
        </button>
      </template>
    </div>
  </div>

  <div
    v-else-if="snapshot.hydrationPhase === 'load_failed'"
    class="inline-banner inline-banner--error"
    data-home-non-blank
    role="alert"
  >
    <span class="inline-banner-text">
      設定の読み込みに失敗しました（{{
        snapshot.loadError
      }}）。既存データを保護するため保存を一時停止しています。
    </span>
    <div class="inline-banner-actions">
      <button
        type="button"
        class="text-btn"
        :disabled="snapshot.isLoading"
        @click="emit('retryLoad')"
      >
        {{ snapshot.isLoading ? "読込中..." : "再読み込み" }}
      </button>
      <button
        v-if="snapshot.pendingEarlyOpCount > 0"
        type="button"
        class="text-btn"
        :disabled="snapshot.isLoading"
        @click="emit('revert')"
      >
        変更を破棄
      </button>
    </div>
  </div>

  <div
    v-else-if="snapshot.saveError"
    class="inline-banner inline-banner--error"
    data-home-non-blank
    role="alert"
  >
    <span class="inline-banner-text">
      設定の保存に失敗しました（{{ snapshot.saveError }}）。変更は画面上に保持されています。
    </span>
    <div class="inline-banner-actions">
      <button
        type="button"
        class="text-btn"
        :disabled="snapshot.isSaving"
        @click="emit('retrySave')"
      >
        {{ snapshot.isSaving ? "保存中..." : "再試行" }}
      </button>
      <button type="button" class="text-btn" :disabled="snapshot.isSaving" @click="emit('revert')">
        元に戻す
      </button>
    </div>
  </div>

  <div
    v-else-if="showCorruptNotice && snapshot.nativeLoadStatus === 'corrupt'"
    class="inline-banner inline-banner--warning"
    data-home-non-blank
    role="status"
  >
    <span class="inline-banner-text">
      破損した設定データを検出したため、初期設定で復旧しました。
    </span>
  </div>
</template>
