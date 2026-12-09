package com.aimusicmaster.app.remix

import org.junit.Assume
import java.io.File

/**
 * The remix tests run the real networks. Their files come from the "remix-models-1" release
 * (tools/ci/fetch-remix-models.sh); the tests are skipped when the folder is not given.
 */
object TestFiles {
    val models: File by lazy {
        val p = System.getProperty("remix.models") ?: System.getenv("REMIX_MODELS")
        Assume.assumeTrue("remix models not available (set REMIX_MODELS)", p != null && File(p, "htdemucs_6s.onnx").exists())
        File(p!!)
    }
    val testdata: File by lazy {
        File(System.getProperty("remix.testdata") ?: System.getenv("REMIX_TESTDATA") ?: "../../tools/remix/testdata")
    }
    val out: File by lazy {
        File(System.getProperty("remix.out") ?: System.getenv("REMIX_OUT") ?: "build/remix-test-out").apply { mkdirs() }
    }
}
