plugins { `java-library` }

group = "im.verc.telemetrika"
version = "0.1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

dependencies {
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 17
    options.encoding = "UTF-8"
}

tasks.jar {
    from("LICENSE") {
        into("META-INF")
        rename { "LICENSE-Telemetrika" }
    }
}

tasks.processTestResources {
    from("fixtures") {
        into("fixtures")
    }
}

// Exercise the same library artifact that an application will embed.
val packagedTestClasspath = sourceSets.test.get().output +
    configurations.testRuntimeClasspath.get() + files(tasks.jar)

tasks.test {
    useJUnitPlatform()
    classpath = packagedTestClasspath

    providers.gradleProperty("testJava").orNull?.let { version ->
        javaLauncher = javaToolchains.launcherFor {
            languageVersion = JavaLanguageVersion.of(version.toInt())
        }
    }
}

tasks.register<JavaExec>("demo") {
    group = "verification"
    description = "Sends two snapshots to a local HTTPS receiver and prints them."
    mainClass = "im.verc.telemetrika.LocalDemo"
    classpath = packagedTestClasspath
}

tasks.register<JavaExec>("pilotReceiver") {
    group = "verification"
    description = "Prints requests sent to a local HTTPS receiver for the HandyCam pilot."
    mainClass = "im.verc.telemetrika.PilotReceiver"
    classpath = packagedTestClasspath
}
