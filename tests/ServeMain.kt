// Share GX6 loopback harness: runs the server for curl checks.
// Copyright (c) 2026 GeniusX6 (Adhip Pandey) — free, unlimited.
package com.geniusx6.gx6share

import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

fun main(args: Array<String>) {
    val seconds = args.getOrNull(0)?.toLongOrNull() ?: 30
    val dir = File("tests/build/received").apply { mkdirs() }
    val shared = File(dir, "shared.txt").apply { writeText("hello from phone") }
    val server = ShareServer(
        port = 49417,
        deviceName = { "Test Phone" },
        autoAccept = { true },
        approve = { _, _, _ -> true },
        newSink = { name, _ ->
            val dest = File(dir, name)
            object : ReceiveSink {
                override val out: OutputStream = FileOutputStream(dest)
                override fun commit(): String { out.close(); return dest.path }
                override fun abort() { try { out.close() } catch (_: Exception) {} }
            }
        },
        sharedItems = {
            listOf(SharedItem("0", "shared.txt", shared.length(), "text/plain") {
                shared.inputStream()
            })
        },
        sharedText = { "shared words" },
        onTextReceived = { from, text -> println("TEXT from $from: $text") },
        onTransfer = { e -> println("TRANSFER ${e.direction} ${e.name} ${e.sizeBytes} ok=${e.ok}") },
        onStatus = { println("STATUS $it") }
    )
    println("start=" + server.start() + " pin=" + server.sessions.pin)
    System.out.flush()
    Thread.sleep(seconds * 1000)
    server.stop()
}
