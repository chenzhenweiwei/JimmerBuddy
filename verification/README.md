# Compiler compatibility checks

Run with JDK 21 and Python 3 after preparing an IDEA sandbox. Supply the plugin's
`lib` directory and the matching IDEA SDK's `lib` directory. For example, from
the repository root on Linux run

```sh
./gradlew :since:231:prepareSandbox
python3 verification/matrix.py \
  .intellijPlatform/sandbox/231/IU-2023.1/plugins/231/lib \
  "$IDEA_HOME/lib" 0.9.119 0.11.0 0.11.4 0.12.7
```

Omit the versions to exercise the full manifest. The runner downloads missing
Maven Central artifacts into `build/jimmer-matrix`. Use `--cache DIR` to reuse
a prepared directory containing `VERSION/{core,sql,apt,ksp,dto-compiler}.jar`.

The runner uses the packaged plugin classes. It rejects conflicting versions
and checks artifact hashes and loader isolation. For both APT and KSP it reads
the compiled adapters and resolves direct Jimmer method and field references
against the selected jars, including JVM return types. It calls the production APT and DTO
adapter with javac, then compiles the generated code with processing disabled
and **only the target Jimmer libraries**. It checks the KSP DTO constructor and
initializes the KSP processor options with the plugin's KSP API. It does not run
Kotlin generation, simulate IDEA PSI or verify Gradle import.

To qualify another release, verify the official Maven artifacts and add their
SHA-256 digests to `core/src/main/resources/jimmer-sha256.properties`. Rebuild
the sandbox and run the matrix. Add a capability check only if the signatures
or behavior have changed. Exercise Java and Kotlin projects in IDEA before
claiming IDE compatibility. Include a multi-module fixture, unsaved DTO edits,
a dependency resync and a second module with a different Jimmer version.

## Gradle import smoke test

Use two JVM subprojects in a trusted project. In each, declare the matching
`org.babyfish.jimmer:jimmer-sql` library on the compile classpath.

| Subproject | Processor declaration | Imported configuration |
| --- | --- | --- |
| Java | `annotationProcessor("org.babyfish.jimmer:jimmer-apt:0.9.119")` | `annotationProcessor` |
| Kotlin with KSP | `ksp("org.babyfish.jimmer:jimmer-ksp:0.11.4")` | `kspKotlinProcessorClasspath` |

Set `ksp { arg("jimmer.dto.mutable", "true") }` in the Kotlin subproject.
After Gradle sync, inspect the two `KspData` nodes. Each processor path must
contain the corresponding Jimmer processor, core and DTO compiler for its own
version. Only the Kotlin subproject should receive the mutable DTO option.
Generate the same qualified entity name in both subprojects and build each
against its own dependencies. Change just one processor version and resync.
The conflicting module must keep its existing output while the other still
generates sources.
