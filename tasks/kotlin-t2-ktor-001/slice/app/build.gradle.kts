plugins { kotlin("jvm"); application }
kotlin { jvmToolchain(17) }
dependencies {
    implementation(project(":ktor-io"))
    implementation("io.ktor:ktor-server-cio:3.1.2") { exclude(group = "io.ktor", module = "ktor-io") ; exclude(group = "io.ktor", module = "ktor-io-jvm") }
    implementation("org.slf4j:slf4j-nop:2.0.16")
}
configurations.all { exclude(group = "io.ktor", module = "ktor-io-jvm") }
application { mainClass.set("cpb.UploadServerKt") }
