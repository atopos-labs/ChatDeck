package com.relaychat.data

import java.io.Writer
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal fun writeUsageCsv(entries: List<RequestActivity>, zone: ZoneId, writer: Writer) {
    writer.write("timestamp,provider,model,source,status,elapsed_ms,input_tokens,output_tokens\r\n")
    entries.forEach { entry ->
        val fields = listOf(
            entry.localTime(zone).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
            csvLabel(entry.provider),
            csvLabel(entry.model),
            entry.source.name,
            entry.status.name,
            entry.elapsedMs.toString(),
            entry.inputTokens?.toString().orEmpty(),
            entry.outputTokens?.toString().orEmpty()
        )
        writer.write(fields.joinToString(",", postfix = "\r\n"))
    }
}

private fun csvLabel(label: String): String {
    val value = if (label.trimStart().firstOrNull() in listOf('=', '+', '-', '@') ||
        label.firstOrNull() == '\t' || label.firstOrNull() == '\r') "'$label" else label
    return "\"${value.replace("\"", "\"\"")}\""
}
