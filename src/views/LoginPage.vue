<template>
  <IonPage>
    <IonHeader class="ion-no-border">
      <IonToolbar class="toolbar desktop-page-content">
        <IonButtons slot="start">
          <IonBackButton default-href="/user" />
        </IonButtons>
        <IonTitle class="toolbar-title">登录</IonTitle>
      </IonToolbar>
    </IonHeader>
    <IonContent>
      <div class="login-container desktop-page-content">
        <div class="login-card">
          <IonInput
            v-model="username"
            label="用户名"
            label-placement="stacked"
            placeholder="请输入用户名"
            :disabled="loading"
            clear-input
            @keyup.enter="focusPassword"
          />
          <IonInput
            ref="passwordRef"
            v-model="password"
            type="password"
            label="密码"
            label-placement="stacked"
            placeholder="请输入密码"
            :disabled="loading"
            @keyup.enter="doLogin"
          />
          <IonCheckbox v-model="rememberMe" label-placement="end">下次自动登录</IonCheckbox>
          <div v-if="errorMsg" class="error-msg">{{ errorMsg }}</div>
          <IonButton
            expand="block"
            :disabled="!canSubmit || loading"
            class="login-btn"
            @click="doLogin"
          >
            <IonSpinner v-if="loading" slot="start" name="crescent" />
            {{ loading ? '登录中...' : '登录' }}
          </IonButton>
        </div>
      </div>
    </IonContent>
  </IonPage>
</template>

<script setup lang="ts">
defineOptions({ name: 'LoginPage' })

import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  IonBackButton,
  IonButton,
  IonCheckbox,
  IonButtons,
  IonContent,
  IonHeader,
  IonInput,
  IonPage,
  IonSpinner,
  IonTitle,
  IonToolbar,
} from '@ionic/vue'
import { useAuth } from '@/composables/useAuth'
import { sanitizeError } from '@/services/JmcomicService'

const router = useRouter()
const { login, savedProfile } = useAuth()

const username = ref(savedProfile.value?.username ?? '')
const password = ref('')
// 默认勾选以延续旧版登录成功后的自动登录行为。
const rememberMe = ref(true)
const loading = ref(false)
const errorMsg = ref('')
const passwordRef = ref<InstanceType<typeof IonInput> | null>(null)

const canSubmit = computed(
  () => username.value.trim().length > 0 && password.value.length > 0 && !loading.value,
)

function focusPassword() {
  passwordRef.value?.$el.querySelector('input')?.focus()
}

async function doLogin() {
  if (!canSubmit.value) return
  loading.value = true
  errorMsg.value = ''
  try {
    await login(username.value.trim(), password.value, rememberMe.value)
    router.replace('/user')
  } catch (e: any) {
    errorMsg.value = sanitizeError(e, '登录失败，请检查用户名和密码')
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.toolbar {
  --desktop-page-max-width: 1000px;
  width: 100%;
  max-width: 1000px;
  margin-inline: auto;
  box-sizing: border-box;
}

.toolbar-title {
  font-size: 16px;
  font-weight: 600;
  color: var(--jq-text-heading);
}

.login-container {
  --desktop-page-max-width: 960px;
  display: flex;
  justify-content: center;
  padding: 32px 20px 0;
}

@media (min-width: 680px) {
  .login-container {
    align-items: center;
    box-sizing: border-box;
    min-height: 100%;
    padding: 32px 20px;
  }
}

.login-card {
  width: 100%;
  max-width: 400px;
  background: var(--jq-surface-card);
  border-radius: 16px;
  padding: 24px 20px 20px;
  box-shadow: 0 2px 14px var(--jq-shadow-profile-card);
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.login-card :deep(ion-input) {
  --background: var(--jq-surface-control);
  --border-color: var(--jq-border-control);
  --border-radius: 8px;
  --padding-start: 12px;
  --highlight-color-focused: var(--jq-focus-ring-control);
}

.error-msg {
  color: var(--jq-status-error-text);
  font-size: 13px;
  padding: 0 4px;
}

.login-card ion-checkbox {
  align-self: flex-start;
  font-size: 13px;
  color: var(--jq-text-hero-subtitle);
}

.login-btn {
  margin-top: 4px;
  --background: linear-gradient(145deg, var(--jq-action-accent), var(--jq-action-gradient-end));
}
</style>
