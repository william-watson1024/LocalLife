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
.is-assistant .agent-bubble.has-markdown { white-space: normal; }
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

.agent-tool-list {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  max-width: 100%;
}
.agent-tool {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 8px;
  border: 1px solid rgba(255, 255, 255, .075);
  border-radius: 999px;
  background: rgba(255, 255, 255, .025);
  color: var(--text-3);
  font-size: 10.5px;
  line-height: 1.5;
  letter-spacing: .03em;
}
.agent-tool-dot {
  width: 4px;
  height: 4px;
  border-radius: 50%;
  background: currentColor;
  opacity: .7;
}
.agent-tool.is-running { color: var(--gold-3); }
.agent-tool.is-running .agent-tool-dot { animation: agent-pulse 1s infinite ease-in-out; }
.agent-tool.is-ok { color: #9dbd8b; }
.agent-tool.is-error {
  color: #e79a97;
  border-color: rgba(217, 83, 79, .24);
}
@keyframes agent-pulse {
  0%, 100% { opacity: .35; transform: scale(.8); }
  50% { opacity: 1; transform: scale(1.2); }
}

.agent-cards {
  display: flex;
  flex-direction: column;
  gap: 7px;
  width: 100%;
  min-width: 0;
}
.agent-actions {
  display: flex;
  flex-direction: column;
  gap: 7px;
  width: 100%;
  min-width: 0;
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
