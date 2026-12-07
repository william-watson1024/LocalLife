<script setup>
import { ref, computed, onMounted, onBeforeUnmount, nextTick } from 'vue'
import { api } from '../api'

const emit = defineEmits(['success'])

const loading = ref(false)
const data = ref(null)
const error = ref('')
const verifying = ref(false)
const passed = ref(false)
const passedToken = ref('')

const offset = ref(0)
const dragging = ref(false)

const wrap = ref(null)
const displayWidth = ref(320)
let startX = 0
let startOffset = 0
let trackPoints = []
let dragStartAt = 0

const scale = computed(() => (data.value ? displayWidth.value / data.value.bgWidth : 1))
const tplDisplayWidth = computed(() => (data.value ? data.value.tplWidth * scale.value : 0))
const bgDisplayHeight = computed(() => (data.value ? data.value.bgHeight * scale.value : 0))
const maxOffset = computed(() =>
  data.value ? (data.value.bgWidth - data.value.tplWidth) * scale.value : 0
)
const offsetImagePx = computed(() => (data.value ? offset.value / scale.value : 0))

async function load() {
  loading.value = true
  error.value = ''
  offset.value = 0
  passed.value = false
  passedToken.value = ''
  try {
    data.value = await api.sliderCaptcha()
    await nextTick()
    measure()
  } catch (e) {
    error.value = e.message || '验证码加载失败'
  } finally {
    loading.value = false
  }
}

function measure() {
  if (wrap.value) displayWidth.value = wrap.value.clientWidth
}

function onPointerDown(e) {
  if (passed.value || verifying.value || !data.value) return
  dragging.value = true
  startX = e.clientX
  startOffset = offset.value
  dragStartAt = Date.now()
  trackPoints = [{ x: 0, y: 0, t: 0 }]
  e.currentTarget.setPointerCapture?.(e.pointerId)
}

function onPointerMove(e) {
  if (!dragging.value) return
  const next = startOffset + (e.clientX - startX)
  offset.value = Math.max(0, Math.min(maxOffset.value, next))
  trackPoints.push({
    x: Math.round(offset.value / scale.value),
    y: 0,
    t: Date.now() - dragStartAt
  })
}

async function onPointerUp() {
  if (!dragging.value) return
  dragging.value = false
  if (offset.value < 5) return

  verifying.value = true
  error.value = ''
  try {
    trackPoints.push({ x: Math.round(offsetImagePx.value), y: 0, t: Date.now() - dragStartAt })
    const res = await api.verifySlider({
      captchaId: data.value.captchaId,
      trackList: trackPoints,
      bgImageWidth: data.value.bgWidth,
      bgImageHeight: data.value.bgHeight,
      templateImageWidth: data.value.tplWidth,
      templateImageHeight: data.value.tplHeight
    })
    passed.value = true
    passedToken.value = res.passToken
    emit('success', res.passToken)
  } catch (e) {
    error.value = e.message || '验证失败'
    offset.value = 0
    await load()
  } finally {
    verifying.value = false
  }
}

defineExpose({ reset: load, token: passedToken })

onMounted(() => {
  load()
  window.addEventListener('resize', measure)
})
onBeforeUnmount(() => window.removeEventListener('resize', measure))
</script>

<template>
  <div class="slider-captcha">
    <div ref="wrap" class="sc-stage"
         :style="{ aspectRatio: data ? data.bgWidth + '/' + data.bgHeight : '5/3' }">
      <template v-if="data">
        <img class="sc-bg" :src="data.backgroundImage" alt="" draggable="false" />
        <img class="sc-piece" :class="{ landed: passed }" :src="data.templateImage" alt="" draggable="false"
             :style="{
               width: tplDisplayWidth + 'px',
               height: bgDisplayHeight + 'px',
               transform: 'translateX(' + offset + 'px)'
             }" />
      </template>
      <div v-else class="sc-placeholder">加载中…</div>

      <button v-if="passed" class="sc-passed">✓ 已验证</button>
    </div>

    <div class="sc-bar" :class="{ done: passed }">
      <div class="sc-fill" :style="{ width: offset + 22 + 'px' }"></div>
      <div class="sc-thumb"
           :style="{ transform: 'translateX(' + offset + 'px)' }"
           @pointerdown="onPointerDown"
           @pointermove="onPointerMove"
           @pointerup="onPointerUp"
           @pointercancel="onPointerUp">
        <span v-if="verifying">…</span>
        <span v-else-if="passed">✓</span>
        <span v-else>»</span>
      </div>
      <span class="sc-tip">{{ passed ? '验证通过' : verifying ? '校验中…' : '按住滑块，拖动完成拼图' }}</span>
    </div>

    <div class="sc-foot">
      <span v-if="error" class="sc-err">{{ error }}</span>
      <span v-else class="sc-hint">拖动上方滑块，把拼图对准缺口</span>
      <button type="button" class="sc-refresh" @click="load" :disabled="loading">换一张</button>
    </div>
  </div>
