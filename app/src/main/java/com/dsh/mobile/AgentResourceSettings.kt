package com.dsh.mobile

import android.content.Context

data class AgentResourceLimits(
    val maxStepOutputChars: Int = DEFAULT_MAX_STEP_OUTPUT_CHARS,
    val maxTaskPayloadBytes: Int = DEFAULT_MAX_TASK_PAYLOAD_BYTES
) {
    init {
        require(maxStepOutputChars in MIN_STEP_OUTPUT_CHARS..MAX_STEP_OUTPUT_CHARS) { "单步骤输出上限必须在 4 Ki 至 1 Mi 字符之间" }
        require(maxTaskPayloadBytes in MIN_TASK_PAYLOAD_BYTES..MAX_TASK_PAYLOAD_BYTES) { "任务正文上限必须在 1 MiB 至 16 MiB 之间" }
    }
    companion object {
        const val MIN_STEP_OUTPUT_CHARS = 4 * 1024
        const val DEFAULT_MAX_STEP_OUTPUT_CHARS = 64 * 1024
        const val MAX_STEP_OUTPUT_CHARS = 1024 * 1024
        const val MIN_TASK_PAYLOAD_BYTES = 1024 * 1024
        const val DEFAULT_MAX_TASK_PAYLOAD_BYTES = 1024 * 1024
        const val MAX_TASK_PAYLOAD_BYTES = 16 * 1024 * 1024
    }
}
class AgentResourceSettings(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    @Synchronized fun snapshot() = AgentResourceLimits(
        preferences.getInt(KEY_STEP_OUTPUT, AgentResourceLimits.DEFAULT_MAX_STEP_OUTPUT_CHARS),
        preferences.getInt(KEY_TASK_PAYLOAD, AgentResourceLimits.DEFAULT_MAX_TASK_PAYLOAD_BYTES)
    )
    @Synchronized fun update(maxStepOutputChars: Int? = null, maxTaskPayloadBytes: Int? = null): AgentResourceLimits {
        val current = snapshot()
        val updated = AgentResourceLimits(maxStepOutputChars ?: current.maxStepOutputChars,
            maxTaskPayloadBytes ?: current.maxTaskPayloadBytes)
        check(preferences.edit().putInt(KEY_STEP_OUTPUT, updated.maxStepOutputChars)
            .putInt(KEY_TASK_PAYLOAD, updated.maxTaskPayloadBytes).commit()) { "Unable to persist Agent resource settings" }
        return updated
    }
    companion object {
        private const val PREFERENCES = "agent_resource_limits"
        private const val KEY_STEP_OUTPUT = "max_step_output_chars"
        private const val KEY_TASK_PAYLOAD = "max_task_payload_bytes"
    }
}
