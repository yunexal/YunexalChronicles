plugins {
    id("com.gradleup.shadow") version "8.3.5"
}

dependencies {
    implementation(project(":chronicles-protocol"))
    implementation("io.lettuce:lettuce-core:6.5.1.RELEASE")
    compileOnly("com.velocitypowered:velocity-api:3.4.0-SNAPSHOT")
    annotationProcessor("com.velocitypowered:velocity-api:3.4.0-SNAPSHOT")
}

tasks.shadowJar {
    archiveBaseName.set("YunexalChronicles-Velocity")
    archiveClassifier.set("")
    relocate("io.lettuce", "com.yunexal.chronicles.shaded.lettuce")
    relocate("reactor", "com.yunexal.chronicles.shaded.reactor")
    relocate("org.reactivestreams", "com.yunexal.chronicles.shaded.reactivestreams")
}

tasks.build {
    dependsOn(tasks.shadowJar)
}
