package com.bonespirito.customers.infra.conductor

import com.bonespirito.customers.application.ConductorTasks
import com.bonespirito.customers.application.CustomerTask
import com.bonespirito.customers.application.TaskReport
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.UUID

/**
 * HTTP do Conductor OSS, sem o SDK.
 * `workflowTaskId` é o `taskId` da instância (a spec chama assim).
 * `attempt` é `retryCount + 1`.
 */
class HttpConductorClient(
    private val baseUrl: String,
    private val client: HttpClient = HttpClient.newBuilder().connectTimeout(CONNECT).build(),
    private val readTimeout: Duration = READ,
    private val workerId: String = WORKER_ID,
) : ConductorTasks {
    private val json = ObjectMapper()

    override fun poll(): CustomerTask? {
        val url = "${baseUrl.trimEnd('/')}/tasks/poll/$TASK_TYPE?workerid=$workerId"
        val request = HttpRequest.newBuilder(URI.create(url)).timeout(readTimeout).GET().build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() == NO_CONTENT || response.body().isBlank()) {
            return null
        }
        if (response.statusCode() != OK) {
            error("conductor poll respondeu ${response.statusCode()}")
        }
        return task(response.body())
    }

    override fun report(task: CustomerTask, status: TaskReport) {
        postReport(task.taskId, task.workflowInstanceId, status)
    }

    private fun postReport(taskId: String, workflowInstanceId: String, status: TaskReport) {
        val body = json.createObjectNode()
        body.put("taskId", taskId)
        body.put("workflowInstanceId", workflowInstanceId)
        body.put("status", status.name)
        val request = HttpRequest.newBuilder(URI.create("${baseUrl.trimEnd('/')}/tasks"))
            .timeout(readTimeout)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() != OK && response.statusCode() != NO_CONTENT) {
            error("conductor report respondeu ${response.statusCode()}")
        }
    }

    private fun task(body: String): CustomerTask? {
        val tree = json.readTree(body)
        val blank = tree !is ObjectNode || tree.path("taskId").asText().isBlank()
        return if (blank) null else customerTask(tree)
    }

    private fun customerTask(tree: ObjectNode): CustomerTask? {
        val taskId = tree.path("taskId").asText()
        val workflowInstanceId = tree.path("workflowInstanceId").asText()
        val input = tree.path("inputData")
        val orderId = uuidOrNull(input.path("orderId").asText())
        val customerId = uuidOrNull(input.path("customerId").asText())
        if (orderId == null || customerId == null) {
            postReport(taskId, workflowInstanceId, TaskReport.FAILED_WITH_TERMINAL_ERROR)
            return null
        }
        return CustomerTask(
            taskId = taskId,
            workflowInstanceId = workflowInstanceId,
            workflowTaskId = taskId,
            attempt = tree.path("retryCount").asInt(0) + 1,
            orderId = orderId,
            customerId = customerId,
        )
    }

    private fun uuidOrNull(text: String): UUID? =
        try {
            UUID.fromString(text)
        } catch (_: IllegalArgumentException) {
            null
        }

    companion object {
        /** Fila estável. O KEDA mede `taskType=customer-enrichment`. Não mude o nome. */
        const val TASK_TYPE = "customer-enrichment"
        const val WORKER_ID = "ms-customers"
        private const val OK = 200
        private const val NO_CONTENT = 204
        internal val CONNECT: Duration = Duration.ofSeconds(2)
        internal val READ: Duration = Duration.ofSeconds(2)
    }
}
