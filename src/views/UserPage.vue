<template>
  <IonPage>
    <IonHeader class="ion-no-border">
      <IonToolbar class="toolbar desktop-page-content">
        <IonButtons slot="start">
          <IonBackButton default-href="/setting" />
        </IonButtons>
        <IonTitle class="toolbar-title">用户</IonTitle>
      </IonToolbar>
    </IonHeader>
    <IonContent>
      <!-- 已登录 -->
      <div
        v-if="isLoggedIn && userInfo"
        class="user-container user-container--logged-in desktop-page-content"
      >
        <!-- 头像信息卡 -->
        <div class="profile-card">
          <LoadableImage :src="userInfo.avatarUrl" class="avatar" alt="头像" />
          <div class="username">{{ userInfo.username }}</div>
          <div class="level">Lv.{{ userInfo.level }} {{ userInfo.levelName }}</div>
          <div v-if="userInfo.message" class="signature">{{ userInfo.message }}</div>
          <DailyCheckInEntry class="profile-check-in" />
        </div>

        <!-- 经验卡 -->
        <div class="stats-row stats-row--experience">
          <div class="stat-item stat-wide">
            <div class="stat-value">
              {{ fmtNum(userInfo.currentExp) }} / {{ fmtNum(userInfo.nextLevelExp) }}
            </div>
            <div class="stat-label">经验值</div>
            <div class="exp-bar">
              <div class="exp-fill" :style="{ width: Math.min(userInfo.expPercent, 100) + '%' }" />
            </div>
            <div class="exp-text">{{ Math.round(userInfo.expPercent) }}%</div>
          </div>
        </div>

        <!-- 数值卡 -->
        <div class="stats-row stats-row--summary">
          <div class="stat-item">
            <div class="stat-value">
              {{ userInfo.albumFavorites
              }}<span class="stat-capacity"> / {{ userInfo.maxAlbumFavorites }}</span>
            </div>
            <div class="stat-label">收藏</div>
          </div>
          <div class="stat-divider" />
          <div class="stat-item">
            <div class="stat-value">{{ userInfo.coin }}</div>
            <div class="stat-label">金币</div>
          </div>
        </div>

        <!-- 个人资料卡 -->
        <div v-if="profile" class="stats-row profile-detail">
          <div v-if="profile.nickname" class="profile-row">
            <span class="profile-label">昵称</span>
            <span class="profile-value">{{ profile.nickname }}</span>
          </div>
          <div v-if="profile.birthday" class="profile-row">
            <span class="profile-label">生日</span>
            <span class="profile-value">{{ profile.birthday }}</span>
          </div>
          <div v-if="locationText" class="profile-row">
            <span class="profile-label">所在地</span>
            <span class="profile-value">{{ locationText }}</span>
          </div>
          <div v-if="profile.occupation" class="profile-row">
            <span class="profile-label">职业</span>
            <span class="profile-value">{{ profile.occupation }}</span>
          </div>
          <div v-if="profile.aboutMe" class="profile-row">
            <span class="profile-label">关于我</span>
            <span class="profile-value">{{ profile.aboutMe }}</span>
          </div>
          <div v-if="profile.website" class="profile-row">
            <span class="profile-label">网站</span>
            <span class="profile-value">{{ profile.website }}</span>
          </div>
          <div v-if="!hasProfileContent" class="profile-row muted">暂无个人资料</div>
        </div>

        <IonButton
          expand="block"
          fill="outline"
          color="danger"
          class="logout-btn"
          @click="confirmLogout"
        >
          登出
        </IonButton>
      </div>

      <!-- 未登录 -->
      <div v-else class="user-container user-container--logged-out desktop-page-content">
        <div class="profile-card">
          <IonIcon :icon="personCircleOutline" class="avatar-placeholder" />
          <div class="username">未登录</div>
          <div class="level hint">登录后同步在线收藏夹等数据</div>
        </div>
        <IonButton expand="block" class="login-btn" router-link="/login"> 去登录</IonButton>
      </div>
    </IonContent>
  </IonPage>
