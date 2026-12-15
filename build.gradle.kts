plugins {
    alias(libs.plugins.fabric.loom)
    alias(libs.plugins.kotlin.jvm)
    `maven-publish`
}

version = property("mod_version") as String
group = property("maven_group") as String

val mcVersion = providers.gradleProperty("mc_version").getOrElse(libs.versions.minecraft.get())
val fabricApiVersion = providers.gradleProperty("fabric_api_version").getOrElse(libs.versions.fabricApi.get())
val mcFamily = when {
    mcVersion.startsWith("26.1") || mcVersion.startsWith("26.2") -> "legacy"
    else -> "modern"
}
val minecraftRange = when {
    mcVersion.startsWith("26.1") -> ">=26.1 <26.2"
    mcVersion.startsWith("26.2") -> ">=26.2 <26.3"
    mcVersion.startsWith("26.3") -> ">=26.3 <26.4"
    else -> ">=26.4 <26.5"
}
val familyLabel = mcVersion.split('.').take(2).joinToString(".")
val artifactSuffix = if (mcVersion == libs.versions.minecraft.get()) "" else "-mc$familyLabel"

base {
    archivesName.set(property("archives_base_name") as String + artifactSuffix)
}

sourceSets {
    main {
        kotlin.srcDir("src/versions/$mcFamily/kotlin")
        java.srcDir("src/versions/$mcFamily/java")
        resources.srcDir("src/versions/$mcFamily/resources")
    }
}

repositories {
    mavenCentral()
}

dependencies {
    minecraft("com.mojang:minecraft:$mcVersion")
    implementation(libs.fabric.loader)
    implementation("net.fabricmc.fabric-api:fabric-api:$fabricApiVersion")
    implementation(libs.fabric.language.kotlin)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.processResources {
    inputs.property("version", project.version)
    inputs.property("minecraftRange", minecraftRange)
    filesMatching("fabric.mod.json") {
        expand(mapOf("version" to project.version, "minecraft_range" to minecraftRange))
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(25)
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_25)
        freeCompilerArgs.add("-jvm-default=no-compatibility")
    }
}

java {
    withSourcesJar()
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
}

tasks.test {
    useJUnitPlatform()
}

tasks.jar {
    inputs.property("projectName", project.name)
    from("LICENSE") {
        rename { "${it}_${project.name}" }
    }
}

publishing {
    publications {
        create<MavenPublication>("mavenJava") {
            from(components["java"])
        }
    }
    repositories {
    }
}
