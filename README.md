# Hebrew Smart Siddur (starter)

Codename One / Java Maven starter for Android and iOS, initialized for Syrian Edot HaMizrach. The tradition setting is descriptive metadata only: this starter contains **no authoritative prayer text, prayer order, zmanim, calendar logic, or minhag rules**.

## Open in IntelliJ IDEA

Open this directory (`magen-abraham-siddur`) as a Maven project. The app sources are in `common/src/main/java`; placeholder content is in `common/src/main/resources/content/prayers-placeholder.json`.

## Run

Install JDK 11–25 and Maven 3.6+. From this directory, run `mvn -pl common cn1:run` or use IntelliJ's Codename One “Run in Simulator” action. The Java SE module supports desktop preview.

Native Android and iOS builds are submitted from the project root with `mvn cn1:buildAndroid` and `mvn cn1:buildIos`. They require a Codename One account/build service configuration; iOS native compilation is performed by Codename One's Mac build service.

Maven `validate` succeeds. A full package/compile could not complete in the creation environment because its Java trust store rejected the Codename One Maven repository certificate. Rerun `mvn -DskipTests package` after Maven can access the repository. To use the originally requested location, copy this `magen-abraham-siddur` folder to `C:\ideaProjects\magen-abraham-siddur`.

## Starter behavior

- Hebrew reading area with RTL direction.
- Pinch gesture and accessible A−/A+ controls resize the sample text.
- A switch hides/shows the English placeholder instruction.
- Font size and instruction visibility are retained locally.

Replace the explicitly marked placeholder JSON only with user-supplied content and rules. Do not treat the sample as prayer text or guidance.
