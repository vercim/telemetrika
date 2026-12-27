plugins {
    `java-library`
    `maven-publish`
}

group = "dev.vercim"

repositories {
    mavenCentral()
}

dependencies {
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
    withSourcesJar()
}

tasks.withType<JavaCompile>().configureEach {
    options.release = 17
    options.encoding = "UTF-8"
}

tasks.withType<Jar>().configureEach {
    from("LICENSE") {
        into("META-INF")
        rename { "LICENSE-Telemetrika" }
    }
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
            pom {
                name.set("Telemetrika")
                description.set("A library for easily collecting and sending telemetry from mods")
                url.set("https://github.com/vercim/telemetrika")
                licenses {
                    license {
                        name.set("MIT License")
                        url.set("https://opensource.org/license/mit")
                    }
                }
                scm {
                    connection.set("scm:git:https://github.com/vercim/telemetrika.git")
                    url.set("https://github.com/vercim/telemetrika")
                }
            }
        }
    }
    repositories {
        maven {
            name = "githubPackages"
            url = uri("https://maven.pkg.github.com/vercim/telemetrika")
            credentials(PasswordCredentials::class)
        }
    }
}

// Exercise the same library artifact that an application will embed.
val packagedTestClasspath = sourceSets.test.get().output +
    configurations.testRuntimeClasspath.get() + files(tasks.jar)

tasks.register<Test>("demo") {
    group = "verification"
    description = "Shows two snapshots sent a simulated week apart to a local HTTPS receiver."
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = packagedTestClasspath
    filter { includeTestsMatching("dev.vercim.telemetrika.HttpTransportTest.snapshotDemo") }
    testLogging.showStandardStreams = true
    doNotTrackState("Show fresh snapshots on every run")
}

tasks.test {
    useJUnitPlatform()
    classpath = packagedTestClasspath

    providers.gradleProperty("testJava").orNull?.let { version ->
        javaLauncher = javaToolchains.launcherFor {
            languageVersion = JavaLanguageVersion.of(version.toInt())
        }
    }
}
