<script setup lang="ts" vapor>
import { ref } from "vue";
import { shouldLaunchOnEnter } from "../launcher/logic";

const {
  query,
  resultCount,
  disabled = false,
  submitOnEnter = true,
  placeholder = "アプリを検索",
  ariaLabel = "アプリを検索",
} = defineProps<{
  query: string;
  resultCount: number;
  disabled?: boolean;
  submitOnEnter?: boolean;
  placeholder?: string;
  ariaLabel?: string;
}>();

const emit = defineEmits<{
  "update:query": [value: string];
  clear: [];
  submitFirst: [];
}>();

const inputRef = ref<HTMLInputElement | null>(null);
const isComposing = ref(false);
let lastCompositionEndAtMs: number | null = null;

function handleInput(event: Event): void {
  const target = event.target as HTMLInputElement;
  emit("update:query", target.value);
}

function handleCompositionStart(): void {
  isComposing.value = true;
}

function handleCompositionEnd(): void {
  isComposing.value = false;
  lastCompositionEndAtMs = Date.now();
}

function handleKeyDown(event: KeyboardEvent): void {
  if (!submitOnEnter || event.key !== "Enter") {
    return;
  }
  const allowed = shouldLaunchOnEnter({
    key: event.key,
    query,
    resultCount,
    isComposing: isComposing.value,
    eventIsComposing: event.isComposing,
    keyCode: event.keyCode,
    nowMs: Date.now(),
    lastCompositionEndAtMs,
  });
  if (!allowed) {
    return;
  }
  event.preventDefault();
  emit("submitFirst");
}

function handleClear(): void {
  emit("clear");
  inputRef.value?.focus();
}

function blurInput(): void {
  inputRef.value?.blur();
}

defineExpose({
  blurInput,
});
</script>

<template>
  <div class="search-dock">
    <div class="search-field">
      <svg
        aria-hidden="true"
        class="search-icon"
        fill="none"
        height="18"
        stroke="currentColor"
        stroke-linecap="round"
        stroke-linejoin="round"
        stroke-width="1.8"
        viewBox="0 0 24 24"
        width="18"
      >
        <circle cx="11" cy="11" r="7" />
        <path d="m20 20-3.5-3.5" />
      </svg>

      <input
        ref="inputRef"
        class="search-input"
        :enterkeyhint="submitOnEnter ? 'go' : 'search'"
        type="search"
        :value="query"
        :disabled="disabled"
        :aria-label="ariaLabel"
        autocapitalize="off"
        autocomplete="off"
        :placeholder="placeholder"
        spellcheck="false"
        @input="handleInput"
        @compositionstart="handleCompositionStart"
        @compositionend="handleCompositionEnd"
        @keydown="handleKeyDown"
      />

      <button
        v-if="query.length > 0"
        type="button"
        aria-label="検索をクリア"
        class="search-clear-btn"
        @mousedown.prevent
        @click="handleClear"
      >
        <svg
          aria-hidden="true"
          fill="none"
          height="18"
          stroke="currentColor"
          stroke-linecap="round"
          stroke-linejoin="round"
          stroke-width="1.8"
          viewBox="0 0 24 24"
          width="18"
        >
          <path d="M18 6 6 18" />
          <path d="m6 6 12 12" />
        </svg>
      </button>
    </div>
  </div>
</template>
