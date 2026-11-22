plugins {
    `java-library`
    `maven-publish`
}

group = "im.verc.telemetrika"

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

publishing {
    publications {
        create<MavenPublication>("maven") {
            from(components["java"])
            pom {
                name.set("Telemetrika")
                description.set("A Java library for asynchronous HTTPS telemetry snapshots.")
                url.set("https://github.com/vercim/telemetrika")
                licenses {
                    license {
                        name.set("GNU Lesser General Public License, Version 3.0")
                        url.set("https://www.gnu.org/licenses/lgpl-3.0.html")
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
            url = uri("https://maven.pkg.github.com/vercim/handycam")
            credentials(PasswordCredentials::class)
        }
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
