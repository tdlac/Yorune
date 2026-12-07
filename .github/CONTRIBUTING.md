# Contributing to Yorune

Thank you for your interest in contributing to **Yorune**!

## Reporting Issues
- Check existing issues before opening a new one.
- Include your Yorune version (`About -> Version`), Android version, device model, and clear reproduction steps.
- When reporting crashes or playback/sync errors, please attach logs exported from **About -> Export diagnostic logs**.

## Pull Requests
- Keep changes focused and well-structured in Kotlin.
- Follow the project's Material 3 / Editorial Audio UI conventions and preserve existing GPLv3 license headers.
- Run unit tests before submitting:
  ```bash
  ./gradlew :musikr:testDebugUnitTest :app:testDebugUnitTest
  ```
- Yorune is licensed under **GNU GPLv3**. All contributions are accepted under the same license.
