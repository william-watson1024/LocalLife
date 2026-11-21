<script setup>
defineProps({
  message: { type: Object, required: true }
})
</script>

<template>
  <div class="agent-msg" :class="'is-' + message.role">
    <div v-if="message.role === 'assistant'" class="agent-avatar" aria-hidden="true">AI</div>

    <div class="agent-msg-main">
      <div v-if="message.text || message.streaming" class="agent-bubble">
        <span v-if="message.text" class="agent-text">{{ message.text }}</span>
        <span v-else class="agent-dots" aria-label="正在回复"><i></i><i></i><i></i></span>
      </div>

      <p v-if="message.error" class="agent-error" role="alert">{{ message.error }}</p>
    </div>
  </div>
</template>

<style scoped>
.agent-msg {
  display: flex;
  align-items: flex-start;
  gap: 9px;
  margin: 0 0 16px;
}
.agent-msg.is-user { justify-content: flex-end; }

.agent-avatar {
  flex: 0 0 26px;
  width: 26px;
  height: 26px;
  margin-top: 3px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 9px;
  font-weight: 700;
  letter-spacing: .04em;
  color: #241c05;
  background: linear-gradient(135deg, var(--gold-2), var(--gold-4));
  box-shadow: 0 3px 10px rgba(0, 0, 0, .35);
}

.agent-msg-main {
  min-width: 0;
  max-width: 86%;
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.is-user .agent-msg-main { max-width: 82%; align-items: flex-end; }

.agent-bubble {
  padding: 10px 13px;
  border-radius: 14px;
  font-size: 13.5px;
  line-height: 1.75;
  word-break: break-word;
  white-space: pre-wrap;
}
.is-assistant .agent-bubble {
  border: 1px solid var(--line);
  border-top-left-radius: 5px;
  background: rgba(255, 255, 255, .035);
  color: var(--text-1);
}
.is-user .agent-bubble {
  border: 1px solid rgba(217, 182, 78, .32);
  border-top-right-radius: 5px;
  background: linear-gradient(135deg, rgba(217, 182, 78, .20), rgba(217, 182, 78, .09));
  color: var(--text-1);
}
.agent-text { display: block; }

.agent-dots {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 18px;
  padding: 0 2px;
}
.agent-dots i {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: var(--gold-3);
  opacity: .35;
  animation: agent-blink 1.2s infinite ease-in-out;
}
.agent-dots i:nth-child(2) { animation-delay: .16s; }
.agent-dots i:nth-child(3) { animation-delay: .32s; }
@keyframes agent-blink {
  0%, 80%, 100% { opacity: .25; transform: translateY(0); }
  40% { opacity: 1; transform: translateY(-2px); }
}

.agent-error {
  margin: 0;
  padding: 7px 10px;
  border-radius: 9px;
  border: 1px solid rgba(217, 83, 79, .26);
  background: rgba(217, 83, 79, .08);
  color: #e79a97;
  font-size: 12px;
  line-height: 1.65;
  white-space: pre-wrap;
}
</style>
