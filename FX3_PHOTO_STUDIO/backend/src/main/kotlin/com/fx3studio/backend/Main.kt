package com.fx3studio.backend

import com.fx3studio.backend.api.ApiServer
import com.fx3studio.backend.config.BackendConfig
import com.fx3studio.backend.security.Hashing

fun main(args: Array<String>) {
    if (args.firstOrNull() == "hash-token") {
        // Helper: prints the SHA-256 to put into FX3_CLIENT_TOKEN_SHA256 (the token itself goes into the app).
        val token = args.getOrNull(1) ?: run { System.err.println("usage: hash-token <token>"); return }
        require(token.length >= 24) { "token must be at least 24 characters" }
        println(Hashing.sha256Hex(token))
        return
    }
    val config = BackendConfig.fromEnv()
    val server = ApiServer.create(config).start(System.getenv("FX3_BIND") ?: "0.0.0.0")
    Runtime.getRuntime().addShutdownHook(Thread { server.stop() })
    Thread.currentThread().join()
}
