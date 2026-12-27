# Telemetrika

![What does it do](https://cdn.modrinth.com/data/cached_images/31094aa33a38945cfdb386bd0028260ed83275fc_0.webp)

Telemetrika sends periodic JSON snapshots from Java apps and Minecraft mods to your HTTPS endpoint. You choose the fields. The client handles scheduling, retries and a stable ID for each installation.

The [Handycam](https://github.com/vercim/handycam) integration shows which Minecraft versions and camera settings are in use. A [Cloudflare Worker](worker/README.md) validates snapshots and forwards them to PostHog for [analysis](dashboard/README.md).

**Try it locally** with `./gradlew demo` or `.\gradlew.bat demo` on Windows. Watch a theme change across two local HTTPS requests a simulated week apart. [Разбор на русском](docs/WALKTHROUGH.ru.md)

![Dependencies](https://cdn.modrinth.com/data/cached_images/78f018e94dabc1d8158865367fc8c3952ceb20a0_0.webp)

Java 17+ with no runtime dependencies. [Add the JAR or use GitHub Packages](docs/INTEGRATION.md#install).

![Configuration](https://cdn.modrinth.com/data/cached_images/7aa3b7a2f33b1a990f5c964f67d63890f61b65a1_0.webp)

```java
var telemetry = Telemetry.builder("my-app")
    .endpoint(URI.create("https://telemetry.example.com/v1/snapshots"))
    .stateDirectory(Path.of("config"))
    .enabled(settings::telemetryEnabled)
    .field("theme", settings::theme)
    .build();

telemetry.start();
```

Start after settings load and call `telemetry.close()` on shutdown. The first snapshot is due immediately on a new installation. Each success starts a seven-day interval by default.

![Important](https://cdn.modrinth.com/data/cached_images/a00b60dec758b6e059c69cacb4cb278b9ee1d1b9_0.webp)

Bring your own receiver. The included Worker accepts Handycam only. Explain what you collect and give users control through `.enabled(...)`.

[Integration guide](docs/INTEGRATION.md) · [How it works](docs/ARCHITECTURE.md) · [Development](docs/WORKFLOW.md) · [Report an issue](https://github.com/vercim/telemetrika/issues) · [MIT license](LICENSE)
