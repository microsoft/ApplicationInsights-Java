import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import com.github.jk1.license.filter.LicenseBundleNormalizer
import com.github.jk1.license.render.InventoryMarkdownReportRenderer
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.nio.charset.StandardCharsets
import java.util.zip.ZipFile

plugins {
  id("com.github.jk1.dependency-license-report")

  id("ai.java-conventions")
  id("ai.shadow-conventions")
  id("ai.publish-conventions")
}

base.archivesName.set("applicationinsights-agent")

// this configuration collects libs that will be placed in the bootstrap classloader
val bootstrapLibs by configurations.creating {
  isCanBeResolved = true
  isCanBeConsumed = false
}
// this configuration collects libs that will be placed in the agent classloader, isolated from the instrumented application code
val javaagentLibs by configurations.creating {
  isCanBeResolved = true
  isCanBeConsumed = false
}
// this configuration stores the upstream agent dep that's extended by this project
val upstreamAgent: Configuration by configurations.creating {
  isCanBeResolved = true
  isCanBeConsumed = false
}

val otelInstrumentationVersion: String by project
val otelInstrumentationAlphaVersion: String by project
val upstreamInstallerPath = "inst/io/opentelemetry/javaagent/tooling/OpenTelemetryInstaller.classdata"

val licenseReportDependencies by configurations.creating {
  extendsFrom(bootstrapLibs)
}

dependencies {

  // required to access OpenTelemetryAgent
  compileOnly("io.opentelemetry.javaagent:opentelemetry-javaagent-bootstrap:$otelInstrumentationAlphaVersion")

  bootstrapLibs(project(":agent:agent-bootstrap"))

  javaagentLibs(project(":agent:agent-tooling"))

  upstreamAgent("io.opentelemetry.javaagent:opentelemetry-javaagent:$otelInstrumentationVersion")

  licenseReportDependencies(project(":agent:agent-tooling"))
}

val javaagentDependencies = dependencies

// collect all instrumentation sub projects
project(":agent:instrumentation").subprojects {
  val subProj = this
  plugins.withId("ai.javaagent-instrumentation") {
    javaagentDependencies.run {
      add(javaagentLibs.name, project(subProj.path))
    }
  }
}

