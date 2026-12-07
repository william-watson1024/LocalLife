<script setup>
import AgentActionCard from './AgentActionCard.vue'
import AgentMarkdown from './AgentMarkdown.vue'
import AgentToolCard from './AgentToolCard.vue'
import { toolRunningLabel } from './agentFormat'

defineProps({
  message: { type: Object, required: true }
})
const emit = defineEmits(['action-update'])

function toolText(tool) {
  if (tool.status === 'running') return toolRunningLabel(tool.name)
  if (tool.status === 'error') return tool.summary || '查询失败'
  return tool.summary || '已完成'
}

function forwardAction(action, patch) {
  emit('action-update', { actionId: action.actionId, patch })
}
</script>

<template>
  <div class="agent-msg" :class="'is-' + message.role">
    <div v-if="message.role === 'assistant'" class="agent-avatar" aria-hidden="true">AI</div>

    <div class="agent-msg-main">
      <div
        v-if="message.text || message.streaming"
        class="agent-bubble"
        :class="{ 'has-markdown': message.role === 'assistant' && message.text }"
      >
        <AgentMarkdown
          v-if="message.role === 'assistant' && message.text"
          :content="message.text"
        />
        <span v-else-if="message.text" class="agent-text">{{ message.text }}</span>
        <span v-else class="agent-dots" aria-label="正在回复"><i></i><i></i><i></i></span>
      </div>

      <div v-if="message.tools?.length" class="agent-tool-list">
        <span
          v-for="t in message.tools"
          :key="t.callId"
          class="agent-tool"
          :class="'is-' + t.status"
        >
          <i class="agent-tool-dot" aria-hidden="true"></i>{{ toolText(t) }}
        </span>
      </div>

      <div v-if="message.cards?.length" class="agent-cards">
        <AgentToolCard v-for="c in message.cards" :key="c.id" :card="c" />
      </div>

      <div v-if="message.actions?.length" class="agent-actions">
        <AgentActionCard
          v-for="a in message.actions"
          :key="a.actionId"
          :action="a"
          @update="forwardAction(a, $event)"
        />
      </div>

      <p v-if="message.error" class="agent-error" role="alert">{{ message.error }}</p>
    </div>
  </div>
</template>

<style scoped>
.agent-msg {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  margin: 0 0 16px;
}
.agent-msg.is-user { justify-content: flex-end; }

.agent-avatar {
  flex: 0 0 28px;
  width: 28px;
  height: 28px;
  margin-top: 2px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 10px;
  font-weight: 800;
  letter-spacing: .06em;
  color: var(--lime);
  background: var(--ink);
}

.agent-msg-main {
  min-width: 0;
  max-width: 86%;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.is-user .agent-msg-main { max-width: 82%; align-items: flex-end; }

.agent-bubble {
  padding: 12px 14px;
  border-radius: 0;
  font-size: 14px;
  line-height: 1.75;
  word-break: break-word;
  white-space: pre-wrap;
}
.is-assistant .agent-bubble {
  border: 2px solid var(--ink);
  background: var(--ink-1);
  color: var(--ink);
}
.is-assistant .agent-bubble.has-markdown { white-space: normal; }
.is-user .agent-bubble {
  border: 2px solid var(--ink);
  background: var(--ink);
  color: #fff;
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
  width: 6px;
  height: 6px;
  background: var(--ink);
  opacity: .35;
  animation: agent-blink 1.2s infinite ease-in-out;
}
.agent-dots i:nth-child(2) { animation-delay: .16s; }
.agent-dots i:nth-child(3) { animation-delay: .32s; }
@keyframes agent-blink {
  0%, 80%, 100% { opacity: .2; transform: translateY(0); }
  40% { opacity: 1; transform: translateY(-2px); }
}

.agent-tool-list {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  max-width: 100%;
}
.agent-tool {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 8px;
  border: 1.5px solid var(--ink);
  border-radius: 0;
  background: var(--ink-1);
  color: var(--ink-soft);
  font-size: 12px;
  line-height: 1.5;
  letter-spacing: .02em;
}
.agent-tool-dot {
  width: 6px;
  height: 6px;
  background: currentColor;
}
.agent-tool.is-running {
  background: var(--lime);
  color: var(--ink);
}
.agent-tool.is-running .agent-tool-dot { animation: agent-pulse 1s infinite ease-in-out; }
.agent-tool.is-ok { color: var(--ink-soft); }
.agent-tool.is-error {
  border-color: var(--danger);
  color: var(--danger);
}
@keyframes agent-pulse {
  0%, 100% { opacity: .35; transform: scale(.8); }
  50% { opacity: 1; transform: scale(1.2); }
}

.agent-cards {
  display: flex;
  flex-direction: column;
  gap: 8px;
  width: 100%;
  min-width: 0;
}
.agent-actions {
  display: flex;
  flex-direction: column;
  gap: 8px;
  width: 100%;
  min-width: 0;
}

.agent-error {
  margin: 0;
  padding: 8px 12px;
  border: 1.5px solid var(--danger);
  border-left-width: 6px;
  border-radius: 0;
  background: var(--ink-1);
  color: var(--danger);
  font-size: 13px;
  line-height: 1.65;
  white-space: pre-wrap;
}
</style>