</template>

<script setup lang="ts">
import LoadableImage from '@/components/common/LoadableImage.vue'
import DailyCheckInEntry from '@/components/account/DailyCheckInEntry.vue'
defineOptions({ name: 'UserPage' })

import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import {
  IonBackButton,
  IonButton,
  IonButtons,
  IonContent,
  IonHeader,
  IonIcon,
  IonPage,
  IonTitle,
  IonToolbar,
} from '@ionic/vue'
import { personCircleOutline } from 'ionicons/icons'
import { useAuth } from '@/composables/useAuth'
import { createAppAlert } from '@/services/AppAlertService'
import { JmcomicService } from '@/services/JmcomicService'
import type { UserProfile } from '@/services/JmcomicTypes'

const router = useRouter()
const { userInfo, isLoggedIn, logout } = useAuth()
const profile = ref<UserProfile | null>(null)

const locationText = computed(() => {
  if (!profile.value) return ''
  const { city, country } = profile.value
  if (city && country) return `${country} ${city}`
  return city || country || ''
})

const hasProfileContent = computed(() => {
  if (!profile.value) return false
  const { nickname, birthday, city, country, occupation, aboutMe, website } = profile.value
  return !!(nickname || birthday || city || country || occupation || aboutMe || website)
})

function fmtNum(n: number): string {
  if (n >= 10000) return (n / 10000).toFixed(1) + 'w'
  return String(n)
}

onMounted(async () => {
  if (userInfo.value?.uid) {
    try {
      profile.value = await JmcomicService.getUserProfile(userInfo.value.uid)
    } catch {
      // 加载失败忽略
    }
  }
})

async function confirmLogout() {
  const alert = await createAppAlert({
    header: '确认登出',
    message: '登出后将切换到离线收藏夹模式。',
    buttons: [
      { text: '取消', role: 'cancel' },
      {
        text: '登出',
        role: 'destructive',
        cssClass: 'danger-alert',
        handler: async () => {
          await logout()
          router.replace('/home')
        },
      },
    ],
  })
  await alert.present()
}
</script>

<style scoped>
.toolbar {
  --desktop-page-max-width: 920px;
  width: 100%;
  max-width: 920px;
  margin-inline: auto;
  box-sizing: border-box;
}

.user-container {
  --desktop-page-max-width: 960px;
  padding: 24px 20px 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  box-sizing: border-box;
  min-width: 0;
}

.toolbar-title {
  font-size: 16px;
  font-weight: 600;
  color: var(--jq-text-heading);
}

.profile-card {
  width: 100%;
  max-width: 400px;
  background: var(--jq-surface-card);
  border-radius: 16px;
  padding: 28px 20px 20px;
  box-shadow: 0 2px 14px var(--jq-shadow-profile-card);
  display: flex;
  flex-direction: column;
  align-items: center;
  box-sizing: border-box;
  min-width: 0;
}

.profile-check-in {
  width: 100%;
  margin-top: 16px;
}

.avatar {
  width: 72px;
  height: 72px;
  border-radius: 50%;
  object-fit: cover;
  border: 3px solid var(--jq-border-avatar);
}

.avatar-placeholder {
  font-size: 72px;
  color: var(--jq-text-placeholder);
}

.username {
  margin-top: 10px;
  font-size: 18px;
  font-weight: 600;
  color: var(--jq-text-heading);
  max-width: 100%;
  overflow-wrap: anywhere;
  text-align: center;
}

.level {
  margin-top: 4px;
  font-size: 13px;
  color: var(--jq-text-muted);
  max-width: 100%;
  overflow-wrap: anywhere;
  text-align: center;
}

.hint {
  margin-top: 8px;
  text-align: center;
}