tasks {
  processResources {
    from(rootProject.file("licenses")) {
      into("META-INF/licenses")
    }
  }

  // building the final javaagent jar is done in 3 steps:

  // 1. all distro-specific javaagent libs are relocated (by the ai.shadow-conventions plugin)
  val relocateJavaagentLibs by registering(ShadowJar::class) {
    configurations = listOf(javaagentLibs)

    duplicatesStrategy = DuplicatesStrategy.FAIL

    archiveFileName.set("javaagentLibs-relocated.jar")

    dependencies {
      // exclude known bootstrap dependencies - they can't appear in the inst/ directory
      exclude(dependency("org.slf4j:slf4j-api"))
      exclude(dependency("io.opentelemetry:opentelemetry-api"))
      exclude(dependency("io.opentelemetry:opentelemetry-context"))
      exclude(dependency("io.opentelemetry:opentelemetry-api-incubator"))
      exclude(dependency("io.opentelemetry:opentelemetry-common"))

      // oshi-core 7.x brings jna-jpms/jna-platform-jpms, which overlap with the non-jpms
      // jna/jna-platform artifacts already present in the agent distribution.
      exclude(dependency("net.java.dev.jna:jna-jpms"))
      exclude(dependency("net.java.dev.jna:jna-platform-jpms"))
    }
  }

  // 2. the distro javaagent libs are then isolated - moved to the inst/ directory
  // having a separate task for isolating javaagent libs is required to avoid duplicates with the upstream javaagent
  // duplicatesStrategy in shadowJar won't be applied when adding files with with(CopySpec) because each CopySpec has
  // its own duplicatesStrategy
  val isolateJavaagentLibs by registering(Copy::class) {
    dependsOn(relocateJavaagentLibs)
    isolateClasses(relocateJavaagentLibs.get().outputs.files)

    into(layout.buildDirectory.dir("isolated/javaagentLibs"))
  }

  // 3. the relocated and isolated javaagent libs are merged together with the bootstrap libs (which undergo relocation
  // in this task) and the upstream javaagent jar; duplicates are removed
  val shadowJarWithDuplicates by registering(ShadowJar::class) {
    configurations = listOf(bootstrapLibs, upstreamAgent)

    // this distro uses logback, so need to exclude slf4j-simple
    exclude("inst/io/opentelemetry/javaagent/slf4j/simple/**")
    // unfortunately, this also excludes the same from our distro (which points to logback)
    // and so we have to hackily re-add it via agent/agent/src/main/resources
    exclude("inst/META-INF/services/io.opentelemetry.javaagent.slf4j.spi.SLF4JServiceProvider")

    exclude("inst/io/prometheus/**")
    exclude("inst/zipkin/**")

    dependsOn(isolateJavaagentLibs)
    from(isolateJavaagentLibs.get().outputs)

    duplicatesStrategy = DuplicatesStrategy.EXCLUDE

    archiveClassifier.set("dontuse")

    manifest {
      attributes(jar.get().manifest.attributes)
      attributes(
        "Agent-Class" to "com.microsoft.applicationinsights.agent.Agent",
        "Premain-Class" to "com.microsoft.applicationinsights.agent.Agent",
        "Main-Class" to "com.microsoft.applicationinsights.agent.Agent",
        "Can-Redefine-Classes" to true,
        "Can-Retransform-Classes" to true,
      )
    }
  }

  val patchedInstallerDir = layout.buildDirectory.dir("patched-otel-installer")
  val patchOtelInstaller by registering {
    inputs.files(upstreamAgent)
    outputs.dir(patchedInstallerDir)
    doLast {
      val installer = ZipFile(upstreamAgent.singleFile).use { jar ->
        val entry = checkNotNull(jar.getEntry(upstreamInstallerPath)) {
          "OpenTelemetry agent no longer contains $upstreamInstallerPath"
        }
        jar.getInputStream(entry).use { it.readBytes() }
      }
      val output = patchedInstallerDir.get().file(upstreamInstallerPath).asFile
      output.parentFile.mkdirs()
      output.writeBytes(addStandardMetricsDecorator(installer))
    }
  }

  // a separate task is needed to get rid of duplicates
  shadowJar {
    archiveClassifier.set("")

    dependsOn(shadowJarWithDuplicates)

    from(zipTree(shadowJarWithDuplicates.get().archiveFile)) {
      exclude(upstreamInstallerPath)
    }
    from(patchOtelInstaller)

    duplicatesStrategy = DuplicatesStrategy.EXCLUDE

    manifest {
      attributes(shadowJarWithDuplicates.get().manifest.attributes)
    }

    doLast {
      val expected = patchedInstallerDir.get().file(upstreamInstallerPath).asFile.readBytes()
      ZipFile(archiveFile.get().asFile).use { jar ->
        val entry = checkNotNull(jar.getEntry(upstreamInstallerPath)) {
          "Packaged agent is missing $upstreamInstallerPath"
        }
        val actual = jar.getInputStream(entry).use { it.readBytes() }
        check(actual.contentEquals(expected)) {
          "Packaged agent does not contain the patched $upstreamInstallerPath"
        }
      }
    }
  }

  jar {
    enabled = false
  }

  assemble {
    dependsOn(shadowJar)
  }

  val cleanLicenses by registering(Delete::class) {
    delete(rootProject.file("licenses"))
  }

  val generateLicenseReportEnabled =
    gradle.startParameter.taskNames.any { it.equals("generateLicenseReport") }
  named("generateLicenseReport").configure {
    dependsOn(cleanLicenses)
    finalizedBy(":spotlessApply")
    doLast {
      val reportFile = rootProject.file("licenses/more-licenses.md")
      if (reportFile.exists()) {
        val reportContents = reportFile.readText(StandardCharsets.UTF_8)
        val normalizedReportContents =
          reportContents.replace(
            Regex(
              """(?m)(^## Dependency License Report\r?\n)_\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}[^\r\n]*_\r?\n"""
            ),
            "$1",
          )
        if (normalizedReportContents != reportContents) {
          reportFile.writeText(normalizedReportContents, StandardCharsets.UTF_8)
        }
      }
    }
    // disable licence report generation unless this task is explicitly run
    // the files produced by this task are used by other tasks without declaring them as dependency
    // which gradle considers an error
    enabled = enabled && generateLicenseReportEnabled
  }
  if (generateLicenseReportEnabled) {
    project.parent?.parent?.tasks?.getByName("spotlessMisc")?.dependsOn(named("generateLicenseReport"))
  }
}

