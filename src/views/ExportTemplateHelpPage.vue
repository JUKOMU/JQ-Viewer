<template>
  <IonPage>
    <IonHeader class="ion-no-border">
      <IonToolbar class="pdf-template-help-toolbar desktop-page-content">
        <IonButtons slot="start">
          <IonBackButton default-href="/setting" />
        </IonButtons>
        <IonTitle class="toolbar-title">食用方法</IonTitle>
      </IonToolbar>
    </IonHeader>
    <IonContent>
      <div class="help-container desktop-page-content">
        <!-- 基本变量 -->
        <div class="section-label">基本变量</div>
        <div class="card">
          <table class="var-table">
            <thead>
              <tr>
                <th>变量</th>
                <th>说明</th>
                <th>示例值</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="v in variables" :key="v.name">
                <td class="var-col">
                  <span class="var-tag">{{ v.name }}</span>
                </td>
                <td class="desc-col">{{ v.desc }}</td>
                <td class="sample-col monospace">{{ v.sample }}</td>
              </tr>
            </tbody>
          </table>
        </div>

        <!-- 标签条件 -->
        <div class="section-label">标签条件</div>
        <div class="card">
          <p class="help-text">
            使用
            <span class="var-tag inline">{tag=标签名}</span> 语法，当本子包含指定标签时才渲染内容。
            支持 <b>|</b>（或）和 <b>&</b>（且）逻辑运算符，不能混合使用。
          </p>
          <div class="rule-list">
            <div class="rule-item">
              <span class="var-tag tag-cond inline">{tag=中文}</span>
              <span class="rule-desc"
                >包含"中文"标签则渲染为<span class="tag-result">中文</span>，否则为空</span
              >
            </div>
            <div class="rule-item">
              <span class="var-tag tag-cond inline">{tag=中文|單行本}</span>
              <span class="rule-desc"
                >任一匹配（"單行本"不存在，仅<span class="tag-result">中文</span>匹配）</span
              >
            </div>
            <div class="rule-item">
              <span class="var-tag tag-cond inline">{tag=非H&中文}</span>
              <span class="rule-desc"
                >全部匹配才渲染，如<span class="tag-result">非H、中文</span></span
              >
            </div>
          </div>
          <p class="help-note">注意：不支持 | 和 & 混合（如 {tag=A|B&C}），标签匹配区分大小写。</p>
        </div>

        <!-- 模板示例 -->
        <div class="section-label">模板示例</div>
        <div class="card">
          <div class="example-list">
            <div v-for="ex in templateExamples" :key="ex.template" class="example-item">
              <div class="example-usage">{{ ex.usage }}</div>
              <div class="example-template">
                <span class="tpl-text">{{ ex.template }}</span>
              </div>
              <div class="example-arrow">→</div>
              <div class="example-result">{{ ex.result }}</div>
            </div>
          </div>
        </div>
      </div>
    </IonContent>
  </IonPage>
</template>

<script setup lang="ts">
defineOptions({ name: 'ExportTemplateHelpPage' })

import {
  IonBackButton,
  IonButtons,
  IonContent,
  IonHeader,
  IonPage,
  IonTitle,
  IonToolbar,
} from '@ionic/vue'
import { EXPORT_SAMPLE_DATA, ExportService } from '@/services/ExportService'

const variables = ExportService.TEMPLATE_VAR_DEFS.map((v) => ({
  name: v.key,
  desc: v.desc,
  sample: v.sample,
}))

const render = (tpl: string) => ExportService.renderTemplate(tpl, EXPORT_SAMPLE_DATA)

const templateExamples = [
  { usage: '作者分类', template: '【{author}】{title}', result: render('【{author}】{title}') },
  {
    usage: '完整命名',
    template: '{author}《{title}》_{chapterName}',
    result: render('{author}《{title}》_{chapterName}'),
  },
  {
    usage: '条件前缀',
    template: '[{tag=中文}]【{author}】{title}',
    result: render('[{tag=中文}]【{author}】{title}'),
  },
  {
    usage: '条件属性',
    template: '{title} [{tag=非H|純愛}] {chapterName}',
    result: render('{title} [{tag=非H|純愛}] {chapterName}'),
  },
  {
    usage: '标签后缀',
    template: '{author}《{title}》({tags})',
    result: render('{author}《{title}》({tags})'),
  },
  {
    usage: '不匹配对比',
    template: '[{tag=單行本}] {title}',
    result: render('[{tag=單行本}] {title}'),
  },
]
</script>

