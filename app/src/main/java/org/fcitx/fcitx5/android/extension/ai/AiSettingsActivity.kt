/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 */
package org.fcitx.fcitx5.android.extension.ai

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AiSettingsActivity : Activity() {
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var configStore: AiConfigStore
    private lateinit var enabledSwitch: Switch
    private lateinit var modeSpinner: Spinner
    private lateinit var preferLocalSkillsSwitch: Switch
    private lateinit var streamingSwitch: Switch
    private lateinit var stopProjectionSwitch: Switch
    private lateinit var providerEdit: EditText
    private lateinit var baseUrlEdit: EditText
    private lateinit var modelEdit: EditText
    private lateinit var apiKeyEdit: EditText
    private lateinit var promptEdit: EditText
    private lateinit var descriptionEdit: EditText
    private lateinit var skillCountText: TextView
    private lateinit var skillImportEdit: EditText
    private lateinit var skillTestEdit: EditText
    private lateinit var skillTestResultText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "AI 数据辅助"
        configStore = AiConfigStore(this)
        setContentView(createContentView())
        loadConfig()
        refreshSkillCount()
    }

    override fun onDestroy() {
        activityScope.cancel()
        super.onDestroy()
    }

    private fun createContentView(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(28))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        root.addView(TextView(this).apply {
            text = "AI 数据辅助"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(8))
        })
        root.addView(TextView(this).apply {
            text = AiConfigStore.DefaultFeatureDescription
            textSize = 13.5f
            setLineSpacing(0f, 1.2f)
            setPadding(0, 0, 0, dp(14))
        })

        enabledSwitch = root.addSwitch("启用键盘侧 AI 模式")

        root.addView(TextView(this).apply {
            text = "默认触发模式（长按空格行为）"
            textSize = 13f
            setPadding(0, dp(10), 0, dp(4))
        })
        modeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@AiSettingsActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("截图 OCR 模式（长按空格离线识屏）", "手动问答模式（长按句号输入 / 长按空格发当前框）")
            )
        }
        root.addView(modeSpinner)

        preferLocalSkillsSwitch = root.addSwitch("优先检索本地企业 Skill 知识库")
        streamingSwitch = root.addSwitch("启用 SSE 流式实时输出到候选栏")
        stopProjectionSwitch = root.addSwitch("双指下滑快速重置时释放录屏授权")

        providerEdit = root.addField("供应商", singleLine = true)
        baseUrlEdit = root.addField("请求地址（支持 OpenAI / Anthropic 兼容）", singleLine = true)
        modelEdit = root.addField("模型名称", singleLine = true)
        apiKeyEdit = root.addField("API Key", singleLine = true).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        promptEdit = root.addField("前置提示词", minLines = 4)
        descriptionEdit = root.addField("功能说明备注", minLines = 3)

        root.addView(Button(this).apply {
            text = "保存 AI 配置"
            setOnClickListener { saveConfig() }
        })
        root.addView(Button(this).apply {
            text = "测试 API 连通性"
            setOnClickListener { testApi() }
        })
        root.addView(Button(this).apply {
            text = "查看 AI 运行日志"
            setOnClickListener {
                startActivity(Intent(this@AiSettingsActivity, AiDebugLogActivity::class.java))
            }
        })

        // Local Skill Knowledge Base section
        root.addView(TextView(this).apply {
            text = "本地 Skill 知识库"
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(22), 0, dp(6))
        })
        skillCountText = TextView(this).apply {
            text = "当前已收录：加载中..."
            textSize = 13.5f
            setPadding(0, 0, 0, dp(8))
        }
        root.addView(skillCountText)

        skillImportEdit = root.addField(
            "粘贴导入数据（JSON 数组 / {\"skills\":[...]} / 每行 关键词=>答案）",
            minLines = 4
        ).apply {
            hint = "例如：\n重置密码=>请联系 IT 服务台分机 8801\n报销流程=>登录内网 OA -> 财务 -> 费用报销"
        }

        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(Button(this@AiSettingsActivity).apply {
                text = "追加导入"
                setOnClickListener { importSkills(replaceExisting = false) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(this@AiSettingsActivity).apply {
                text = "覆盖导入"
                setOnClickListener { importSkills(replaceExisting = true) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(this@AiSettingsActivity).apply {
                text = "清空"
                setOnClickListener { clearSkills() }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f))
        })

        skillTestEdit = root.addField("本地知识库检索测试", singleLine = true).apply {
            hint = "输入模拟 OCR 文本或关键词测试本地命中"
        }
        root.addView(Button(this).apply {
            text = "测试本地检索"
            setOnClickListener { testLocalSkillMatch() }
        })
        skillTestResultText = TextView(this).apply {
            text = ""
            textSize = 13f
            setPadding(0, dp(6), 0, dp(12))
        }
        root.addView(skillTestResultText)

        return ScrollView(this).apply {
            addView(root)
        }
    }

    private fun LinearLayout.addSwitch(label: String): Switch {
        return Switch(context).apply {
            text = label
            textSize = 15f
            setPadding(0, dp(6), 0, dp(6))
        }.also(::addView)
    }

    private fun LinearLayout.addField(
        label: String,
        singleLine: Boolean = false,
        minLines: Int = 1
    ): EditText {
        addView(TextView(context).apply {
            text = label
            textSize = 13f
            gravity = Gravity.START
            setPadding(0, dp(12), 0, dp(4))
        })
        return EditText(context).apply {
            this.setSingleLine(singleLine)
            this.minLines = minLines
            this.inputType = if (singleLine) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            }
            setTextIsSelectable(true)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }.also(::addView)
    }

    private fun loadConfig() {
        enabledSwitch.isChecked = configStore.enabled
        modeSpinner.setSelection(
            when (configStore.triggerMode) {
                AiTriggerMode.Screenshot -> 0
                AiTriggerMode.ManualInput -> 1
            }
        )
        preferLocalSkillsSwitch.isChecked = configStore.preferLocalSkills
        streamingSwitch.isChecked = configStore.useStreaming
        stopProjectionSwitch.isChecked = configStore.stopProjectionOnReset
        providerEdit.setText(configStore.provider)
        baseUrlEdit.setText(configStore.baseUrl)
        modelEdit.setText(configStore.model)
        apiKeyEdit.setText(configStore.apiKey)
        promptEdit.setText(configStore.systemPrompt)
        descriptionEdit.setText(configStore.featureDescription)
    }

    private fun selectedMode(): AiTriggerMode {
        return if (modeSpinner.selectedItemPosition == 1) {
            AiTriggerMode.ManualInput
        } else {
            AiTriggerMode.Screenshot
        }
    }

    private fun saveConfig() {
        val mode = selectedMode()
        configStore.save(
            enabled = enabledSwitch.isChecked,
            provider = providerEdit.text.toString(),
            baseUrl = baseUrlEdit.text.toString(),
            model = modelEdit.text.toString(),
            apiKey = apiKeyEdit.text.toString(),
            systemPrompt = promptEdit.text.toString(),
            featureDescription = descriptionEdit.text.toString(),
            triggerMode = mode,
            preferLocalSkills = preferLocalSkillsSwitch.isChecked,
            useStreaming = streamingSwitch.isChecked,
            stopProjectionOnReset = stopProjectionSwitch.isChecked
        )
        AiDebugLog.append(
            this,
            "CONFIG saved enabled=${enabledSwitch.isChecked} mode=${mode.storageValue} " +
                "preferLocal=${preferLocalSkillsSwitch.isChecked} stream=${streamingSwitch.isChecked} " +
                "provider=${providerEdit.text} model=${modelEdit.text} " +
                "baseUrl=${baseUrlEdit.text.toString().substringBefore('?')}"
        )
        Toast.makeText(this, "AI 配置已保存", Toast.LENGTH_SHORT).show()
    }

    private fun testApi() {
        saveConfig()
        if (configStore.apiKey.isBlank()) {
            Toast.makeText(this, "请先填写 API Key", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "正在测试 API...", Toast.LENGTH_SHORT).show()
        activityScope.launch {
            val result = AsyncLlmClient(
                apiKey = configStore.apiKey,
                baseUrl = configStore.baseUrl,
                model = configStore.model,
                maxRetries = 0,
                logger = { AiDebugLog.append(this@AiSettingsActivity, "API_TEST $it") }
            ).requestAnswer(
                systemPrompt = "Reply with OK only.",
                userText = "Connectivity test."
            )
            when (result) {
                is LlmResult.Success -> {
                    Toast.makeText(
                        this@AiSettingsActivity,
                        "API 测试通过：${result.text.take(40)}",
                        Toast.LENGTH_LONG
                    ).show()
                }
                is LlmResult.Failure -> {
                    Toast.makeText(
                        this@AiSettingsActivity,
                        "API 测试失败：${result.userSummary()}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun refreshSkillCount() {
        activityScope.launch {
            val count = withContext(Dispatchers.IO) {
                runCatching { LocalSkillDatabase.getInstance(this@AiSettingsActivity).skillDao().count() }
                    .getOrDefault(0)
            }
            skillCountText.text = "当前已收录：$count 条本地 Skill"
        }
    }

    private fun importSkills(replaceExisting: Boolean) {
        val raw = skillImportEdit.text.toString().trim()
        if (raw.isBlank()) {
            Toast.makeText(this, "请先粘贴 Skill 数据", Toast.LENGTH_SHORT).show()
            return
        }
        activityScope.launch {
            val imported = runCatching {
                SkillImportManager(this@AiSettingsActivity).importAuto(raw, replaceExisting)
            }.getOrElse {
                AiDebugLog.append(this@AiSettingsActivity, "SKILL import failed: ${it.message}")
                Toast.makeText(this@AiSettingsActivity, "导入失败：${it.message}", Toast.LENGTH_LONG).show()
                return@launch
            }
            AiDebugLog.append(
                this@AiSettingsActivity,
                "SKILL imported count=$imported replace=$replaceExisting"
            )
            Toast.makeText(this@AiSettingsActivity, "已导入 $imported 条 Skill", Toast.LENGTH_SHORT).show()
            refreshSkillCount()
        }
    }

    private fun clearSkills() {
        activityScope.launch {
            withContext(Dispatchers.IO) {
                val dao = LocalSkillDatabase.getInstance(this@AiSettingsActivity).skillDao()
                dao.clear()
                dao.rebuildFts()
            }
            AiDebugLog.append(this@AiSettingsActivity, "SKILL database cleared")
            skillTestResultText.text = ""
            Toast.makeText(this@AiSettingsActivity, "本地 Skill 知识库已清空", Toast.LENGTH_SHORT).show()
            refreshSkillCount()
        }
    }

    private fun testLocalSkillMatch() {
        val query = skillTestEdit.text.toString().trim()
        if (query.isBlank()) {
            Toast.makeText(this, "请先输入测试词", Toast.LENGTH_SHORT).show()
            return
        }
        activityScope.launch {
            val hit = withContext(Dispatchers.IO) {
                val dao = LocalSkillDatabase.getInstance(this@AiSettingsActivity).skillDao()
                LocalSkillDatabase.findBestAnswer(dao, query)
            }
            skillTestResultText.text = if (hit != null) {
                "命中本地 Skill [${hit.keyword}]：\n${hit.answer}"
            } else {
                "未命中本地 Skill（实际使用时将自动回落到云端 LLM）"
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
