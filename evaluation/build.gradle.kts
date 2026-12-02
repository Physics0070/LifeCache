plugins {
    kotlin("jvm")
    application
}
kotlin { jvmToolchain(17) }
dependencies { implementation(project(":engine")) }
application { mainClass.set("MainKt") }
tasks.named<JavaExec>("run") { workingDir = rootDir }
