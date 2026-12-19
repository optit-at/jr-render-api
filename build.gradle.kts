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
    implementation(libs.openpdf)
    // Expression compilers: Groovy for language="groovy", ecj for Java (the
    // runtime image is a JRE, so there is no javac to fall back on).
    implementation(libs.groovy)
    implementation(libs.ecj)
    // Barcode and QR components, and SVG handling in the exporters.
    implementation(libs.barcode4j) {
        // Only for barcode4j's own command line and Ant task, which JasperReports
        // does not use; commons-cli 1.0 would also drag in junit 3.7.
        exclude(group = "avalon-framework")
        exclude(group = "commons-cli")
        exclude(group = "org.apache.ant")
    }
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
    options.release = 21
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:all,-serial,-processing", "-Werror"))
}

tasks.test {
    useJUnitPlatform()
    jvmArgs("-Djava.awt.headless=true")
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
