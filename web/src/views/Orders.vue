<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { api } from '../api'
import PageState from '../components/PageState.vue'

const list = ref([])
const loading = ref(true)
const status = ref('')
const detail = ref(null)
const drawer = ref(false)

const statusMap = {
  10: { text: '待支付', type: 'warning' },
  20: { text: '已支付', type: 'success' },
  30: { text: '已取消', type: 'info' },
  40: { text: '已超时', type: 'info' },
  50: { text: '异常', type: 'danger' }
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

async function cancel(o) {
  try {
    await ElMessageBox.confirm('取消后库存和优惠券会立即释放，确定取消吗？', '取消订单', {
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

function fmt(t) { return t ? String(t).replace('T', ' ').slice(0, 19) : '-' }

onMounted(load)
</script>

<template>
  <div class="page">
    <div class="page-title">我的订单</div>
    <div class="toolbar">
      <el-select v-model="status" placeholder="全部状态" clearable style="width:160px" @change="load">
        <el-option label="待支付" value="10" />
        <el-option label="已支付" value="20" />
        <el-option label="已取消" value="30" />
        <el-option label="已超时" value="40" />
      </el-select>
      <el-button @click="load">刷新</el-button>
      <span class="muted">共 {{ list.length }} 笔</span>
    </div>

    <PageState :loading="loading" :empty="!list.length" empty-text="还没有订单">
      <el-card shadow="never" :body-style="{ padding: '0' }">
        <el-table :data="list" style="width:100%">
          <el-table-column prop="productTitle" label="套餐" min-width="180" />
          <el-table-column prop="orderNo" label="订单号" min-width="180" />
          <el-table-column label="金额" width="120">
            <template #default="{ row }"><span class="price-small">¥{{ row.payAmount }}</span></template>
          </el-table-column>
          <el-table-column label="状态" width="110">
            <template #default="{ row }">
              <el-tag size="small" :type="statusMap[row.status]?.type">{{ statusMap[row.status]?.text || row.status }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="下单时间" width="170">
            <template #default="{ row }"><span class="muted">{{ fmt(row.createdAt) }}</span></template>
          </el-table-column>
          <el-table-column label="操作" width="160" fixed="right">
            <template #default="{ row }">
              <el-button size="small" text type="primary" @click="openDetail(row)">详情</el-button>
              <el-button v-if="row.status === 10" size="small" text type="danger" @click="cancel(row)">取消</el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-card>
    </PageState>

    <el-drawer v-model="drawer" title="订单详情" size="420px">
      <el-descriptions v-if="detail" :column="1" border>
        <el-descriptions-item label="订单号">{{ detail.orderNo }}</el-descriptions-item>
        <el-descriptions-item label="套餐">{{ detail.productTitle }}</el-descriptions-item>
        <el-descriptions-item label="数量">{{ detail.quantity }}</el-descriptions-item>
        <el-descriptions-item label="原价">¥{{ detail.originalAmount }}</el-descriptions-item>
        <el-descriptions-item label="优惠">-¥{{ detail.discountAmount }}</el-descriptions-item>
        <el-descriptions-item label="应付"><span class="price-small">¥{{ detail.payAmount }}</span></el-descriptions-item>
        <el-descriptions-item label="状态">
          <el-tag size="small" :type="statusMap[detail.status]?.type">{{ statusMap[detail.status]?.text }}</el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="下单时间">{{ fmt(detail.createdAt) }}</el-descriptions-item>
        <el-descriptions-item label="支付截止">{{ fmt(detail.payDeadline) }}</el-descriptions-item>
      </el-descriptions>
      <div style="margin-top:20px" v-if="detail && detail.status === 10">
        <el-button type="danger" plain style="width:100%" @click="cancel(detail)">取消订单</el-button>
      </div>
      <el-alert style="margin-top:16px" type="info" :closable="false"
                title="下单功能尚未实现，当前订单为空属正常。支付与超时关单同样待实现。" />
    </el-drawer>
  </div>
</template>