import org.gradle.api.artifacts.component.ModuleComponentIdentifier

plugins {
    application
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(libs.jasperreports)
    // Built-in report functions (SUBSTITUTE, ABS, ...) and the DejaVu font
    // families JasperReports Server ships with.
    implementation(libs.jasperreports.functions)
    implementation(libs.jasperreports.fonts)
    // The PDF exporter, with the released OpenPDF instead of Jaspersoft's own build,
    // which is not on Maven Central. They differ in the tags of links in accessible
    // PDFs, which the open source library has not created since 7.0.8 anyway.
    implementation(libs.jasperreports.pdf) {
        exclude(group = "com.github.librepdf", module = "openpdf")
    }
    implementation(libs.openpdf)
    // JasperReports brings Jackson; this only sets its version.
    implementation(platform(libs.jackson.bom))
    // Expression compilers: Groovy for language="groovy", ecj for Java (the
    // runtime image is a JRE, so there is no javac to fall back on).
    implementation(libs.jasperreports.groovy) {
        // Only for the library's class filter (net.sf.jasperreports.report.class.filter.*),
        // which is off: report authors are trusted. Not on Maven Central either.
        exclude(group = "org.kohsuke", module = "groovy-sandbox")
    }
    implementation(libs.groovy)
    implementation(libs.jasperreports.jdt)
    implementation(libs.ecj)
    // Charts, JSON data and data adapters, which were part of the library before 7.
    implementation(libs.jasperreports.charts)
    implementation(libs.batik.svggen)
    implementation(libs.jasperreports.json)
    implementation(libs.jasperreports.data.adapters)
    // Barcode and QR components, and SVG handling in the exporters.
    implementation(libs.jasperreports.barcode4j)
    implementation(libs.barcode4j) {
        // Only for barcode4j's own command line and Ant task, which JasperReports
        // does not use; commons-cli 1.0 would also drag in junit 3.7.
        exclude(group = "avalon-framework")
        exclude(group = "commons-cli")
        exclude(group = "org.apache.ant")
    }
    implementation(libs.jasperreports.barbecue)
    implementation(libs.barbecue)
    implementation(libs.zxing.core)
    implementation(libs.batik.bridge)
    implementation(libs.hikaricp)
    runtimeOnly(libs.ojdbc11)
    // HikariCP logs through SLF4J; route it to java.util.logging like the rest.
    runtimeOnly(libs.slf4j.jdk14)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.h2)
    testImplementation(libs.pdfbox)
}

application {
    applicationName = "jr-render-api"
    mainClass = "at.optit.jrrender.Main"
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 25
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all,-serial,-processing", "-Werror"))
}

// The jars keep their own licenses, which ask for a notice, the license text and, for the
// copyleft ones, the way to the source. All of it ships in licenses/ beside lib/.
val thirdPartyNotices = tasks.register("thirdPartyNotices") {
    description = "Lists the libraries of the distribution with their licenses."
    val intro = layout.projectDirectory.file("licenses/intro.txt")
    val table = layout.projectDirectory.file("licenses/third-party.txt")
    val texts = layout.projectDirectory.dir("licenses/texts")
    val notices = layout.buildDirectory.file("notices/THIRD-PARTY-NOTICES.txt")
    val libraries = configurations.runtimeClasspath.get().incoming.artifacts.resolvedArtifacts.map { artifacts ->
        artifacts.mapNotNull { artifact ->
            (artifact.id.componentIdentifier as? ModuleComponentIdentifier)
                ?.let { listOf(artifact.file.name, it.group, it.module, it.version) }
        }.sortedBy { it.first().lowercase() }
    }
    inputs.files(intro, table, texts)
    inputs.property("libraries", libraries)
    outputs.file(notices)
    doLast {
        val licenses = table.asFile.readLines().filter { it.isNotBlank() && !it.startsWith("#") }
            .associate { it.substringBefore(" = ") to it.substringAfter(" = ") }
        val entries = libraries.get().map { (jar, group, module, version) ->
            val entry = licenses["$group:$module"]
                ?: throw GradleException("$group:$module is not in ${table.asFile}: add its license")
            val license = entry.substringBefore(" | ")
            license.split(" AND ", " OR ").map { it.removeSuffix("-only").removeSuffix("-or-later") }.forEach {
                if (!texts.file("$it.txt").asFile.isFile) throw GradleException("no text of $it in ${texts.asFile}")
            }
            val maven = "https://repo1.maven.org/maven2/${group.replace('.', '/')}/$module/{version}"
            val source = entry.substringAfter(" | ", "$maven/$module-{version}-sources.jar").replace("{version}", version)
            "\n$jar\n    $group:$module $version\n    License: $license\n" +
                if (Regex("GPL|EPL|MPL").containsMatchIn(license)) "    Source:  $source\n" else ""
        }
        notices.get().asFile.writeText(intro.asFile.readText() + entries.joinToString(""))
    }
}

distributions.main {
    contents {
        into("licenses") {
            from("LICENSE", "licenses/texts", thirdPartyNotices)
        }
    }
}

tasks.jar {
    metaInf { from("LICENSE") }
}

tasks.test {
    useJUnitPlatform()
    jvmArgs("-Djava.awt.headless=true")
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
