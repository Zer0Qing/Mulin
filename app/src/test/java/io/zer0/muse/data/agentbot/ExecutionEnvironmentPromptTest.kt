package io.zer0.muse.data.agentbot

import io.zer0.muse.computenode.CloudComputerSummary
import io.zer0.muse.computenode.ExecutionEnvironmentSummary
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 执行环境信息实际进入模型提示词，并保持不含凭据或私有路径。 */
class ExecutionEnvironmentPromptTest {

    @Test
    fun promptCarriesExecutionLocationRulesAndRuntimeVersions() = runBlocking {
        var cpu = 12.0
        val builder = AgentCapabilityPromptBuilder(
            cloudComputersProvider = {
                listOf(
                    CloudComputerSummary(
                        name = "Studio",
                        os = "Ubuntu 24.04",
                        cpuPercent = cpu,
                        memUsedMb = 512.0,
                        memTotalMb = 4096L,
                        packs = listOf("core"),
                        nodeVersion = "v22.0.0",
                        pythonVersion = "3.12.0",
                    ),
                )
            },
        )
        val first = builder.buildSplit("助手", "", emptyList())
        cpu = 71.0
        val second = builder.buildSplit("助手", "", emptyList())

        assertTrue(first.first.contains("## 执行位置"))
        assertTrue(first.first.contains("不会自动换机"))
        assertEquals("静态部分不随遥测变化", first.first, second.first)
        assertTrue(first.second.contains("Studio"))
        assertTrue(first.second.contains("Node v22.0.0"))
        assertTrue(first.second.contains("Python 3.12.0"))
        assertFalse(first.second.contains("encrypted-test-token"))
    }

    @Test
    fun environmentSummaryNeverCarriesCredentialsOrHosts() {
        val summary = ExecutionEnvironmentSummary(
            place = "node:first",
            deviceName = "Studio",
            nodeVersion = "v22.0.0",
            pythonVersion = "3.12.0",
            packs = listOf("core"),
            materialLocation = "电脑工作区 ~/muse-workspace",
        )
        val text = summary.describe()
        assertTrue(text.contains("Studio"))
        assertTrue(text.contains("Node v22.0.0"))
        assertTrue(text.contains("Python 3.12.0"))
        assertTrue(text.contains("~/muse-workspace"))
        assertFalse(text.contains("encrypted"))
    }
}
