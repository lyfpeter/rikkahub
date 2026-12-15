package me.rerere.rikkahub.service

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 手写 model ↔ 后端 OpenAPI schema 一致性（2026-12-15，OpenAPI 契约阶段 3）。
 *
 * 后端 7 个核心读端点已声明 pydantic response_model，经
 * `scripts/export_tenant_response_contracts.py` 导出自包含最小 spec：
 * `shared/contracts/openapi/tenant-responses.openapi.json`（生成物，禁改）。
 * 本测试解析该 spec，验证**手写 model 的每个 @SerialName 字段都在 schema 里、
 * 且类型相容**——后端声明改了而 model 没跟 → 测试红（codegen 替换前的过渡门禁，
 * 替换后此测试转为验证生成物）。
 *
 * 类型映射（kotlinx → OpenAPI 3.1）：String↔string，Int/Long↔integer，
 * Double↔number，Boolean↔boolean。
 */
class SchemaConformanceTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun spec(): JsonObject {
        val path = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .map { it.resolve("shared/contracts/openapi/tenant-responses.openapi.json") }
            .firstOrNull { it.exists() }
            ?: error("spec 未找到：须在 client/mobile submodule 所在父仓内运行")
        return json.parseToJsonElement(path.readText()).jsonObject
    }

    private fun schemaOf(name: String): JsonObject =
        (spec()["components"]!!.jsonObject["schemas"]!!.jsonObject[name] as? JsonObject)
            ?: error("spec 里没有 schema: $name")

    /**
     * kotlinx 的 @SerialName 标在主构造器参数上——从构造器参数注解读（纯 JVM 反射，
     * 不用 kotlin-reflect：app 侧为瘦身显式 exclude 了它）。参数名拿不到（非 -javaagents
     * 编译时 argnames 不一定保留），所以**不依赖参数名**：有 @SerialName 用其 value，
     * 没有 @SerialName 的参数（camelCase 默认同名）用 kserializer 描述符兜底。
     */
    private fun ctorParams(typeName: String): List<Pair<String, String>> {
        val cls = Class.forName(typeName)
        val serializer = cls.getDeclaredField("Companion").let {
            it.isAccessible = true
            val companion = it.get(null)
            companion.javaClass.getMethod("serializer").invoke(companion)
        } as kotlinx.serialization.KSerializer<*>
        val descriptor = serializer.descriptor
        return (0 until descriptor.elementsCount).map { i ->
            val elementName = descriptor.getElementName(i)
            val type = when (descriptor.getElementDescriptor(i).kind) {
                kotlinx.serialization.descriptors.StructureKind.LIST -> "other" // 列表元素类型不比对
                kotlinx.serialization.descriptors.PrimitiveKind.STRING -> "string"
                kotlinx.serialization.descriptors.PrimitiveKind.INT,
                kotlinx.serialization.descriptors.PrimitiveKind.LONG,
                -> "integer"
                kotlinx.serialization.descriptors.PrimitiveKind.DOUBLE,
                kotlinx.serialization.descriptors.PrimitiveKind.FLOAT,
                -> "number"
                kotlinx.serialization.descriptors.PrimitiveKind.BOOLEAN -> "boolean"
                else -> "other"
            }
            elementName to type
        }
    }

    /** 类型比对豁免名单：手写 model 用容错类型（JsonPrimitive 接 int/bool 双形状）的字段。 */
    private val typeExemptions: Map<String, Set<String>> = mapOf(
        // enabled 后端契约 int（SQLite 0/1，contract_models 事故锚点）；手写端用
        // JsonPrimitive 容错解码双形状——只校验字段存在，不比对序列化类型
        "ScheduleTaskRow" to setOf("enabled"),
    )

    private fun assertConforms(typeName: String, schemaName: String) {
        val props = schemaOf(schemaName)["properties"]!!.jsonObject
        val declared = ctorParams(typeName)
        val simpleName = typeName.substringAfterLast('.')
        val exempt = typeExemptions[schemaName].orEmpty()
        for ((name, kotlinType) in declared) {
            val propSchema = (props[name] as? JsonObject)
                ?: error("$schemaName 缺字段 $name（手写 $simpleName 依赖——后端删/改名，或该字段是客户端专属【SerialName 对齐时须确认】）")
            if (name in exempt) continue
            val schemaType = propSchema["type"]?.let { t ->
                t.toString().trim('"')
            } ?: "any"
            assertTrue(
                "$schemaName.$name schema 类型 $schemaType 与手写 $kotlinType 不符",
                schemaType == "any" || schemaType == kotlinType || kotlinType == "other",
            )
        }
        // 反向：schema 声明的必填字段必须在手写 model 里（缺失 → 运行期解码崩）
        val required = (schemaOf(schemaName)["required"] as? JsonArray)
            ?.map { it.toString().trim('"') }.orEmpty()
        val declaredNames = declared.map { it.first }.toSet()
        for (r in required) {
            assertTrue(
                "schema 必填字段 $r 不在手写 $simpleName（缺失即运行期解码崩）",
                r in declaredNames,
            )
        }
    }

    @Test
    fun `session summary model conforms to schema`() =
        assertConforms("me.rerere.rikkahub.service.LyfclawSessionSummary", "SessionSummary")

    @Test
    fun `bot model conforms to schema`() =
        assertConforms("me.rerere.rikkahub.service.LyfclawBot", "DirectBotInfo")

    @Test
    fun `schedule task model conforms to schema`() =
        assertConforms("me.rerere.rikkahub.service.LyfclawChatService\$LyfclawScheduleTask", "ScheduleTaskRow")

    @Test
    fun `schedule run model conforms to schema`() =
        assertConforms("me.rerere.rikkahub.service.LyfclawChatService\$LyfclawScheduleRun", "ScheduleRunRow")

    @Test
    fun `branch model conforms to schema`() =
        assertConforms("me.rerere.rikkahub.service.LyfclawBranch", "SessionBranchRow")

    @Test
    fun `device session model conforms to schema`() =
        assertConforms("me.rerere.rikkahub.service.LyfclawChatService\$LyfclawDeviceSession", "DeviceSessionRow")

    @Test
    fun `runtime model conforms to schema`() =
        assertConforms("me.rerere.rikkahub.service.LyfclawRuntime", "RuntimeOption")

    @Test
    fun `spec covers all seven contract endpoints`() {
        val paths = spec()["paths"]!!.jsonObject.keys
        val expected = setOf(
            "/api/tenant/sessions",
            "/api/tenant/sessions/{session_id}/branches",
            "/api/tenant/schedule/list",
            "/api/tenant/schedule/runs",
            "/api/tenant/chat/direct/bots",
            "/api/tenant/bots/runtimes",
            "/api/tenant/devices",
        )
        assertEquals(expected, paths)
    }
}
