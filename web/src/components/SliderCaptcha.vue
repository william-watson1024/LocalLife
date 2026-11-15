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

const offset = ref(0)        // 当前拖动距离（像素，按显示尺寸）
const dragging = ref(false)

const wrap = ref(null)
const displayWidth = ref(320)
let startX = 0
let startOffset = 0
let trackPoints = []
let dragStartAt = 0

const scale = computed(() => (data.value ? displayWidth.value / data.value.bgWidth : 1))
const tplDisplayWidth = computed(() => (data.value ? data.value.tplWidth * scale.value : 0))
const maxOffset = computed(() =>
  data.value ? data.value.bgWidth * scale.value - tplDisplayWidth.value : 0
)
const offsetImagePx = computed(() =>
  data.value ? offset.value / scale.value : 0
)
const bgDisplayHeight = computed(() => (data.value ? data.value.bgHeight * scale.value : 0))

// 拼图块用「底图 + 形状遮罩」合成，才是真实的挖图效果；
// 直接贴模板图只会得到一个白色轮廓。
const pieceStyle = computed(() => {
  if (!data.value) return {}
  const bgUrl = data.value.backgroundImage
  const maskUrl = data.value.templateImage
  const w = tplDisplayWidth.value
  const h = bgDisplayHeight.value
  return {
    width: w + "px",
    height: h + "px",
    backgroundImage: 'url("' + bgUrl + '")',
    backgroundSize: displayWidth.value + "px " + h + "px",
    backgroundPosition: -offset.value + "px 0px",
    WebkitMaskImage: 'url("' + maskUrl + '")',
    maskImage: 'url("' + maskUrl + '")',
    WebkitMaskSize: w + "px " + h + "px",
    maskSize: w + "px " + h + "px",
    WebkitMaskRepeat: "no-repeat",
    maskRepeat: "no-repeat",
    transform: "translateX(" + offset.value + "px)"
  }
})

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
  // 轨迹要按「底图像素」记录，库里算的是 (末点x − 首点x) / 底图宽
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
    <div ref="wrap" class="sc-stage" :style="{ aspectRatio: data ? data.bgWidth + '/' + data.bgHeight : '5/3' }">
      <template v-if="data">
        <img class="sc-bg" :src="data.backgroundImage" alt="" draggable="false" />
        <div class="sc-shade" :class="{ gone: passed }"></div>
        <div class="sc-piece" :class="{ landed: passed }" :style="pieceStyle"></div>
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
.sc-stage {
  position: relative;
  width: 100%;
  border-radius: 10px;
  overflow: hidden;
  background: #0b0b0e;
  border: 1px solid rgba(196, 158, 58, .25);
  user-select: none;
}
.sc-bg { position: absolute; inset: 0; width: 100%; height: 100%; object-fit: cover; display: block; z-index: 0; }
/* 背景压暗一层：拼图块保持原图，自然就“亮”出来了；拼上之后遮罩淡出，画面无缝 */
.sc-shade {
  position: absolute; inset: 0; z-index: 1;
  background: rgba(0, 0, 0, .34);
  transition: opacity .35s ease;
  pointer-events: none;
}
.sc-shade.gone { opacity: 0; }
.sc-piece {
  position: absolute; top: 0; left: 0; z-index: 2;
  will-change: transform;
  /* 内容保持原图，只靠外发光和提亮做高亮；拼上之后把高亮去掉，画面才无缝 */
  filter:
    drop-shadow(0 0 2px rgba(255, 250, 225, 1))
    drop-shadow(0 0 2px rgba(255, 250, 225, 1))
    drop-shadow(0 0 2px rgba(255, 236, 170, 1))
    drop-shadow(0 0 4px rgba(224, 190, 90, .95))
    drop-shadow(0 6px 14px rgba(0, 0, 0, .9))
    brightness(1.16) saturate(1.08);
  transition: filter .25s ease;
}
.sc-placeholder {
  position: absolute; inset: 0; display: flex; align-items: center; justify-content: center;
  color: var(--text-3); font-size: 12px; letter-spacing: .2em;
}
.sc-passed {
  position: absolute; right: 8px; top: 8px;
  border: none; border-radius: 999px; padding: 3px 10px;
  background: rgba(127, 174, 106, .9); color: #07120a; font-size: 11px; font-weight: 700;
}
.sc-bar {
  position: relative; margin-top: 10px; height: 42px; border-radius: 999px;
  background: rgba(255, 255, 255, .04);
  border: 1px solid rgba(196, 158, 58, .22);
  overflow: hidden;
}
.sc-fill {
  position: absolute; left: 0; top: 0; bottom: 0;
  background: linear-gradient(90deg, rgba(217, 182, 78, .18), rgba(217, 182, 78, .05));
}
.sc-thumb {
  position: absolute; left: 0; top: 0; width: 42px; height: 42px;
  display: flex; align-items: center; justify-content: center;
  border-radius: 999px; cursor: grab; touch-action: none;
  background: linear-gradient(135deg, #d9b64e, #f0d98b 50%, #b8922a);
  color: #241c05; font-weight: 700; font-size: 16px;
  box-shadow: 0 4px 14px rgba(201, 162, 39, .35);
}
.sc-piece.landed {
  filter: none;
}
.sc-bar.done .sc-thumb { background: linear-gradient(135deg, #7fae6a, #a8cf93); cursor: default; }
.sc-tip {
  position: absolute; inset: 0; display: flex; align-items: center; justify-content: center;
  font-size: 12px; letter-spacing: .12em; color: var(--text-3); pointer-events: none;
}
.sc-foot { display: flex; align-items: center; justify-content: space-between; margin-top: 8px; }
.sc-hint { font-size: 11px; color: var(--text-3); }
.sc-err { font-size: 11px; color: #e07878; }
.sc-refresh {
  background: none; border: none; color: var(--gold-3); font-size: 11px;
  cursor: pointer; letter-spacing: .08em;
}
.sc-refresh:disabled { opacity: .4; cursor: default; }
</style>