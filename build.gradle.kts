plugins {
    `java-library`
    `maven-publish`
}

group = "dev.vercim.telemetrika"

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
                description.set("A library for easily collecting and sending telemetry from mods")
                url.set("https://github.com/vercim/telemetrika-lib")
                licenses {
                    license {
                        name.set("MIT License")
                        url.set("https://opensource.org/license/mit")
                    }
                }
                scm {
                    connection.set("scm:git:https://github.com/vercim/telemetrika-lib.git")
                    url.set("https://github.com/vercim/telemetrika-lib")
                }
            }
        }
    }
    repositories {
        maven {
            name = "githubPackages"
            url = uri("https://maven.pkg.github.com/vercim/telemetrika-lib")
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
