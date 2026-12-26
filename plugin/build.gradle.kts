plugins {
    id("java-library")
    id("xyz.jpenilla.run-paper") version "3.0.2"
    id("io.papermc.paperweight.userdev") version "2.0.0-beta.21"
}

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://repo.codemc.io/repository/maven-releases/")
    maven("https://repo.codemc.io/repository/maven-snapshots/")
    maven("https://maven.enginehub.org/repo/")
    maven("https://repo.skriptlang.org/releases")
    // Simple Voice Chat's public addon API (voice.VoiceChatHook)
    maven("https://maven.maxhenkel.de/repository/public")
}

/** libraries that go into beans.jar */
val bundled: Configuration by configurations.creating

dependencies {
    compileOnly("io.papermc.paper:paper-api:26.2.build.+")
    compileOnly("com.sk89q.worldedit:worldedit-bukkit:7.3.0")
    compileOnly("com.github.retrooper:packetevents-spigot:2.13.0")
    compileOnly("de.maxhenkel.voicechat:voicechat-api:2.6.27")
    compileOnly("com.github.SkriptLang:Skript:2.16.0") {
        isTransitive = false
    }
    // bounds (world.Bounds)
    compileOnly(fileTree("../..") { include("SkBee-*.jar") })
    // the sidebar (sidebar.Sidebar). not a plugin: its classes go into ours
    compileOnly("fr.mrmicky:fastboard:2.2.2")
    bundled("fr.mrmicky:fastboard:2.2.2")
    paperweight.paperDevBundle("26.2.build.+")
}

java {
    toolchain.languageVersion = JavaLanguageVersion.of(25)
}

tasks {
    runServer {
        // Configure the Minecraft version for our task.
        // This is the only required configuration besides applying the plugin.
        // Your plugin's jar (or shadowJar if present) will be used automatically.
        minecraftVersion("26.2")
        jvmArgs("-Xms2G", "-Xmx2G")
    }

    processResources {
        val props = mapOf("version" to version)
        filesMatching("paper-plugin.yml") {
            expand(props)
        }
    }
}

tasks.jar {
    from(zipTree(bundled.singleFile)) { exclude("META-INF/**") }
    destinationDirectory.set(file("../../"))
    archiveFileName.set("beans.jar")
}