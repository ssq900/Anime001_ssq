package com.dsh.mobile

import org.json.JSONArray
import org.json.JSONObject

data class ModelChoice(
    val value: String,
    val label: String,
    val description: String?,
    val selected: Boolean
)

data class ModelSetting(
    val id: String,
    val label: String,
    val description: String?,
    val choices: List<ModelChoice>
)

/**
 * Vendor-neutral model control plane backed by DSH's advertised ACP config options.
 *
 * Provider/model catalogs are intentionally discovered from DSH at runtime. This avoids
 * hardcoding provider names, API endpoints, model IDs, or unsupported reasoning levels.
 */
class AcpModelAdapter(private val client: AcpStdioClient) {
    fun readSettings(configOptions: JSONArray): List<ModelSetting> {
        val result = ArrayList<ModelSetting>()
        for (index in 0 until configOptions.length()) {
            val item = configOptions.optJSONObject(index) ?: continue
            val id = item.optString("id").trim()
            if (id.isEmpty()) continue
            val choicesJson = item.optJSONArray("options") ?: JSONArray()
            val choices = ArrayList<ModelChoice>()
            for (choiceIndex in 0 until choicesJson.length()) {
                val option = choicesJson.optJSONObject(choiceIndex) ?: continue
                val value = option.optString("value")
                if (value.isBlank()) continue
                choices += ModelChoice(
                    value = value,
                    label = option.optString("name").ifBlank { value },
                    description = option.optString("description").takeIf { it.isNotBlank() },
                    selected = option.optBoolean("selected", false)
                )
            }
            result += ModelSetting(
                id = id,
                label = item.optString("name").ifBlank { id },
                description = item.optString("description").takeIf { it.isNotBlank() },
                choices = choices
            )
        }
        return result
    }

    fun select(sessionId: String, setting: ModelSetting, value: String): List<ModelSetting> {
        require(setting.choices.any { it.value == value }) {
            "The selected model option was not advertised by DSH"
        }
        val response = client.setConfigOption(sessionId, setting.id, value)
        return readSettings(response.optJSONArray("configOptions") ?: JSONArray())
    }

    fun selectedModel(settings: List<ModelSetting>): String? =
        settings.firstOrNull { it.id == "model" }
            ?.choices?.firstOrNull { it.selected }?.value

    fun selectedReasoningEffort(settings: List<ModelSetting>): String? =
        settings.firstOrNull { it.id == "reasoning_effort" }
            ?.choices?.firstOrNull { it.selected }?.value

    companion object {
        fun fromSession(session: AcpStdioClient.Session, client: AcpStdioClient): AcpModelAdapter =
            AcpModelAdapter(client)
    }
}