</template>

<style scoped>
.slider-captcha { width: 100%; }
/* 拼图舞台：白/浅灰底 + 2px 黑描边，弹窗里是一块方角面板 */
.sc-stage {
  position: relative;
  width: 100%;
  border: 2px solid var(--ink);
  border-radius: 0;
  overflow: hidden;
  background: var(--ink-4);
  user-select: none;
}
.sc-bg {
  position: absolute; inset: 0; z-index: 0;
  width: 100%; height: 100%; object-fit: cover; display: block;
}
/* 模板图里就是缺口那块的真实像素：直接平移，拖到位自然严丝合缝。
   只留一圈细白边 + 硬黑投影，不再用金色柔光。 */
.sc-piece {
  position: absolute; top: 0; left: 0; z-index: 2;
  will-change: transform;
  filter:
    drop-shadow(0 0 1px #fff)
    drop-shadow(0 0 2px rgba(10, 10, 10, .85))
    drop-shadow(0 3px 4px rgba(10, 10, 10, .45))
    brightness(1.03);
  transition: filter .3s ease;
}
.sc-piece.landed {
  filter: none;
}
.sc-placeholder {
  position: absolute; inset: 0; display: flex; align-items: center; justify-content: center;
  color: var(--ink-mute); font-size: 13px; letter-spacing: .08em;
}
.sc-passed {
  position: absolute; right: 8px; top: 8px;
  padding: 4px 8px;
  border: 1.5px solid var(--ink);
  border-radius: 0;
  background: var(--lime);
  color: var(--ink);
  font-size: 12px;
  font-weight: 700;
  letter-spacing: .04em;
}
/* 拖动条：白底黑描边，进度用荧光绿，滑块是墨黑方块 */
.sc-bar {
  position: relative; margin-top: 12px; height: 48px;
  border: 2px solid var(--ink);
  border-radius: 0;
  background: var(--ink-1);
  overflow: hidden;
}
.sc-fill {
  position: absolute; left: 0; top: 0; bottom: 0;
  background: var(--lime);
}
.sc-thumb {
  position: absolute; left: 0; top: 0; width: 44px; height: 44px;
  display: flex; align-items: center; justify-content: center;
  border-radius: 0; cursor: grab; touch-action: none;
  background: var(--ink);
  color: #fff; font-weight: 700; font-size: 16px;
}
.sc-bar.done .sc-thumb { background: var(--lime); color: var(--ink); cursor: default; }
.sc-tip {
  position: absolute; inset: 0; display: flex; align-items: center; justify-content: center;
  font-size: 13px; letter-spacing: .04em; color: var(--ink-soft); pointer-events: none;
}
.sc-foot { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-top: 12px; }
.sc-hint { font-size: 13px; color: var(--ink-mute); }
.sc-err { font-size: 13px; color: var(--danger); }
.sc-refresh {
  padding: 0 0 1px;
  background: none;
  border: 0;
  border-bottom: 2px solid var(--lime);
  color: var(--ink-soft);
  font-size: 13px;
  font-family: var(--font-sans);
  letter-spacing: .02em;
  cursor: pointer;
}
.sc-refresh:hover { color: var(--ink); }
.sc-refresh:disabled { opacity: .4; cursor: default; }
</style>