<style scoped>
.toolbar-title {
  font-size: 16px;
  font-weight: 600;
  color: var(--jq-text-heading);
}

.pdf-template-help-toolbar {
  --desktop-page-max-width: 920px;
  width: 100%;
  max-width: 920px;
  margin-inline: auto;
  box-sizing: border-box;
}

.help-container {
  --desktop-page-max-width: 920px;
  width: 100%;
  max-width: 920px;
  margin-inline: auto;
  box-sizing: border-box;
  padding: 8px 16px 32px;
}

.section-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--jq-text-muted);
  text-transform: uppercase;
  letter-spacing: 0.5px;
  margin: 20px 0 8px 6px;
}

.card {
  background: var(--jq-surface-card);
  border-radius: 14px;
  box-shadow: 0 2px 12px var(--jq-shadow-card);
  padding: 16px;
}

/* 变量表格 */
.var-table {
  width: 100%;
  border-collapse: collapse;
}

.var-table th {
  text-align: left;
  font-size: 11px;
  font-weight: 600;
  color: var(--jq-text-muted);
  text-transform: uppercase;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--jq-border-divider);
}

.var-table td {
  padding: 10px 4px;
  font-size: 14px;
  color: var(--jq-text-label-strong);
  border-bottom: 1px solid var(--jq-border-divider);
}

.var-table tr:last-child td {
  border-bottom: none;
}

.var-col {
  width: 140px;
}

.desc-col {
  color: var(--jq-text-secondary);
  font-size: 13px;
}

.sample-col {
  color: var(--jq-text-muted);
  font-size: 12px;
  word-break: break-all;
}

.monospace {
  font-family: monospace;
}

/* 变量标签 */
.var-tag {
  display: inline-block;
  padding: 2px 8px;
  border-radius: 999px;
  background: var(--jq-surface-tag);
  color: var(--jq-text-tag);
  font-size: 11px;
  font-family: monospace;
}

.var-tag.inline {
  vertical-align: middle;
}

.var-tag.tag-cond {
  background: var(--jq-template-condition-bg);
  color: var(--jq-template-condition-text);
  font-style: italic;
}

/* 帮助文本 */
.help-text {
  font-size: 14px;
  color: var(--jq-text-label-strong);
  line-height: 1.7;
  margin: 0 0 12px;
}

.help-note {
  font-size: 12px;
  color: var(--jq-text-muted);
  margin: 12px 0 0;
  line-height: 1.6;
}

.rule-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.rule-item {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  font-size: 13px;
  color: var(--jq-text-label-strong);
  line-height: 1.6;
}

.rule-desc {
  padding-top: 1px;
}

.tag-result {
  background: var(--jq-template-result-bg);
  color: var(--jq-template-result-text);
  padding: 1px 6px;
  border-radius: 4px;
  font-family: monospace;
  font-size: 12px;
}

.empty-result {
  color: var(--jq-text-placeholder);
  font-style: italic;
}

/* 模板示例 */
.example-list {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.example-item {
  border-bottom: 1px solid var(--jq-border-divider);
  padding-bottom: 14px;
}

.example-item:last-child {
  border-bottom: none;
  padding-bottom: 0;
}

.example-usage {
  font-size: 12px;
  font-weight: 600;
  color: var(--jq-text-muted);
  margin-bottom: 6px;
}

.example-template {
  margin-bottom: 4px;
}

.tpl-text {
  font-family: monospace;
  font-size: 13px;
  color: var(--jq-template-condition-text);
  background: var(--jq-template-condition-bg);
  padding: 2px 8px;
  border-radius: 4px;
  word-break: break-all;
}

.example-arrow {
  font-size: 12px;
  color: var(--jq-text-placeholder);
  padding: 2px 0;
}

.example-result {
  font-family: monospace;
  font-size: 12px;
  color: var(--jq-template-result-text);
  background: var(--jq-template-result-bg);
  padding: 4px 10px;
  border-radius: 6px;
  word-break: break-all;
  line-height: 1.5;
}
</style>
