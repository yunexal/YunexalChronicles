plugins {
    id("com.gradleup.shadow") version "8.3.5"
}

dependencies {
    implementation(project(":chronicles-protocol"))
    implementation("io.lettuce:lettuce-core:6.5.1.RELEASE")
    compileOnly("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")
}

tasks.shadowJar {
    archiveBaseName.set("YunexalChronicles-HubAgent")
    archiveClassifier.set("")
    relocate("io.lettuce", "com.yunexal.chronicles.hub.shaded.lettuce")
    relocate("reactor", "com.yunexal.chronicles.hub.shaded.reactor")
    relocate("org.reactivestreams", "com.yunexal.chronicles.hub.shaded.reactivestreams")
}

tasks.build {
    dependsOn(tasks.shadowJar)
}
