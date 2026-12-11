// JVM-only build of ktor's ktor-test-dispatcher (test helper used by the ktor-io tests).
plugins { kotlin("multiplatform") }
val repo = providers.gradleProperty("ktorRepo").getOrElse("/work/repo")
kotlin {
    jvmToolchain(17)
    jvm()
    sourceSets {
        commonMain {
            kotlin.srcDir("$repo/ktor-test-dispatcher/common/src")
            dependencies { api("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.1") }
        }
        jvmMain { kotlin.srcDir("$repo/ktor-test-dispatcher/jvm/src") }
    }
    compilerOptions { freeCompilerArgs.add("-Xexpect-actual-classes") }
}