// The upstream agent has no extension point to decorate the API before publishing it globally.
// Leave SDK construction/lifecycle alone and decorate only the value published by the agent.
fun addStandardMetricsDecorator(installer: ByteArray): ByteArray {
  val apiPackage = "io/opentelemetry/javaagent/shaded/io/opentelemetry/api"
  val openTelemetryType = "L$apiPackage/OpenTelemetry;"
  val reader = ClassReader(installer)
  val writer = ClassWriter(reader, 0)
  var registrations = 0
  reader.accept(object : ClassVisitor(Opcodes.ASM9, writer) {
    override fun visitMethod(
      access: Int,
      name: String,
      descriptor: String,
      signature: String?,
      exceptions: Array<out String>?
    ): MethodVisitor {
      val visitor = super.visitMethod(access, name, descriptor, signature, exceptions)
      if (name != "installOpenTelemetrySdk") {
        return visitor
      }
      return object : MethodVisitor(Opcodes.ASM9, visitor) {
        override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
          if (opcode == Opcodes.INVOKESTATIC && owner == "$apiPackage/GlobalOpenTelemetry" &&
            name == "set" && descriptor == "($openTelemetryType)V"
          ) {
            registrations++
            super.visitMethodInsn(
              Opcodes.INVOKESTATIC,
              "com/microsoft/applicationinsights/agent/internal/preagg/StandardMetricsOpenTelemetry",
              "decorate",
              "($openTelemetryType)$openTelemetryType",
              false
            )
          }
          super.visitMethodInsn(opcode, owner, name, descriptor, isInterface)
        }
      }
    }
  }, 0)
  check(registrations == 1) { "Expected one global OpenTelemetry registration in installer, found $registrations" }
  return writer.toByteArray()
}

// Don't publish non-shadowed jar (shadowJar is in shadowRuntimeElements)
with(components["java"] as AdhocComponentWithVariants) {
  configurations.forEach {
    withVariantsFromConfiguration(configurations["apiElements"]) {
      skip()
    }
    withVariantsFromConfiguration(configurations["runtimeElements"]) {
      skip()
    }
  }
}

licenseReport {
  outputDir = rootProject.file("licenses").absolutePath

  renderers = arrayOf(InventoryMarkdownReportRenderer("more-licenses.md"))

  configurations = arrayOf(licenseReportDependencies.name)

  excludeBoms = true

  excludeGroups = arrayOf(
    "ApplicationInsights-Java.*",
  )

  excludes = arrayOf(
    "io.opentelemetry:opentelemetry-bom-alpha",
    "io.opentelemetry.instrumentation:opentelemetry-instrumentation-bom-alpha",
  )

  filters = arrayOf(LicenseBundleNormalizer("$projectDir/license-normalizer-bundle.json", true))
}

fun CopySpec.isolateClasses(jars: Iterable<File>) {
  jars.forEach {
    from(zipTree(it)) {
      into("inst")
      rename("^(.*)\\.class\$", "\$1.classdata")
      // Rename LICENSE file since it clashes with license dir on non-case sensitive FSs (i.e. Mac)
      rename("""^LICENSE$""", "LICENSE.renamed")
      // excluding pom.xml files that are embedded in several dependencies
      // in order to avoid false positives from security scanners
      exclude("META-INF/maven/**")
    }
  }
  from("${rootProject.projectDir}/LICENSE") {
    into("META-INF")
  }
}

configurations {
  all {
    // excluding unused dependencies for size (~1.8mb)
    exclude("com.fasterxml.jackson.dataformat", "jackson-dataformat-xml")
    exclude("com.fasterxml.woodstox", "woodstox-core")
  }
}
