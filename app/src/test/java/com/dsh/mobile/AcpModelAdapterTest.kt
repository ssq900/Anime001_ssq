package com.dsh.mobile

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AcpModelAdapterTest {
    @Test
    fun parsesGroupedProviderModelChoicesAndCurrentSelection() {
        val choices = JSONArray()
            .put(JSONObject().put("value", "[\"deepseek\",\"deepseek-v3\"]").put("name", "DeepSeek V3"))
            .put(JSONObject().put("value", "[\"openai\",\"gpt-x\"]").put("name", "GPT X"))
        val modelGroup = JSONObject()
            .put("group", "deepseek")
            .put("name", "DeepSeek")
            .put("options", choices)
        val config = JSONArray().put(
            JSONObject()
                .put("id", "model")
                .put("name", "Model")
                .put("currentValue", "[\"deepseek\",\"deepseek-v3\"]")
                .put("options", JSONArray().put(modelGroup))
        )

        val settings = AcpModelAdapter.parseSettings(config)
        assertEquals("deepseek/deepseek-v3", AcpModelAdapterForTest.selectedModel(settings))
        assertEquals(2, settings.single().choices.size)
        assertTrue(settings.single().choices.first().selected)
        assertEquals("DeepSeek", settings.single().choices.first().groupLabel)
    }

    @Test
    fun parsesProviderDefaultReasoningChoice() {
        val config = JSONArray().put(
            JSONObject()
                .put("id", "reasoning_effort")
                .put("name", "Reasoning effort")
                .put("currentValue", "")
                .put("options", JSONArray().put(
                    JSONObject().put("value", "").put("name", "Provider default")
                ))
        )
        val setting = AcpModelAdapter.parseSettings(config).single()
        assertEquals("Provider default", setting.choices.single().label)
        assertTrue(setting.choices.single().selected)
    }

    private object AcpModelAdapterForTest {
        fun selectedModel(settings: List<ModelSetting>): String? {
            val value = settings.single().currentValue ?: return null
            val route = JSONArray(value)
            return route.getString(0) + "/" + route.getString(1)
        }
    }
}
