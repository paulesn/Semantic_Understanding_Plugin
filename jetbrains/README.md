# Semantic Understanding for JetBrains IDEs

The Kotlin implementation of [Semantic Understanding](../README.md) for RustRover, IntelliJ IDEA, PyCharm, CLion, and WebStorm 2026.1+.

```bash
./gradlew test          # all unit, PSI, and parity tests
./gradlew runIde        # try it in a RustRover sandbox
./gradlew buildPlugin   # build/distributions/semantic-understanding-plugin-*.zip
```

- `core/` is language-agnostic; `languages/<lang>/` holds one module per language, each with a README listing the constructs it recognizes.
- A language is active when the IDE provides the plugin its module depends on: Rust, Java, Kotlin, Python, and JavaScript support respectively. C/C++ needs none.
- See [CONTRIBUTING.md](../CONTRIBUTING.md) for the architecture and [AGENTS.md](../AGENTS.md) for platform rules to know before changing editor code.
