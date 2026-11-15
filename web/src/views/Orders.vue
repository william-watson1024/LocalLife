<script setup>
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '../api'
import PageState from '../components/PageState.vue'

const router = useRouter()
const list = ref([])
const loading = ref(true)
const status = ref('')
const detail = ref(null)
const drawer = ref(false)

const statusMap = {
  10: { text: '待支付', cls: 'status-10' },
  20: { text: '已支付', cls: 'status-20' },
  30: { text: '已取消', cls: 'status-30' },
  40: { text: '已超时', cls: 'status-40' },
  50: { text: '异常', cls: 'status-50' }
}

async function load() {
  loading.value = true
  try {
    list.value = await api.myOrders(status.value)
  } finally {
    loading.value = false
  }
}

async function openDetail(o) {
  detail.value = await api.order(o.orderNo)
  drawer.value = true
}

async function goPay(o) {
  try {
    const res = await api.prepay(o.orderNo)
    router.push(res.payUrl)
  } catch { /* 已提示：状态不允许或已超时 */ }
}

async function cancel(o) {
  try {
    await ElMessageBox.confirm('取消后库存与优惠券会立即释放，确定吗？', '取消订单', {
      confirmButtonText: '确定取消',
      cancelButtonText: '再想想',
      type: 'warning'
    })
  } catch { return }

  try {
    await api.cancelOrder(o.orderNo)
    ElMessage.success('已取消')
    await load()
    if (drawer.value) detail.value = await api.order(o.orderNo)
  } catch { /* 已提示 */ }
}

const fmt = (t) => (t ? String(t).replace('T', ' ').slice(0, 19) : '—')

onMounted(load)
</script>

<template>
  <div class="page">
    <section style="padding:40px 0 30px">
      <p class="eyebrow">Orders</p>
      <h1 class="hero-title" style="font-size:clamp(30px,4vw,46px);margin-top:14px">
        我的<span class="gold-text">订单</span>
      </h1>
      <p class="hero-sub">每一笔都留痕，每一步都可查。</p>
    </section>

    <div style="display:flex;gap:12px;align-items:center;margin-bottom:24px;flex-wrap:wrap">
      <el-select v-model="status" placeholder="全部状态" clearable size="large" style="width:170px" @change="load">
        <el-option label="待支付" value="10" />
        <el-option label="已支付" value="20" />
        <el-option label="已取消" value="30" />
        <el-option label="已超时" value="40" />
      </el-select>
      <button class="btn-ghost" @click="load">刷新</button>
      <span class="dim" style="margin-left:auto">共 {{ list.length }} 笔</span>
    </div>

    <PageState :loading="loading" :empty="!list.length" empty-text="还没有订单">
      <div class="order-wrap panel">
        <el-table :data="list" style="width:100%">
          <el-table-column prop="productTitle" label="套餐" min-width="200" />
          <el-table-column prop="orderNo" label="订单号" min-width="200">
            <template #default="{ row }"><span class="dim">{{ row.orderNo }}</span></template>
          </el-table-column>
          <el-table-column label="金额" width="130">
            <template #default="{ row }">
              <span style="font-family:var(--font-serif);color:var(--gold-4);font-size:16px">¥{{ row.payAmount }}</span>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="130">
            <template #default="{ row }">
              <span class="status-pill" :class="statusMap[row.status]?.cls">
                {{ statusMap[row.status]?.text || row.status }}
              </span>
            </template>
          </el-table-column>
          <el-table-column label="下单时间" width="180">
            <template #default="{ row }"><span class="dim">{{ fmt(row.createdAt) }}</span></template>
          </el-table-column>
          <el-table-column label="操作" width="200" fixed="right">
            <template #default="{ row }">
              <el-button size="small" text type="primary" @click="openDetail(row)">详情</el-button>
              <el-button v-if="row.status === 10" size="small" text type="success" @click="goPay(row)">去支付</el-button>
              <el-button v-if="row.status === 10" size="small" text type="danger" @click="cancel(row)">取消</el-button>
            </template>
          </el-table-column>
        </el-table>
      </div>
    </PageState>

    <el-drawer v-model="drawer" title="订单详情" size="440px">
      <el-descriptions v-if="detail" :column="1" border>
        <el-descriptions-item label="订单号">{{ detail.orderNo }}</el-descriptions-item>
        <el-descriptions-item label="套餐">{{ detail.productTitle }}</el-descriptions-item>
        <el-descriptions-item label="数量">{{ detail.quantity }}</el-descriptions-item>
        <el-descriptions-item label="原价">¥{{ detail.originalAmount }}</el-descriptions-item>
        <el-descriptions-item label="优惠">−¥{{ detail.discountAmount }}</el-descriptions-item>
        <el-descriptions-item label="应付">
          <span style="font-family:var(--font-serif);color:var(--gold-4);font-size:18px">¥{{ detail.payAmount }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="状态">
          <span class="status-pill" :class="statusMap[detail.status]?.cls">{{ statusMap[detail.status]?.text }}</span>
        </el-descriptions-item>
        <el-descriptions-item label="下单时间">{{ fmt(detail.createdAt) }}</el-descriptions-item>
        <el-descriptions-item label="支付截止">{{ fmt(detail.payDeadline) }}</el-descriptions-item>
      </el-descriptions>

      <div v-if="detail && detail.status === 10" style="margin-top:22px;display:flex;gap:10px">
        <button class="btn-gold" style="flex:1" @click="goPay(detail)">去支付</button>
        <button class="btn-ghost" style="flex:1" @click="cancel(detail)">取消订单</button>
      </div>
    </el-drawer>
  </div>
</template>