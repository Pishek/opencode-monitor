import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

plugins {
    kotlin("jvm") version "2.4.20"
    id("org.jetbrains.intellij.platform") version "2.20.1"
}

group = "dev.opencodemonitor"
val releaseTag = providers.gradleProperty("releaseTag")
version = releaseTag.map { tag ->
    require(tag.matches(Regex("""v[0-9]+\.[0-9]+\.[0-9]+"""))) { "Expected a release tag like v1.2.3, got $tag" }
    tag.removePrefix("v")
}.getOrElse("0.0.0-dev")

repositories {
    mavenCentral()
    intellijPlatform { defaultRepositories() }
}

val localIde = providers.gradleProperty("platformPath").orNull

dependencies {
    intellijPlatform {
        if (localIde != null) local(localIde) else pycharm("2026.3.2")
    }
    testImplementation(kotlin("test-junit5"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    jvmToolchain(25)
    compilerOptions {
        jvmDefault.set(org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode.NO_COMPATIBILITY)
    }
}

intellijPlatform {
    pluginConfiguration {
        ideaVersion {
            sinceBuild = "263"
        }
    }
    pluginVerification {
        ides {
            if (localIde != null) local(localIde) else current()
        }
    }
}

tasks.test { useJUnitPlatform() }

tasks.register("buildUpdateRepository") {
    group = "distribution"
    description = "Build the plugin ZIP and the JetBrains update catalog for a GitHub release."

    val archive = tasks.buildPlugin.flatMap { it.archiveFile }
    val descriptor = tasks.patchPluginXml.flatMap { it.outputFile }
    val repository = providers.environmentVariable("GITHUB_REPOSITORY").orElse("Pishek/opencode-monitor")
    val catalog = layout.buildDirectory.file("distributions/updatePlugins.xml")
    inputs.files(archive, descriptor)
    inputs.property("repository", repository)
    inputs.property("releaseTag", releaseTag)
    outputs.file(catalog)

    doLast {
        val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(descriptor.get().asFile)
        val source = xml.documentElement
        val version = source.getElementsByTagName("version").item(0).textContent
        val tag = releaseTag.get()
        require(tag == "v$version") {
            "Release tag $tag does not match plugin version $version (expected v$version)"
        }

        val download = "https://github.com/${repository.get()}/releases/download/$tag"
        val plugins = xml.createElement("plugins")
        val plugin = xml.createElement("plugin")
        plugins.appendChild(plugin)
        plugin.setAttribute("id", source.getElementsByTagName("id").item(0).textContent)
        plugin.setAttribute("version", version)
        plugin.setAttribute("url", "$download/${archive.get().asFile.name}")
        for (field in listOf("name", "description", "vendor", "idea-version")) {
            plugin.appendChild(source.getElementsByTagName(field).item(0))
        }

        val transformer = TransformerFactory.newInstance().newTransformer()
        transformer.setOutputProperty(OutputKeys.INDENT, "yes")
        transformer.transform(DOMSource(plugins), StreamResult(catalog.get().asFile))
    }
}