.signature {
  margin-top: 8px;
  font-size: 13px;
  color: var(--jq-text-profile-signature);
  font-style: italic;
  text-align: center;
  max-width: min(260px, 100%);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.exp-bar {
  margin-top: 6px;
  width: 100%;
  height: 6px;
  background: var(--jq-progress-track);
  border-radius: 3px;
  overflow: hidden;
}

.exp-fill {
  height: 100%;
  background: linear-gradient(135deg, var(--jq-progress-fill-start), var(--jq-progress-fill-end));
  border-radius: 3px;
  transition: width 0.3s ease;
}

.exp-text {
  margin-top: 2px;
  font-size: 11px;
  color: var(--jq-text-muted);
}

.stats-row {
  margin-top: 14px;
  width: 100%;
  max-width: 400px;
  background: var(--jq-surface-card);
  border-radius: 14px;
  padding: 14px 18px;
  box-shadow: 0 2px 14px var(--jq-shadow-card);
  display: flex;
  align-items: center;
  justify-content: center;
  box-sizing: border-box;
  min-width: 0;
}

.stat-item {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
}

.stat-wide {
  flex: none;
  width: 100%;
}

.stat-value {
  font-size: 22px;
  font-weight: 700;
  color: var(--jq-action-primary);
  max-width: 100%;
  min-width: 0;
  overflow-wrap: anywhere;
  text-align: center;
}

.stat-capacity {
  font-size: 13px;
  font-weight: 400;
  color: var(--jq-text-placeholder);
}

.stat-label {
  font-size: 12px;
  color: var(--jq-text-muted);
}

.stat-divider {
  width: 1px;
  height: 32px;
  background: var(--jq-border-profile-stat-divider);
}

/* 个人资料卡 */
.profile-detail {
  flex-direction: column;
  gap: 0;
  padding: 14px 18px;
}

.profile-row {
  width: 100%;
  min-width: 0;
  display: flex;
  align-items: flex-start;
  padding: 8px 0;
  border-bottom: 1px solid var(--jq-border-divider-subtle);
}

.profile-row:last-child {
  border-bottom: none;
}

.profile-label {
  flex-shrink: 0;
  width: 56px;
  font-size: 13px;
  color: var(--jq-text-muted);
}

.profile-value {
  flex: 1;
  min-width: 0;
  font-size: 13px;
  color: var(--jq-text-label-strong);
  word-break: break-all;
  overflow-wrap: anywhere;
}

.muted {
  color: var(--jq-text-placeholder);
  justify-content: center;
  border-bottom: none;
}

.logout-btn {
  margin-top: 20px;
  max-width: 400px;
  width: 100%;
  --border-color: var(--jq-action-logout);
  --color: var(--jq-action-logout);
}

.login-btn {
  margin-top: 20px;
  max-width: 400px;
  width: 100%;
  --background: linear-gradient(145deg, var(--jq-action-accent), var(--jq-action-gradient-end));
}

@media (min-width: 768px) {
  .user-container--logged-in {
    --desktop-page-max-width: 900px;
    width: min(100%, 900px);
    margin-inline: auto;
    display: grid;
    grid-template-columns: 280px minmax(0, 1fr);
    column-gap: 24px;
    row-gap: 14px;
    align-items: start;
  }

  .user-container--logged-in > .profile-card {
    grid-column: 1;
    grid-row: 1;
    width: 100%;
    max-width: none;
  }

  .user-container--logged-in > .stats-row--experience {
    grid-column: 2;
    grid-row: 1;
    width: 100%;
    max-width: none;
    margin-top: 0;
  }

  .user-container--logged-in > .stats-row--summary {
    grid-column: 2;
    grid-row: 2;
    width: 100%;
    max-width: none;
    margin-top: 0;
  }

  .user-container--logged-in > .profile-detail {
    grid-column: 2;
    grid-row: 3;
    width: 100%;
    max-width: none;
    margin-top: 0;
  }

  .user-container--logged-in > .logout-btn {
    grid-column: 1;
    grid-row: 2;
    width: 100%;
    max-width: none;
    min-width: 0;
    margin-top: 0;
  }
}
</style>
