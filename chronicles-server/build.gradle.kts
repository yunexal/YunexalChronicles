plugins {
    id("io.papermc.paperweight.userdev") version "2.0.0-beta.17"
    id("com.gradleup.shadow") version "8.3.5"
}

paperweight.reobfArtifactConfiguration = io.papermc.paperweight.userdev.ReobfArtifactConfiguration.MOJANG_PRODUCTION

dependencies {
    paperweight.paperDevBundle("1.21.4-R0.1-SNAPSHOT")

    implementation(project(":chronicles-protocol"))
    implementation("com.zaxxer:HikariCP:6.2.1")
    implementation("org.postgresql:postgresql:42.7.4")
    implementation("io.lettuce:lettuce-core:6.5.1.RELEASE")

    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testImplementation("com.tngtech.archunit:archunit-junit5:1.3.0")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.shadowJar {
    archiveBaseName.set("YunexalChronicles-Server")
    archiveClassifier.set("")
    relocate("com.zaxxer.hikari", "com.yunexal.chronicles.shaded.hikari")
    relocate("org.postgresql", "com.yunexal.chronicles.shaded.postgresql")
    relocate("io.lettuce", "com.yunexal.chronicles.shaded.lettuce")
    relocate("reactor", "com.yunexal.chronicles.shaded.reactor")
    relocate("org.reactivestreams", "com.yunexal.chronicles.shaded.reactivestreams")
}

tasks.build {
    dependsOn(tasks.shadowJar)
}
