package com.dsh.mobile

import org.json.JSONArray
import org.json.JSONObject

data class ModelChoice(
    val value: String,
    val label: String,
    val description: String?,
    val selected: Boolean,
    val groupId: String?,
    val groupLabel: String?
)

data class ModelSetting(
    val id: String,
    val label: String,
    val description: String?,
    val currentValue: String?,
    val choices: List<ModelChoice>
)

/**
 * Vendor-neutral model control plane backed by DSH's advertised ACP config options.
 * DSH groups model choices by provider; the currentValue field is the authoritative selection.
 */
class AcpModelAdapter(private val client: AcpStdioClient) {
    fun readSettings(configOptions: JSONArray): List<ModelSetting> = parseSettings(configOptions)

    fun select(sessionId: String, setting: ModelSetting, value: String): List<ModelSetting> {
        require(setting.choices.any { it.value == value }) {
            "The selected model option was not advertised by DSH"
        }
        val response = client.setConfigOption(sessionId, setting.id, value)
        return readSettings(response.optJSONArray("configOptions") ?: JSONArray())
    }

    fun selectedModel(settings: List<ModelSetting>): String? {
        val value = settings.firstOrNull { it.id == MODEL_CONFIG_ID }?.currentValue ?: return null
        return runCatching {
            val route = JSONArray(value)
            if (route.length() == 2) route.getString(0) + "/" + route.getString(1) else value
        }.getOrDefault(value)
    }

    fun selectedReasoningEffort(settings: List<ModelSetting>): String? {
        val value = settings.firstOrNull { it.id == REASONING_CONFIG_ID }?.currentValue ?: return null
        return if (value.isEmpty()) "Provider default" else value
    }

    companion object {
        private const val MODEL_CONFIG_ID = "model"
        private const val REASONING_CONFIG_ID = "reasoning_effort"

        fun parseSettings(configOptions: JSONArray): List<ModelSetting> {
            val result = ArrayList<ModelSetting>()
            for (index in 0 until configOptions.length()) {
                val item = configOptions.optJSONObject(index) ?: continue
                val id = item.optString("id").trim()
                if (id.isEmpty()) continue
                val currentValue = item.opt("currentValue") as? String
                val choices = ArrayList<ModelChoice>()
                val groups = item.optJSONArray("options") ?: JSONArray()
                for (groupIndex in 0 until groups.length()) {
                    val group = groups.optJSONObject(groupIndex) ?: continue
                    val groupId = group.optString("group").takeIf { it.isNotBlank() }
                    val groupLabel = group.optString("name").takeIf { it.isNotBlank() }
                    val nested = group.optJSONArray("options")
                    if (nested != null) {
                        for (choiceIndex in 0 until nested.length()) {
                            val option = nested.optJSONObject(choiceIndex) ?: continue
                            val value = option.optString("value")
                            if (value.isBlank() && id != REASONING_CONFIG_ID) continue
                            choices += ModelChoice(
                                value = value,
                                label = option.optString("name").ifBlank {
                                    if (value.isBlank()) "Provider default" else value
                                },
                                description = option.optString("description").takeIf { it.isNotBlank() },
                                selected = currentValue == value,
                                groupId = groupId,
                                groupLabel = groupLabel
                            )
                        }
                    } else {
                        // Accept a flat options array for compatible ACP implementations.
                        val value = group.optString("value")
                        if (value.isNotBlank() || id == REASONING_CONFIG_ID) {
                            choices += ModelChoice(
                                value = value,
                                label = group.optString("name").ifBlank {
                                    if (value.isBlank()) "Provider default" else value
                                },
                                description = group.optString("description").takeIf { it.isNotBlank() },
                                selected = currentValue == value,
                                groupId = null,
                                groupLabel = null
                            )
                        }
                    }
                }
                result += ModelSetting(
                    id = id,
                    label = item.optString("name").ifBlank { id },
                    description = item.optString("description").takeIf { it.isNotBlank() },
                    currentValue = currentValue,
                    choices = choices
                )
            }
            return result
        }
    }
}
